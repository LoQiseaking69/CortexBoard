package com.hermitech.cortexboard.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** exec_ledger.json was written by the Frank server's export_ledger tool. */
internal fun ledgerJson(): String = ExecLedgerTest::class.java.getResource("/exec_ledger.json")!!.readText()

class ExecLedgerTest {
    private val ledger = ExecLedger.parse(ledgerJson())

    @Test fun readsWhatTheServerExports() {
        val d = ledger.ready.single()
        assertEquals("Price the pilot", d.title)
        assertEquals(listOf("COO"), d.dissent)
        assertTrue(d.missing.isEmpty())
        assertEquals(listOf("CISO", "CTO"), ledger.inReview.single().missing)
        assertEquals("Sign the pilot agreement", ledger.mine.single().title)
        assertEquals("CTO", ledger.late.single().owner)
        assertEquals(33, ledger.objectives.single().percent)
        assertEquals(15, ledger.risks.single().score)
    }

    @Test fun progressHandlesFallingTargetsAndOvershoot() {
        assertEquals(50, ExecLedger.progress(10.0, 0.0, 5.0))
        assertEquals(100, ExecLedger.progress(0.0, 3.0, 9.0))
        assertEquals(0, ExecLedger.progress(0.0, 3.0, -1.0))
    }

    @Test fun notesCarryTheCaseAndTheAnswer() {
        val page = ExecNotes.decision(ledger.decisions.first { it.status == "rejected" })
        assertTrue(page.body.contains("“Not now”"))
        assertTrue(ExecNotes.decision(ledger.ready.single()).body.contains("**COO** oppose"))
        assertTrue(ExecNotes.brief(ledger.briefs.single()).body.contains("Demand is up (example.com, supported)"))
    }
}
