package com.hermitech.cortexboard.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPolicyTest {
    @Test fun theBrainNeverSeesTheApprovalTool() {
        assertFalse(ToolPolicy.visibleToBrain("record_ceo_decision", listOf("record_ceo_decision")))
        val ledger = listOf("export_ledger", "record_ceo_decision", "assign_action", "daily_brief")
        assertEquals(listOf("daily_brief"), ledger.filter { ToolPolicy.visibleToBrain(it, ledger) })
        assertTrue(ToolPolicy.visibleToBrain("create_issue", listOf("create_issue")))
    }

    @Test fun uplinkToolsAreDroppedBeforeLocalOnes() {
        fun t(n: String, source: String, size: Int = 10) = McpTool(n, "x".repeat(size), schema { }, source)
        val kept = ToolPolicy.fit(listOf(t("big", "srv", 5000), t("small", "srv"), t("read_note", "local", 2000)), 1000).map { it.name }
        assertEquals(listOf("read_note", "small"), kept)
    }
}
