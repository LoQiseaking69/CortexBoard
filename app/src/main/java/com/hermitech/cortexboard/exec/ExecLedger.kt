package com.hermitech.cortexboard.exec

import org.json.JSONArray
import org.json.JSONObject

/** The C-suite ledger as Frank's server exports it. Pure parsing and formatting, so it is unit tested. */
data class ExecPosition(val seat: String, val stance: String, val reasoning: String, val conditions: List<String>)

data class ExecDecision(
    val id: String, val title: String, val context: String, val category: String, val impact: String, val sponsor: String,
    val options: List<String>, val recommendation: String, val undo: String, val due: String?, val status: String,
    val required: List<String>, val positions: List<ExecPosition>, val answer: String?,
) {
    val missing: List<String> get() = required.filter { s -> positions.none { it.seat == s } }
    val dissent: List<String> get() = positions.filter { it.stance == "oppose" }.map { it.seat }
}

data class ExecAction(
    val id: String, val title: String, val owner: String, val due: String?, val status: String, val note: String,
    val createdBy: String = "", val updatedAt: String = "", val decisionId: String? = null,
) {
    /** Made or owned by an agent rather than the CEO, so screens can mark it as agent work. */
    val byAgent: Boolean get() = owner != "CEO" || (createdBy.isNotBlank() && createdBy != "ceo")
}

/** A note the CEO or Frank sent to one seat. */
data class ExecSeatNote(val id: String, val to: String, val from: String, val text: String, val urgency: String, val createdAt: String, val readAt: String?, val readBy: String?)
/** A note a seat queued for Frank to pass to the CEO. */
data class ExecMessage(val id: String, val from: String, val text: String, val urgency: String, val createdAt: String, val deliveredAt: String?, val replyTo: String?)
/** A seat's sub-agent work order. */
data class ExecWork(val id: String, val seat: String, val specialist: String, val brief: String, val status: String, val round: Int, val actionId: String?, val updatedAt: String)
/** A text from outside the company, already labelled as outside words by the server. */
data class ExecInbound(val id: String, val label: String, val createdAt: String, val replied: Boolean, val closed: Boolean)
data class ExecObjective(val id: String, val title: String, val seat: String, val due: String?, val percent: Int)
data class ExecRisk(val id: String, val title: String, val seat: String, val score: Int, val mitigation: String)
data class ExecBrief(val id: String, val subject: String, val objective: String, val seat: String, val evidence: List<String>, val risks: List<String>, val nextActions: List<String>)

/** One card on the C-suite board. */
data class BoardItem(val id: String, val title: String, val who: String, val status: String, val due: String?, val detail: String, val column: String)

