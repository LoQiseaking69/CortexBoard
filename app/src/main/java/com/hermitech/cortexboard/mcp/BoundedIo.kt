package com.hermitech.cortexboard.mcp

import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import kotlin.concurrent.thread

/** Reading remote responses without letting a server make us hold unbounded text. */
object BoundedIo {
    const val MAX_RESPONSE_CHARS = 4 shl 20

    fun readCapped(input: InputStream, maxChars: Int): String = input.bufferedReader().use { r ->
        val sb = StringBuilder()
        val buf = CharArray(8192)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("request cancelled")
            val n = r.read(buf)
            if (n < 0) break
            sb.append(buf, 0, n)
            if (sb.length > maxChars) throw IOException("response larger than ${maxChars shr 20} MB")
        }
        sb.toString()
    }

    /** The first [maxChars] characters, for error messages; never throws for size. */
    fun readPrefix(input: InputStream, maxChars: Int): String = input.bufferedReader().use { r ->
        val buf = CharArray(maxChars)
        var n = 0
        while (n < maxChars) {
            val k = r.read(buf, n, maxChars - n)
            if (k < 0) break
            n += k
        }
        String(buf, 0, n)
    }

    /**
     * Reads one line of at most [maxChars] characters (LF, CRLF or CR ends it).
     * Returns null at end of stream; throws once the line would pass the cap, before it is held.
     */
    fun readLineCapped(r: BufferedReader, maxChars: Int): String? = readLineWithEnding(r, maxChars)?.first

    /** Like [readLineCapped], also giving how many characters the line ending used (0, 1 or 2). */
    internal fun readLineWithEnding(r: BufferedReader, maxChars: Int): Pair<String, Int>? {
        val sb = StringBuilder()
        while (true) {
            // Checked per character: a slow, unterminated line must not outlive a cancel.
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("request cancelled")
            val c = r.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString() to 0
            if (c == '\n'.code) return sb.toString() to 1
            if (c == '\r'.code) {
                r.mark(1)
                if (r.read() == '\n'.code) return sb.toString() to 2
                r.reset()
                return sb.toString() to 1
            }
            if (sb.length >= maxChars) throw IOException("response line longer than the ${MAX_RESPONSE_CHARS shr 20} MB limit")
            sb.append(c.toChar())
        }
    }

    /**
     * Reads a Server-Sent Events response until the JSON-RPC message with [wantId] arrives.
     * Every character read, blank lines and both characters of a CRLF included, counts toward [maxChars], so a server that
     * streams endless empty lines or comments still hits the limit.
     */
    fun readSseResponse(r: BufferedReader, wantId: String?, maxChars: Int): JSONObject? {
        val data = StringBuilder()
        var total = 0L
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("request cancelled")
            val (line, ending) = readLineWithEnding(r, (maxChars - total).coerceIn(0, Int.MAX_VALUE.toLong()).toInt()) ?: break
            total += line.length + ending
            if (total > maxChars) throw IOException("response larger than ${maxChars shr 20} MB")
            when {
                line.startsWith("data:") -> data.append(line.removePrefix("data:").trimStart())
                line.isEmpty() && data.isNotEmpty() -> {
                    val obj = runCatching { JSONObject(data.toString()) }.getOrNull()
                    data.setLength(0)
                    if (obj != null && obj.has("id") && obj.get("id").toString() == wantId) return obj
                }
            }
        }
        return if (data.isNotEmpty()) runCatching { JSONObject(data.toString()) }.getOrNull() else null
    }

    /**
     * Runs blocking network work on its own thread so that cancelling the coroutine (a timeout,
     * a closed screen) returns to the caller at once, whatever the socket is doing.
     *
     * On cancel, [close] runs on a separate thread (some HTTP stacks make disconnect wait for the
     * stuck read) and the worker is interrupted; [readSseResponse] stops at the next line, and the
     * connection's own read timeout ends a read that never returns. The caller never waits for it.
     */
    suspend fun <T> closeOnCancel(close: () -> Unit, block: () -> T): T = suspendCancellableCoroutine { cont ->
        val worker = thread(name = "cortex-uplink-io", isDaemon = true) {
            val result = runCatching(block)
            if (cont.isActive) cont.resumeWith(result)
        }
        cont.invokeOnCancellation {
            worker.interrupt()
            thread(name = "cortex-uplink-close", isDaemon = true) { runCatching(close) }
        }
    }
}
