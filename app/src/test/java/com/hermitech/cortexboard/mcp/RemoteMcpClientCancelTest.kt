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

    private fun ioWorkers(): Set<Thread> = Thread.getAllStackTraces().keys.filter { it.name == "cortex-uplink-io" }.toSet()

    /**
     * A server that sends [head] and then one byte every 20 ms forever, so no read timeout fires.
     * Returns how long the call took and whether the client's I/O worker thread exited after it.
     */
    private fun trickle(head: String): Pair<Long, Boolean> {
        val (server, stop) = stallingServer { s, stop ->
            val out = s.getOutputStream()
            out.write(head.toByteArray())
            runCatching { while (!stop.get()) { out.write('x'.code); out.flush(); Thread.sleep(20) } }
        }
        server.use {
            val before = ioWorkers()
            val (result, ms) = timedCall(server.localPort, 500)
            assertNull(result)
            // The worker started for this call must finish while the server is still sending.
            val mine = ioWorkers() - before
            mine.forEach { it.join(3_000) }
            val exited = mine.none { it.isAlive }
            stop.set(true)
            return ms to exited
        }
    }

    @Test fun slowUnterminatedLineStopsTheWorker() {
        val (ms, exited) = trickle("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: 1000000\r\n\r\ndata: ")
        assertTrue("client did not return after its timeout (${ms} ms)", ms < 3_000)
        assertTrue("the I/O worker kept reading after the cancel", exited)
    }

    @Test fun slowErrorBodyStopsTheWorker() {
        val (ms, exited) = trickle("HTTP/1.1 500 Server Error\r\nContent-Type: text/plain\r\nContent-Length: 4000\r\n\r\n")
        assertTrue("client did not return after its timeout (${ms} ms)", ms < 3_000)
        assertTrue("the I/O worker kept reading after the cancel", exited)
    }
}
