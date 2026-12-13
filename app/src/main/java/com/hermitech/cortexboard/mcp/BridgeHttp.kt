package com.hermitech.cortexboard.mcp

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URI

/**
 * Minimal, bounded HTTP/1.1 request reading for the loopback MCP bridge. Pure Java I/O so it
 * can be unit tested. Every limit exists so one bad client cannot exhaust memory or a thread.
 */
object BridgeHttp {
    const val MAX_LINE = 8192
    const val MAX_HEADERS = 64
    const val MAX_BODY = 4 shl 20

    data class Request(val method: String, val path: String, val headers: Map<String, String>) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    sealed interface Body {
        data class Ok(val bytes: ByteArray) : Body
        data class Rejected(val code: Int, val message: String) : Body
    }

    /** Reads the request line and headers; null if the client sent something unusable. */
    fun readHead(input: InputStream): Request? {
        val requestLine = readLine(input) ?: return null
        val parts = requestLine.split(' ')
        if (parts.size < 3 || !parts[2].startsWith("HTTP/1.")) return null
        val headers = mutableMapOf<String, String>()
        var count = 0
        while (true) {
            val line = readLine(input) ?: return null
            if (line.isEmpty()) break
            if (++count > MAX_HEADERS) return null
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        return Request(parts[0].uppercase(), parts[1].substringBefore('?'), headers)
    }

    /** Reads exactly Content-Length bytes, or says why it will not. */
    fun readBody(req: Request, input: InputStream): Body {
        if (req.header("transfer-encoding") != null) return Body.Rejected(411, "chunked bodies are not supported; send Content-Length")
        val len = req.header("content-length")?.toIntOrNull() ?: return Body.Rejected(411, "Content-Length required")
        if (len <= 0) return Body.Rejected(400, "empty body")
        if (len > MAX_BODY) return Body.Rejected(413, "body larger than ${MAX_BODY shr 20} MB")
        val body = ByteArray(len)
        var read = 0
        while (read < len) {
            val n = input.read(body, read, len - read)
            if (n < 0) return Body.Rejected(400, "body ended early")
            read += n
        }
        return Body.Ok(body)
    }

    /** Accepts "Bearer <token>" with any capitalisation of the scheme. */
    fun bearerToken(authorization: String?): String {
        val a = authorization?.trim().orEmpty()
        return if (a.length > 7 && a.substring(0, 7).equals("bearer ", ignoreCase = true)) a.substring(7).trim() else ""
    }

    /**
     * MCP's Streamable HTTP transport requires servers to validate Origin to stop DNS rebinding.
     * Requests without Origin (curl, SDK clients, adb-forwarded tools) are allowed; browser
     * requests are allowed only from a loopback origin.
     */
    fun originAllowed(origin: String?): Boolean {
        if (origin.isNullOrBlank()) return true
        val host = runCatching { URI(origin.trim()).host }.getOrNull()?.lowercase() ?: return false
        return host == "127.0.0.1" || host == "localhost" || host == "[::1]" || host == "::1"
    }

    fun reason(code: Int): String = when (code) {
        200 -> "OK"; 202 -> "Accepted"; 204 -> "No Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        403 -> "Forbidden"; 404 -> "Not Found"; 405 -> "Method Not Allowed"; 411 -> "Length Required"
        413 -> "Payload Too Large"; else -> "Error"
    }

    private fun readLine(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var consumed = 0 // every byte counts, CRs included, so a stream of CRs can't run forever
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
            if (++consumed > MAX_LINE + 2) return null
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > MAX_LINE) return null
        }
        return buf.toString("UTF-8")
    }
}
