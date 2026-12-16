package com.hermitech.cortexboard.mcp

import android.util.Log
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Exposes the vault as an MCP server (Streamable HTTP, JSON responses) on 127.0.0.1 only.
 * Every request must carry `Authorization: Bearer <token>`. Reach it from a PC with:
 *   adb forward tcp:8765 tcp:8765   →   http://127.0.0.1:8765/mcp
 */
class McpBridgeServer(private val vault: VaultMcpServer) {
    @Volatile private var server: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(4)
    private val session = UUID.randomUUID().toString()
    val running: Boolean get() = server?.isClosed == false

    @Synchronized
    fun start(port: Int, token: String) {
        require(port in 1024..65535) { "bridge port must be between 1024 and 65535" }
        require(token.isNotBlank()) { "bridge token must not be blank" }
        stop()
        val ss = ServerSocket(port, 16, InetAddress.getByName("127.0.0.1"))
        server = ss
        Thread({
            while (!ss.isClosed) {
                val sock = try { ss.accept() } catch (_: Exception) { break }
                pool.execute { runCatching { handle(sock, token) }.onFailure { Log.w(TAG, "conn: ${it.message}") } }
            }
        }, "mcp-bridge").apply { isDaemon = true }.start()
        Log.i(TAG, "MCP bridge on 127.0.0.1:$port")
    }

    @Synchronized
    fun stop() {
        runCatching { server?.close() }
        server = null
    }

    private fun handle(sock: Socket, token: String) { sock.use { s ->
        s.soTimeout = 30_000
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        val req = BridgeHttp.readHead(input) ?: return respond(out, 400, "text/plain", "bad request")

        if (req.path != "/mcp") return respond(out, 404, "text/plain", "not found")
        // DNS-rebinding guard required by the MCP transport spec (token is still checked below).
        if (!BridgeHttp.originAllowed(req.header("origin"))) return respond(out, 403, "text/plain", "origin not allowed")
        if (!constantTimeEq(BridgeHttp.bearerToken(req.header("authorization")), token)) {
            return respond(out, 401, "application/json", """{"error":"unauthorized"}""", "WWW-Authenticate: Bearer\r\n")
        }
        when (req.method) {
            "DELETE" -> return respond(out, 204, "text/plain", "")
            "POST" -> Unit
            else -> return respond(out, 405, "text/plain", "method not allowed", "Allow: POST, DELETE\r\n")
        }
        val body = when (val b = BridgeHttp.readBody(req, input)) {
            is BridgeHttp.Body.Rejected -> return respond(out, b.code, "text/plain", b.message)
            is BridgeHttp.Body.Ok -> b.bytes
        }
        val rpc = runCatching { JSONObject(String(body, Charsets.UTF_8)) }.getOrNull()
            ?: return respond(out, 400, "application/json", JsonRpc.error(null, -32700, "parse error").toString())
        val res = try {
            runBlocking { vault.handleRpc(rpc) }
        } catch (e: Exception) {
            Log.w(TAG, "rpc failed", e)
            JsonRpc.error(rpc.opt("id"), -32603, "internal error: ${e.message ?: e.javaClass.simpleName}")
        }
        val extra = "Mcp-Session-Id: $session\r\n"
        if (res == null) respond(out, 202, "text/plain", "", extra)
        else respond(out, 200, "application/json", res.toString(), extra)
    } }

    private fun respond(out: OutputStream, code: Int, type: String, body: String, extraHeaders: String = "") {
        val bytes = body.toByteArray()
        out.write(("HTTP/1.1 $code ${BridgeHttp.reason(code)}\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n$extraHeaders\r\n").toByteArray())
        out.write(bytes)
        out.flush()
    }

    private fun constantTimeEq(a: String, b: String): Boolean =
        b.isNotEmpty() && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    companion object { private const val TAG = "McpBridge" }
}
