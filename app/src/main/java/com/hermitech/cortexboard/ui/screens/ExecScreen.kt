package com.hermitech.cortexboard.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.hermitech.cortexboard.Cortex
import com.hermitech.cortexboard.exec.ExecDecision
import com.hermitech.cortexboard.exec.ExecState
import com.hermitech.cortexboard.ui.NeonButton
import com.hermitech.cortexboard.ui.NeonChip
import com.hermitech.cortexboard.ui.NeonPanel
import com.hermitech.cortexboard.ui.SectionHeader
import com.hermitech.cortexboard.ui.TermField
import com.hermitech.cortexboard.ui.theme.Neon
import kotlinx.coroutines.launch

/** What the C-suite screen can do, so it can be shown in tests without a server. */
class ExecActions(
    val refresh: () -> Unit, val decide: (id: String, outcome: String, words: String) -> Unit,
    val ask: (String) -> Unit, val finish: (String) -> Unit, val openSys: () -> Unit,
)

@Composable
fun ExecScreen(c: Cortex, onOpenSys: () -> Unit) {
    val state by c.desk.state.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) { c.desk.refresh() }
    ExecContent(state, ExecActions(
        refresh = { scope.launch { runCatching { c.hub.refresh() }; c.desk.refresh() } },
        // Answers must reach the server even if the user leaves this tab straight away.
        decide = { id, outcome, words -> c.scope.launch { c.desk.decide(id, outcome, words) } },
        ask = { c.scope.launch { c.desk.ask(it) } },
        finish = { c.scope.launch { c.desk.finish(it) } },
        openSys = onOpenSys,
    ))
}

@Composable
fun ExecContent(state: ExecState, actions: ExecActions) {
    var request by rememberSaveable { mutableStateOf("") }
    val ledger = state.ledger

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 8.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            SectionHeader(when {
                state.busy -> "C-SUITE · SYNCING"
                state.connected -> "C-SUITE · LIVE"
                ledger != null -> "C-SUITE · OFFLINE COPY"
                else -> "C-SUITE"
            }, trailing = { NeonChip("REFRESH") { actions.refresh() } })
        }
        state.error?.let { item { Text(it, color = Neon.Red, style = MaterialTheme.typography.bodySmall) } }
        if (!state.connected && !state.busy) item {
            NeonPanel(Modifier.fillMaxWidth(), accent = Neon.Amber) {
                Text(if (ledger == null) "Connect your C-suite" else "Not connected. Showing the last copy.", color = Neon.Text, style = MaterialTheme.typography.titleSmall)
                Text("In SYS → MCP UPLINKS, add your Frank server's address ending in /mcp, with your CEO token.", color = Neon.Dim,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                NeonButton("OPEN SYS", Neon.Amber, onClick = actions.openSys)
            }
        }
        if (state.canDecide) item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val send = { if (request.isNotBlank()) { actions.ask(request.trim()); request = "" } }
                TermField(request, { request = it }, "ask the team for something", Modifier.weight(1f), onSubmit = send)
                Spacer(Modifier.width(8.dp))
                NeonButton("SEND", enabled = request.isNotBlank() && !state.busy, onClick = send)
            }
        }
        if (ledger == null) return@LazyColumn

        item { SectionHeader("YOUR CALL · ${ledger.ready.size}", Neon.Magenta) }
        if (ledger.ready.isEmpty()) item { Note("No decisions are waiting for you.") }
        items(ledger.ready, key = { it.id }) { d -> DecisionCard(d, state.canDecide && !state.busy) { outcome, words -> actions.decide(d.id, outcome, words) } }

        if (ledger.mine.isNotEmpty()) {
            item { SectionHeader("ON YOU · ${ledger.mine.size}", Neon.Lime) }
            items(ledger.mine, key = { it.id }) { a ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(a.title, color = Neon.Text, style = MaterialTheme.typography.bodyMedium)
                        val late = a.due != null && a.due < ledger.asOf
                        Text(a.id + (a.due?.let { if (late) " · late, was $it" else " · due $it" } ?: ""), color = if (late) Neon.Red else Neon.Dim, style = MaterialTheme.typography.labelSmall)
                    }
                    if (state.canDecide) NeonButton("DONE", Neon.Lime, enabled = !state.busy) { actions.finish(a.id) }
                }
            }
        }
        if (ledger.late.isNotEmpty()) {
            item { SectionHeader("SLIPPING · ${ledger.late.size}", Neon.Red) }
            items(ledger.late, key = { it.id }) { a -> Note("${a.owner}: ${a.title} (was ${a.due})") }
        }
        val waiting = ledger.inReview + ledger.deferred
        if (waiting.isNotEmpty()) {
            item { SectionHeader("IN PROGRESS · ${waiting.size}", Neon.Amber) }
            items(waiting, key = { it.id }) { d -> DecisionCard(d, state.canDecide && !state.busy) { outcome, words -> actions.decide(d.id, outcome, words) } }
        }
        if (ledger.objectives.isNotEmpty()) {
            item { SectionHeader("OBJECTIVES", Neon.Cyan) }
            items(ledger.objectives, key = { it.id }) { o ->
                Column {
                    Row {
                        Text("${o.title} (${o.seat})", color = Neon.Text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Text("${o.percent}%", color = Neon.Cyan, style = MaterialTheme.typography.bodyMedium)
                    }
                    Box(Modifier.fillMaxWidth().padding(top = 4.dp).height(4.dp).background(Neon.Faint)) {
                        Box(Modifier.fillMaxWidth(o.percent / 100f).height(4.dp).background(Neon.Cyan))
                    }
                }
            }
        }
        if (ledger.risks.isNotEmpty()) {
            item { SectionHeader("TOP RISKS", Neon.Red) }
            items(ledger.risks.take(5), key = { it.id }) { r -> Note("${r.score}/25 · ${r.title} (${r.seat}). ${r.mitigation}") }
        }
    }
}

