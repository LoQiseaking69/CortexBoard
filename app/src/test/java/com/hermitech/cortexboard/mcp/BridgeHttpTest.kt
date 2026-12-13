package com.hermitech.cortexboard.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class BridgeHttpTest {
    private fun stream(s: String) = ByteArrayInputStream(s.toByteArray())

    @Test fun readsRequestHeadAndBody() {
        val input = stream("POST /mcp?x=1 HTTP/1.1\r\nAuthorization: Bearer abc\r\nContent-Length: 2\r\n\r\n{}")
        val req = BridgeHttp.readHead(input)!!
        assertEquals("POST", req.method)
        assertEquals("/mcp", req.path)
        assertEquals("Bearer abc", req.header("AUTHORIZATION"))
        val body = BridgeHttp.readBody(req, input) as BridgeHttp.Body.Ok
        assertEquals("{}", String(body.bytes))
    }

    @Test fun rejectsMalformedAndOversizedHeads() {
        assertNull(BridgeHttp.readHead(stream("GARBAGE\r\n\r\n")))
        assertNull(BridgeHttp.readHead(stream("")))
        val many = (1..100).joinToString("") { "X-$it: y\r\n" }
        assertNull(BridgeHttp.readHead(stream("POST /mcp HTTP/1.1\r\n$many\r\n")))
        assertNull(BridgeHttp.readHead(stream("POST /" + "a".repeat(9000) + " HTTP/1.1\r\n\r\n")))
        // A stream of carriage returns counts toward the line limit too.
        assertNull(BridgeHttp.readHead(stream("POST /mcp HTTP/1.1\r\nX: " + "\r".repeat(20_000) + "\n\r\n")))
    }

    @Test fun bodyLimits() {
        fun body(headers: String, rest: String = "") =
            BridgeHttp.readHead(stream("POST /mcp HTTP/1.1\r\n$headers\r\n").also { }).let { req ->
                BridgeHttp.readBody(req!!, stream(rest))
            }
        assertEquals(411, (body("") as BridgeHttp.Body.Rejected).code)
        assertEquals(411, (body("Transfer-Encoding: chunked\r\n") as BridgeHttp.Body.Rejected).code)
        assertEquals(400, (body("Content-Length: 0\r\n") as BridgeHttp.Body.Rejected).code)
        assertEquals(413, (body("Content-Length: ${BridgeHttp.MAX_BODY + 1}\r\n") as BridgeHttp.Body.Rejected).code)
        assertEquals(400, (body("Content-Length: 10\r\n", "short") as BridgeHttp.Body.Rejected).code)
    }

    @Test fun bearerTokenParsing() {
        assertEquals("t0k", BridgeHttp.bearerToken("Bearer t0k"))
        assertEquals("t0k", BridgeHttp.bearerToken("bearer   t0k "))
        assertEquals("", BridgeHttp.bearerToken("Basic dXNlcg=="))
        assertEquals("", BridgeHttp.bearerToken(null))
        assertEquals("", BridgeHttp.bearerToken("Bearer"))
    }

    @Test fun originGuardBlocksWebPages() {
        assertTrue(BridgeHttp.originAllowed(null))
        assertTrue(BridgeHttp.originAllowed("http://127.0.0.1:8765"))
        assertTrue(BridgeHttp.originAllowed("http://localhost"))
        assertFalse(BridgeHttp.originAllowed("https://evil.example"))
        assertFalse(BridgeHttp.originAllowed("http://127.0.0.1.evil.example"))
        assertFalse(BridgeHttp.originAllowed("null"))
    }
}
