package com.hermitech.cortexboard.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermitech.cortexboard.exec.BoardItem
import com.hermitech.cortexboard.exec.ExecAction
import com.hermitech.cortexboard.exec.ExecLedger
import com.hermitech.cortexboard.ui.ChipShape
import com.hermitech.cortexboard.ui.NeonPanel
import com.hermitech.cortexboard.ui.SectionHeader
import com.hermitech.cortexboard.ui.theme.Neon

/**
 * The C-suite's work, shown inside TASKS and BOARD. It is read from the ledger and kept apart from
 * the CEO's own tasks and cards: every agent item carries the ◆ mark and its agent's colour, and
 * none of it can be edited here (the seats own it; the CEO answers in EXEC).
 */
private fun statusColor(status: String): Color = when (status) {
    "blocked", "returned" -> Neon.Red
    "in_progress", "submitted" -> Neon.Amber
    "done", "accepted" -> Neon.Lime
    else -> Neon.Cyan
}

private fun columnColor(col: String): Color = when (col) { "QUEUED" -> Neon.Cyan; "WORKING" -> Neon.Amber; "BLOCKED" -> Neon.Red; else -> Neon.Lime }

/** TASKS → AGENTS: each seat's open actions, soonest first, then what they finished lately. */
@Composable
fun AgentTaskList(ledger: ExecLedger?, holders: Map<String, String>, connected: Boolean) {
    if (ledger == null) {
        Text(if (connected) "Loading the ledger…" else "Connect your Frank server in SYS to see every seat's tasks here.",
            color = Neon.Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        return
    }
    val groups = ledger.agentActions
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "legend") {
            Text("◆ agent work from the C-suite ledger · read-only here · live", color = Neon.Magenta.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall)
        }
        if (groups.isEmpty()) item(key = "none") { Text("No open agent tasks.", color = Neon.Dim, style = MaterialTheme.typography.bodySmall) }
        groups.forEach { (owner, list) ->
            val agent = holders[owner] ?: ""
            item(key = "h-$owner") {
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("◆ $owner", color = AgentStyle.color(agent), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                    Text("  ${AgentStyle.label(agent)} · ${list.size} open" + list.count { it.status == "blocked" }.let { if (it > 0) " · $it blocked" else "" },
                        color = Neon.Dim, style = MaterialTheme.typography.labelSmall)
                }
            }
            items(list, key = { "a-" + it.id }) { a -> AgentTaskRow(a, ledger.asOf, AgentStyle.color(agent)) }
        }
        if (ledger.agentDone.isNotEmpty()) {
            item(key = "done-h") { SectionHeader("RECENTLY DONE · ${ledger.agentDone.size}", Neon.Lime) }
            items(ledger.agentDone, key = { "d-" + it.id }) { a -> AgentTaskRow(a, ledger.asOf, AgentStyle.color(holders[a.owner] ?: "")) }
        }
    }
}

@Composable
private fun AgentTaskRow(a: ExecAction, today: String, tint: Color) {
    var open by rememberSaveable(a.id) { mutableStateOf(false) }
    val late = a.due != null && a.due < today && a.status != "done"
    Row(
        Modifier.fillMaxWidth().background(Neon.Panel.copy(alpha = 0.9f), ChipShape).border(1.dp, tint.copy(alpha = 0.35f), ChipShape).clickable { open = !open },
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(3.dp).height(if (open) 80.dp else 44.dp).background(tint))
        Text("◆", color = tint, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 6.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp, horizontal = 2.dp)) {
            Text(a.title, color = if (a.status == "done") Neon.Dim else Neon.Text, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) 8 else 2, overflow = TextOverflow.Ellipsis)
            Row {
                Text(a.status.replace('_', ' ').uppercase(), color = statusColor(a.status), style = MaterialTheme.typography.labelSmall)
                Text("  ${a.id}" + (a.decisionId?.let { " · $it" } ?: ""), color = Neon.Dim, style = MaterialTheme.typography.labelSmall)
                a.due?.let { Text(if (late) "  · late, was $it" else "  · due $it", color = if (late) Neon.Red else Neon.Amber, style = MaterialTheme.typography.labelSmall) }
            }
            if (a.note.isNotBlank()) Text(a.note, color = Neon.Dim, style = MaterialTheme.typography.bodySmall, maxLines = if (open) 20 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
}

/** BOARD → C-SUITE: every agent action and sub-agent work order as a card, by where it stands. */
@Composable
fun AgentBoard(ledger: ExecLedger?, holders: Map<String, String>) {
    if (ledger == null) {
        Text("Connect your Frank server in SYS to see the C-suite board.", color = Neon.Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        return
    }
    val columns = ledger.boardColumns()
    Text("◆ live from the C-suite ledger · cards move as the seats work", color = Neon.Magenta.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp))
    LazyRow(Modifier.fillMaxSize().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(columns, key = { it.first }) { (col, cards) ->
            NeonPanel(Modifier.width(270.dp).fillMaxHeight(), accent = columnColor(col)) {
                Text("$col · ${cards.size}", color = columnColor(col), style = MaterialTheme.typography.titleSmall)
                LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (cards.isEmpty()) item { Text("—", color = Neon.Faint, style = MaterialTheme.typography.bodySmall) }
                    items(cards, key = { it.id }) { card -> AgentCard(card, holders) }
                }
            }
        }
    }
}

@Composable
private fun AgentCard(card: BoardItem, holders: Map<String, String>) {
    var open by rememberSaveable(card.id) { mutableStateOf(false) }
    val seat = card.who.substringBefore(" ")
    val tint = AgentStyle.color(holders[seat] ?: "")
    NeonPanel(Modifier.fillMaxWidth(), accent = tint.copy(alpha = 0.5f), onClick = { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("◆ ${card.who}", color = tint, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(card.id, color = Neon.Dim, style = MaterialTheme.typography.labelSmall)
        }
        Text(card.title, color = Neon.Text, style = MaterialTheme.typography.bodyMedium, maxLines = if (open) 10 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        Text(listOfNotNull(card.status.replace('_', ' '), card.due?.let { "due $it" }).joinToString(" · "), color = statusColor(card.status), style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
        if (open && card.detail.isNotBlank()) Text(card.detail, color = Neon.Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
    }
}
