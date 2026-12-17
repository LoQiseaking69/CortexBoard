package com.hermitech.cortexboard.mcp

/**
 * Which tools the on-device brain may see. Two jobs: keep the CEO's approval out of a model's
 * reach, and keep tool descriptions from filling a small model's context.
 */
object ToolPolicy {
    /** An uplink that offers this tool is the C-suite ledger. */
    const val LEDGER_MARKER = "export_ledger"
    /** All the brain needs from the ledger. Everything else there is the CEO's or the executives' to use. */
    private val LEDGER_FOR_BRAIN = setOf("daily_brief", "list_decisions", "get_decision", "list_actions")

    fun visibleToBrain(tool: String, serverTools: Collection<String>): Boolean =
        tool != "record_ceo_decision" && (LEDGER_MARKER !in serverTools || tool in LEDGER_FOR_BRAIN)

    /**
     * Keeps every local tool, then uplink tools in order while their signatures fit. English JSON
     * runs at about 3.5 characters a token; a prompt over the limit would fail outright.
     */
    fun fit(tools: List<McpTool>, maxTokens: Int): List<McpTool> {
        var left = (maxTokens * 3.5).toInt()
        return tools.sortedBy { it.source != "local" }.filter { t ->
            val size = t.toQwenFunction().toString().length
            if (t.source == "local") { left -= size; true } else if (size <= left) { left -= size; true } else false
        }
    }
}