@Composable
private fun Note(text: String) = Text(text, color = Neon.Dim, style = MaterialTheme.typography.bodySmall)

@Composable
private fun DecisionCard(d: ExecDecision, canDecide: Boolean, onAnswer: (outcome: String, words: String) -> Unit) {
    var open by rememberSaveable(d.id) { mutableStateOf(false) }
    NeonPanel(Modifier.fillMaxWidth(), accent = if (d.status == "ready") Neon.Magenta else Neon.Amber, onClick = { open = !open }) {
        Text(d.title, color = Neon.Text, style = MaterialTheme.typography.titleMedium)
        Text(listOfNotNull(d.id, d.category, "${d.impact} impact", d.due?.let { "due $it" }, if (d.status == "deferred") "deferred" else null).joinToString(" · "),
            color = Neon.Dim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(vertical = 4.dp))
        Text("Advice: ${d.recommendation}", color = Neon.Text, style = MaterialTheme.typography.bodySmall)
        if (d.dissent.isNotEmpty()) Text("Against: ${d.dissent.joinToString(", ")}", color = Neon.Red, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        if (d.missing.isNotEmpty()) Text("Waiting for: ${d.missing.joinToString(", ")}", color = Neon.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        if (open) {
            Detail("CONTEXT", d.context)
            Detail("OPTIONS", d.options.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n"))
            d.positions.forEach { p -> Detail("${p.seat} · ${p.stance.replace('_', ' ').uppercase()}", p.reasoning + p.conditions.joinToString("") { "\n• $it" }) }
            Detail("TO UNDO IT", d.undo)
        }
        if (canDecide) Answer(d, onAnswer)
        Text(if (open) "tap to close" else "tap for the full case", color = Neon.Dim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
    }
}

private val ANSWERS = listOf(Triple("approved", "APPROVE", Neon.Lime), Triple("rejected", "REJECT", Neon.Red), Triple("deferred", "DEFER", Neon.Amber))

/** Two steps, so a stray tap can't decide anything: choose an answer, then confirm it with any conditions. */
@Composable
private fun Answer(d: ExecDecision, onAnswer: (outcome: String, words: String) -> Unit) {
    var choice by rememberSaveable(d.id) { mutableStateOf<String?>(null) }
    var words by rememberSaveable(d.id) { mutableStateOf("") }
    val picked = ANSWERS.firstOrNull { it.first == choice }
    if (picked == null) {
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            ANSWERS.filter { it.first != d.status }.forEach { (outcome, verb, color) -> NeonButton(verb, color) { choice = outcome } }
        }
        return
    }
    val (outcome, verb, color) = picked
    if (d.missing.isNotEmpty()) Text("You'd be deciding without ${d.missing.joinToString(", ")}.", color = Neon.Amber,
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    TermField(words, { words = it }, "conditions or reason (optional)", Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = false, accent = color)
    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NeonButton("CONFIRM $verb", color) {
            onAnswer(outcome, words.trim().ifBlank { "${verb.lowercase().replaceFirstChar(Char::uppercase)} (tapped in CortexBoard)" })
            choice = null; words = ""
        }
        NeonButton("CANCEL", Neon.Dim) { choice = null }
    }
}

@Composable
private fun Detail(label: String, text: String) {
    Text(label, color = Neon.Cyan, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
    Text(text, color = Neon.Text, style = MaterialTheme.typography.bodySmall)
}
