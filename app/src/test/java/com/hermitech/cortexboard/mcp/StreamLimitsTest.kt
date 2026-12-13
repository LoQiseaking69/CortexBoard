package com.hermitech.cortexboard.mcp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket

class StreamLimitsTest {
    private fun sse(text: String, max: Int = 1 shl 20, id: String? = "7") =
        BoundedIo.readSseResponse(text.reader().buffered(), id, max)

    @Test fun findsTheMatchingResponseAmongEvents() {
        val body = ": keep-alive\n\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notice\"}\n\ndata: {\"jsonrpc\":\"2.0\",\"id\":7,\"result\":{}}\n\n"
        assertEquals("7", sse(body)!!.get("id").toString())
    }

    @Test fun blankLineFloodHitsTheLimit() {
        assertThrows(IOException::class.java) { sse("\n".repeat(5_000), max = 1_000) }
    }

    @Test fun commentFloodHitsTheLimit() {
        assertThrows(IOException::class.java) { sse(": ping\n".repeat(2_000), max = 1_000) }
    }

    @Test fun endOfStreamWithoutAResponseIsNull() {
        assertNull(sse(": ping\n\n"))
    }

    @Test fun cancellingClosesABlockedRead() = runBlocking {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val client = Socket(InetAddress.getLoopbackAddress(), server.localPort)
            server.accept().use { // accepted, but never writes a byte
                val started = System.nanoTime()
                val result = withTimeoutOrNull(300) {
                    withContext(Dispatchers.IO) {
                        runCatching { BoundedIo.closeOnCancel({ client.close() }) { client.getInputStream().read() } }
                    }
                }
                val ms = (System.nanoTime() - started) / 1_000_000
                assertNull(result)
                assertTrue("blocked read was not released (${ms} ms)", ms < 5_000)
                assertTrue(client.isClosed)
            }
        }
    }
}
