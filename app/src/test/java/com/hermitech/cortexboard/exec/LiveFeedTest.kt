package com.hermitech.cortexboard.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

internal fun liveJson(): String = LiveFeedTest::class.java.getResource("/live_feed.json")!!.readText()
internal fun liveLedgerJson(): String = LiveFeedTest::class.java.getResource("/exec_ledger_live.json")!!.readText()

class LiveFeedTest {
    private val page = LiveFeed.parse(liveJson())

    @Test fun readsTheFeedAndEachSeatsCurrentWork() {
        assertEquals(6, page.entries.size)
        assertEquals(10, page.seats.size)
        val cto = page.seats.first { it.seat == "CTO" }
        assertEquals("blocked", cto.workingState); assertEquals("A-22", cto.workingRef)
        assertNull(page.seats.first { it.seat == "CPO" }.lastAt)
        assertEquals(page.entries.last().seq, page.next)
        assertNull("no seat on Frank's inbound relay", page.entries.first().seat)
    }

    @Test fun onlyRecordChangesTriggerALedgerReread() {
        val byKind = page.entries.associateBy { it.summary.take(12) }
        assertTrue(page.entries.first { it.kind == "inbound" }.changesLedger)
        assertTrue(page.entries.first { it.kind == "write" && it.ok }.changesLedger)
        assertFalse(page.entries.first { it.kind == "read" }.changesLedger)
        assertFalse("a refused write changed nothing", page.entries.first { it.kind == "write" && !it.ok }.changesLedger)
        assertTrue(byKind.isNotEmpty())
    }

    @Test fun mergingKeepsOrderDropsDuplicatesAndCaps() {
        val a = page.entries.take(4); val b = page.entries.drop(2)
        val merged = LiveFeed.merge(a, b)
        assertEquals(page.entries.map { it.seq }, merged.map { it.seq })
        assertEquals(3, LiveFeed.merge(a, b, cap = 3).size)
        assertEquals(page.entries.last().seq, LiveFeed.merge(a, b, cap = 3).last().seq)
        assertEquals(a, LiveFeed.merge(a, emptyList()))
    }

    @Test fun agesReadLikeAClock() {
        val now = Instant.parse("2026-12-21T04:00:00Z").toEpochMilli()
        assertEquals("now", LiveFeed.ago("2026-12-21T03:59:55Z", now))
        assertEquals("42s", LiveFeed.ago("2026-12-21T03:59:18Z", now))
        assertEquals("5m", LiveFeed.ago("2026-12-21T03:55:00Z", now))
        assertEquals("3h", LiveFeed.ago("2026-12-21T01:00:00Z", now))
        assertEquals("—", LiveFeed.ago(null, now)); assertEquals("—", LiveFeed.ago("garbage", now))
        assertTrue(LiveFeed.isLive("2026-12-21T03:59:00Z", now)); assertFalse(LiveFeed.isLive("2026-12-21T03:50:00Z", now))
    }

    @Test fun theLedgerCarriesAgentWorkForEveryTab() {
        val l = ExecLedger.parse(liveLedgerJson())
        assertEquals(listOf("SM-17"), l.unreadSeatNotes.map { it.id })
        assertEquals("SM-17", l.messages.single().replyTo)
        assertEquals("IN-1", l.openInbound.single().id)
        val groups = l.agentActions
        assertTrue("CTO comes before CMO and CHRO", groups.keys.indexOf("CTO") < groups.keys.indexOf("CMO") && groups.keys.indexOf("CMO") < groups.keys.indexOf("CHRO"))
        assertFalse("the CEO's own actions stay out of agent work", groups.containsKey("CEO"))
        assertEquals("A-6", l.agentDone.first().id)
        val cols = l.boardColumns().toMap()
        assertTrue(cols.getValue("BLOCKED").any { it.id == "A-12" })
        assertTrue(cols.getValue("WORKING").any { it.id == "W-1" && it.who == "CTO · code-reviewer" })
        assertTrue(cols.getValue("QUEUED").any { it.id == "A-30" })
        assertTrue(cols.getValue("DONE").any { it.id == "A-6" })
        assertTrue(l.actions.first { it.id == "A-30" }.byAgent)
    }

    @Test fun anOlderExportWithoutTheNewListsStillParses() {
        val l = ExecLedger.parse(ledgerJson())
        assertTrue(l.seatNotes.isEmpty() && l.messages.isEmpty() && l.work.isEmpty() && l.inbound.isEmpty())
    }
}
