package com.hermitech.cortexboard.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class BoundedIoTest {
    private fun reader(s: String) = ByteArrayInputStream(s.toByteArray()).bufferedReader()

    @Test fun readsLinesWithAnyEnding() {
        val r = reader("data: a\r\ndata: b\rc\n\nlast")
        assertEquals("data: a", BoundedIo.readLineCapped(r, 100))
        assertEquals("data: b", BoundedIo.readLineCapped(r, 100))
        assertEquals("c", BoundedIo.readLineCapped(r, 100))
        assertEquals("", BoundedIo.readLineCapped(r, 100))
        assertEquals("last", BoundedIo.readLineCapped(r, 100))
        assertNull(BoundedIo.readLineCapped(r, 100))
    }

    @Test fun stopsALineThatNeverEnds() {
        assertThrows(IOException::class.java) { BoundedIo.readLineCapped(reader("x".repeat(1000)), 100) }
    }

    @Test fun capsWholeBodiesAndTruncatesErrorText() {
        assertEquals("abc", BoundedIo.readCapped(ByteArrayInputStream("abc".toByteArray()), 10))
        assertThrows(IOException::class.java) { BoundedIo.readCapped(ByteArrayInputStream(ByteArray(11) { 65 }), 10) }
        assertEquals("AAAA", BoundedIo.readPrefix(ByteArrayInputStream(ByteArray(50) { 65 }), 4))
    }
}
