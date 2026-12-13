package com.hermitech.cortexboard.mcp

import com.hermitech.cortexboard.BuildConfig
import com.hermitech.cortexboard.data.McpServerConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** MCP client over the Streamable HTTP transport (JSON or SSE responses). */
class RemoteMcpClient(val config: McpServerConfig) : McpToolProvider {
    override val name: String = config.name
    private val ids = AtomicInteger(1)
    private val lock = Mutex()
    @Volatile private var sessionId: String? = null
    @Volatile private var initialized = false
    @Volatile private var cachedTools: List<McpTool>? = null

    private suspend fun ensureInit() = lock.withLock {
        if (initialized) return@withLock
        val res = post(JsonRpc.request(ids.getAndIncrement(), "initialize", JSONObject()
            .put("protocolVersion", MCP_PROTOCOL_VERSION)
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "cortexboard").put("version", BuildConfig.VERSION_NAME))))
        res ?: throw IOException("no initialize response")
        res.optJSONObject("error")?.let { throw IOException(it.optString("message")) }
        post(JsonRpc.notification("notifications/initialized"))
        initialized = true
    }

    override suspend fun listTools(): List<McpTool> {
        cachedTools?.let { return it }
        ensureInit()
        val all = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val params = JSONObject().also { p -> cursor?.let { p.put("cursor", it) } }
            val res = rpc("tools/list", params)
            val arr = res.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                all += McpTool(
                    t.getString("name"), t.optString("description").take(300),
                    t.optJSONObject("inputSchema") ?: JSONObject().put("type", "object"), config.name,
                )
            }
            cursor = res.optString("nextCursor").ifBlank { null }
        } while (cursor != null && all.size < 200)
        cachedTools = all
        return all
    }

    override suspend fun callTool(name: String, args: JSONObject): McpResult = try {
        ensureInit()
        McpResult.fromJson(rpc("tools/call", JSONObject().put("name", name).put("arguments", args)))
    } catch (e: Exception) {
        McpResult("ERROR (${config.name}): ${e.message}", true)
    }

    /** Sends a request; if the server dropped our session, re-initialises once and retries. */
    private suspend fun rpc(method: String, params: JSONObject): JSONObject = try {
        rpcOnce(method, params)
    } catch (e: SessionExpired) {
        ensureInit()
        rpcOnce(method, params)
    }

    private suspend fun rpcOnce(method: String, params: JSONObject): JSONObject {
        val res = post(JsonRpc.request(ids.getAndIncrement(), method, params)) ?: throw IOException("empty response")
        res.optJSONObject("error")?.let { throw IOException("${it.optInt("code")}: ${it.optString("message")}") }
        return res.optJSONObject("result") ?: JSONObject()
    }

    /**
     * One HTTP exchange with a hard deadline. When the deadline (or a caller's timeout) passes,
     * the connection is closed, so a server that stalls mid-response can't hold a thread.
     */
    private suspend fun post(msg: JSONObject): JSONObject? = try {
        withTimeout(REQUEST_DEADLINE_MS) { postOnce(msg) }
    } catch (e: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive() // the caller was cancelled: let that propagate
        throw IOException("${config.name}: no complete response within ${REQUEST_DEADLINE_MS / 1000} s")
    }

    private suspend fun postOnce(msg: JSONObject): JSONObject? = withContext(Dispatchers.IO) {
        UplinkUrl.problem(config.url)?.let { throw IOException("${config.name}: $it") }
        val conn = (URL(config.url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15_000
            readTimeout = 90_000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json, text/event-stream")
            if (initialized) setRequestProperty("MCP-Protocol-Version", MCP_PROTOCOL_VERSION)
            sessionId?.let { setRequestProperty("Mcp-Session-Id", it) }
            if (config.token.isNotBlank()) setRequestProperty("Authorization", "Bearer ${config.token}")
        }
        // Cleanup happens on the worker thread, or on the cancel thread after a cancel, never
        // here: on some HTTP stacks disconnect() waits on the read (or drains the rest of the
        // body), and neither the caller nor a cancelled worker should wait with it.
        BoundedIo.closeOnCancel({ conn.disconnect() }) {
            try { exchange(conn, msg) } finally { if (!Thread.currentThread().isInterrupted) conn.disconnect() }
        }
    }

    /** Blocking: sends [msg] and reads the reply. Only called inside [BoundedIo.closeOnCancel]. */
    private fun exchange(conn: HttpURLConnection, msg: JSONObject): JSONObject? {
        conn.outputStream.use { it.write(msg.toString().toByteArray()) }
        val code = conn.responseCode
        conn.getHeaderField("Mcp-Session-Id")?.let { sessionId = it }
        if (code == 202 || code == 204) return null
        if (code == 404 && sessionId != null) { // session expired: re-init on next call
            initialized = false; sessionId = null
            throw SessionExpired()
        }
        if (code !in 200..299) {
            val err = conn.errorStream?.let { BoundedIo.readPrefix(it, 4096) }.orEmpty()
            throw IOException("HTTP $code ${err.take(200)}")
        }
        val type = conn.contentType.orEmpty()
        val wantId = if (msg.has("id")) msg.get("id").toString() else null
        return if (type.startsWith("text/event-stream")) {
            conn.inputStream.bufferedReader().use { r -> BoundedIo.readSseResponse(r, wantId, MAX_RESPONSE_CHARS) }
        } else {
            val body = BoundedIo.readCapped(conn.inputStream, MAX_RESPONSE_CHARS)
            if (body.isBlank()) null else JSONObject(body)
        }
    }

    private class SessionExpired : IOException("session expired")

    companion object {
        /** A remote server can return anything; cap what we hold in memory. */
        const val MAX_RESPONSE_CHARS = BoundedIo.MAX_RESPONSE_CHARS
        /** Longest one request may take end to end, streaming included. */
        const val REQUEST_DEADLINE_MS = 120_000L
    }
}