data class ExecLedger(
    val revision: Long, val asOf: String, val decisions: List<ExecDecision>, val actions: List<ExecAction>,
    val objectives: List<ExecObjective>, val risks: List<ExecRisk>, val briefs: List<ExecBrief>,
    val seatNotes: List<ExecSeatNote> = emptyList(), val messages: List<ExecMessage> = emptyList(),
    val work: List<ExecWork> = emptyList(), val inbound: List<ExecInbound> = emptyList(),
) {
    val ready get() = decisions.filter { it.status == "ready" }.sortedBy { it.due ?: "9999" }
    val inReview get() = decisions.filter { it.status == "in_review" }
    val deferred get() = decisions.filter { it.status == "deferred" }
    val mine get() = active.filter { it.owner == "CEO" }
    val late get() = active.filter { it.owner != "CEO" && it.due != null && it.due < asOf }
    private val active get() = actions.filter { it.status in ACTIVE }.sortedBy { it.due ?: "9999" }
    /** Every seat's open work, grouped by owner seat, for TASKS. */
    val agentActions get() = active.filter { it.owner != "CEO" }.groupBy { it.owner }.toSortedMap(compareBy { SEAT_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } })
    /** Recently finished agent work, newest first. */
    val agentDone get() = actions.filter { it.owner != "CEO" && it.status == "done" }.sortedByDescending { it.updatedAt }.take(20)
    val unreadSeatNotes get() = seatNotes.filter { it.readAt == null }
    val openInbound get() = inbound.filter { !it.closed }

    /** Agent work as board cards: requests and actions by status, plus sub-agent work orders. */
    fun boardColumns(): List<Pair<String, List<BoardItem>>> {
        val items = actions.filter { it.owner != "CEO" && it.status != "cancelled" }.map {
            BoardItem(it.id, it.title, it.owner, it.status, it.due, it.note, if (it.status == "done") "DONE" else if (it.status == "open") "QUEUED" else if (it.status == "blocked") "BLOCKED" else "WORKING")
        } + work.filter { it.status != "cancelled" }.map {
            BoardItem(it.id, it.brief.lineSequence().first().take(160), "${it.seat} · ${it.specialist}", it.status, null, "round ${it.round}" + (it.actionId?.let { a -> " · for $a" } ?: ""),
                when (it.status) { "assigned" -> "QUEUED"; "accepted" -> "DONE"; "returned" -> "BLOCKED"; else -> "WORKING" })
        }
        return BOARD_COLUMNS.map { col -> col to items.filter { it.column == col }.let { l -> if (col == "DONE") l.takeLast(25).reversed() else l } }
    }

    companion object {
        private val ACTIVE = setOf("open", "in_progress", "blocked")
        val SEAT_ORDER = listOf("COO", "CTO", "CFO", "CPO", "CMO", "CRO", "CIO", "CISO", "GC", "CHRO", "EA")
        val BOARD_COLUMNS = listOf("QUEUED", "WORKING", "BLOCKED", "DONE")

        fun parse(text: String): ExecLedger = JSONObject(text).let { o ->
            ExecLedger(
                revision = o.getLong("revision"), asOf = o.getString("as_of"),
                decisions = o.list("decisions") { d ->
                    ExecDecision(
                        d.getString("id"), d.getString("title"), d.optString("context"), d.optString("category"), d.optString("impact"),
                        d.optString("sponsor"), d.strings("options"), d.optString("recommendation"), d.optString("undo"), d.text("due"),
                        d.getString("status"), d.strings("required"),
                        d.list("positions") { p -> ExecPosition(p.getString("seat"), p.getString("stance"), p.optString("reasoning"), p.strings("conditions")) },
                        d.optJSONObject("resolution")?.let { r -> "${r.optString("outcome")} on ${r.optString("at").take(10)}: “${r.optString("words")}”" },
                    )
                },
                actions = o.list("actions") { a -> ExecAction(a.getString("id"), a.getString("title"), a.getString("owner"), a.text("due"), a.getString("status"), a.optString("note"),
                    a.optString("created_by"), a.optString("updated_at"), a.text("decision_id")) },
                objectives = o.list("objectives") { x -> x }.filter { it.optString("status") == "active" }.map { x ->
                    val done = x.list("key_results") { k -> progress(k.getDouble("start"), k.getDouble("target"), k.getDouble("current")) }
                    ExecObjective(x.getString("id"), x.getString("title"), x.getString("seat"), x.text("due"), if (done.isEmpty()) 0 else done.average().toInt())
                },
                risks = o.list("risks") { x -> x }.filter { it.optString("status") == "open" }
                    .map { r -> ExecRisk(r.getString("id"), r.getString("title"), r.getString("seat"), r.getInt("likelihood") * r.getInt("impact"), r.optString("mitigation")) }
                    .sortedByDescending { it.score },
                briefs = o.list("briefs") { b ->
                    ExecBrief(b.getString("id"), b.getString("subject"), b.optString("objective"), b.getString("seat"),
                        b.list("evidence") { e -> "${e.optString("finding")} (${e.optString("source")}, ${e.optString("confidence")})" }, b.strings("risks"), b.strings("next_actions"))
                },
                seatNotes = o.list("seat_messages") { m -> ExecSeatNote(m.getString("id"), m.optString("to"), m.optString("from"), m.optString("text"), m.optString("urgency"), m.optString("created_at"), m.text("read_at"), m.text("read_by")) },
                messages = o.list("messages") { m -> ExecMessage(m.getString("id"), m.optString("from"), m.optString("text"), m.optString("urgency"), m.optString("created_at"), m.text("delivered_at"), m.text("reply_to")) },
                work = o.list("work_orders") { w -> ExecWork(w.getString("id"), w.optString("seat"), w.optString("specialist"), w.optString("brief"), w.optString("status"), w.optInt("round", 1), w.text("action_id"), w.optString("updated_at")) },
                inbound = o.list("inbound") { m -> ExecInbound(m.getString("id"), m.optString("label"), m.optString("created_at"), m.optJSONObject("reply")?.optBoolean("ok") == true, m.text("closed_at") != null) },
            )
        }

        fun progress(start: Double, target: Double, current: Double): Int =
            if (start == target) 0 else (((current - start) / (target - start)).coerceIn(0.0, 1.0) * 100).toInt()

        private fun JSONObject.text(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
        private fun JSONObject.strings(key: String): List<String> = optJSONArray(key).orEmpty { a, i -> a.optString(i) }
        private fun <T> JSONObject.list(key: String, map: (JSONObject) -> T): List<T> = optJSONArray(key).orEmpty { a, i -> map(a.getJSONObject(i)) }
        private fun <T> JSONArray?.orEmpty(get: (JSONArray, Int) -> T): List<T> = this?.let { a -> (0 until a.length()).map { get(a, it) } } ?: emptyList()
    }
}

/** Vault copies of ledger entries. The ledger stays the original; these make it searchable and linkable offline. */
object ExecNotes {
    data class Page(val title: String, val folder: String, val tags: List<String>, val summary: String, val body: String)

    private const val FOOTER = "\n---\n*Copied from the C-suite ledger. Changes made here are replaced at the next sync.*\n"

    fun decision(d: ExecDecision) = Page("Decision ${d.id}", "Executive/Decisions", listOf("executive", "decision", d.category), "${d.status.replace('_', ' ')}: ${d.title}".take(180), buildString {
        append("# ${d.title}\n\n- status: ${d.status.replace('_', ' ')}\n- type: ${d.category}, ${d.impact} impact\n- sponsor: ${d.sponsor}\n")
        d.due?.let { append("- due: $it\n") }
        d.answer?.let { append("- answer: $it\n") }
        append("\n## Context\n${d.context}\n")
        section("Options", d.options)
        append("\n## Recommendation\n${d.recommendation}\n\n## How to undo it\n${d.undo}\n")
        section("Positions", d.positions.map { p -> "**${p.seat}** ${p.stance.replace('_', ' ')}: ${p.reasoning}" + (if (p.conditions.isEmpty()) "" else " Conditions: ${p.conditions.joinToString("; ")}") })
        append(FOOTER)
    })

    fun brief(b: ExecBrief) = Page("Executive Brief · ${b.id}", "Executive/Briefs", listOf("executive", "brief", b.seat.lowercase()), b.subject.take(180), buildString {
        append("# ${b.subject}\n\n- from: ${b.seat}\n\n## Objective\n${b.objective}\n")
        section("Evidence", b.evidence); section("Risks", b.risks); section("Next actions", b.nextActions)
        append(FOOTER)
    })

    private fun StringBuilder.section(title: String, lines: List<String>) {
        if (lines.isNotEmpty()) append("\n## $title\n").also { lines.forEach { l -> append("- ").append(l.replace('\n', ' ')).append('\n') } }
    }
}
