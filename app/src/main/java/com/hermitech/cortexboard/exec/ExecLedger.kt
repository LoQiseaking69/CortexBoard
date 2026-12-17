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

data class ExecAction(val id: String, val title: String, val owner: String, val due: String?, val status: String, val note: String)
data class ExecObjective(val id: String, val title: String, val seat: String, val due: String?, val percent: Int)
data class ExecRisk(val id: String, val title: String, val seat: String, val score: Int, val mitigation: String)
data class ExecBrief(val id: String, val subject: String, val objective: String, val seat: String, val evidence: List<String>, val risks: List<String>, val nextActions: List<String>)

data class ExecLedger(
    val revision: Long, val asOf: String, val decisions: List<ExecDecision>, val actions: List<ExecAction>,
    val objectives: List<ExecObjective>, val risks: List<ExecRisk>, val briefs: List<ExecBrief>,
) {
    val ready get() = decisions.filter { it.status == "ready" }.sortedBy { it.due ?: "9999" }
    val inReview get() = decisions.filter { it.status == "in_review" }
    val deferred get() = decisions.filter { it.status == "deferred" }
    val mine get() = active.filter { it.owner == "CEO" }
    val late get() = active.filter { it.owner != "CEO" && it.due != null && it.due < asOf }
    private val active get() = actions.filter { it.status in ACTIVE }.sortedBy { it.due ?: "9999" }

    companion object {
        private val ACTIVE = setOf("open", "in_progress", "blocked")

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
                actions = o.list("actions") { a -> ExecAction(a.getString("id"), a.getString("title"), a.getString("owner"), a.text("due"), a.getString("status"), a.optString("note")) },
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
