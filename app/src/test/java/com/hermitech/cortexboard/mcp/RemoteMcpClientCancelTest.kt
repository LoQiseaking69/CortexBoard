package com.hermitech.cortexboard.mcp

import com.hermitech.cortexboard.data.McpServerConfig
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Drives the whole client request path against servers that misbehave mid-response. */
class RemoteMcpClientCancelTest {
    private fun stallingServer(body: (Socket, AtomicBoolean) -> Unit): Pair<ServerSocket, AtomicBoolean> {
        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        val stop = AtomicBoolean(false)
        thread(isDaemon = true) {
            runCatching {
                server.accept().use { s ->
                    s.getInputStream().read(ByteArray(8192)) // the request
                    body(s, stop)
                }
            }
        }
        return server to stop
    }

    private fun timedCall(port: Int, timeoutMs: Long): Pair<Any?, Long> = runBlocking {
        val client = RemoteMcpClient(McpServerConfig(id = 1, name = "slow", url = "http://127.0.0.1:$port/mcp"))
        val started = System.nanoTime()
        val r = withTimeoutOrNull(timeoutMs) { runCatching { client.listTools() } }
        r to (System.nanoTime() - started) / 1_000_000
    }

    @Test fun stallMidBodyReturnsAtTheCallersTimeout() {
        val (server, stop) = stallingServer { s, stop ->
            s.getOutputStream().apply {
                write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 100000\r\n\r\n: ok\n".toByteArray())
                flush()
            }
            while (!stop.get()) Thread.sleep(50)
        }
        server.use {
            val (result, ms) = timedCall(server.localPort, 500)
            stop.set(true)
            assertNull(result)
            assertTrue("client did not return after its timeout (${ms} ms)", ms < 3_000)
        }
    }

    @Test fun slowUnterminatedLineReturnsAtTheCallersTimeout() {
        // Bytes keep arriving (so no read timeout fires), but the line never ends.
        val (server, stop) = stallingServer { s, stop ->
            val out = s.getOutputStream()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 1000000\r\n\r\ndata: ".toByteArray())
            while (!stop.get()) { out.write('x'.code); out.flush(); Thread.sleep(20) }
        }
        server.use {
            val (result, ms) = timedCall(server.localPort, 500)
            stop.set(true)
            assertNull(result)
            assertTrue("client did not return after its timeout (${ms} ms)", ms < 3_000)
        }
    }
}
