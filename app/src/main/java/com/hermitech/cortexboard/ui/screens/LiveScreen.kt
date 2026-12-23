package com.hermitech.cortexboard.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hermitech.cortexboard.Cortex
import com.hermitech.cortexboard.exec.ExecLedger
import com.hermitech.cortexboard.exec.LiveEntry
import com.hermitech.cortexboard.exec.LiveFeed
import com.hermitech.cortexboard.exec.LiveState
import com.hermitech.cortexboard.exec.SeatPulse
import com.hermitech.cortexboard.ui.ChipShape
import com.hermitech.cortexboard.ui.NeonButton
import com.hermitech.cortexboard.ui.NeonChip
import com.hermitech.cortexboard.ui.NeonPanel
import com.hermitech.cortexboard.ui.PulseDot
import com.hermitech.cortexboard.ui.SectionHeader
import com.hermitech.cortexboard.ui.theme.Neon
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Colours that tell the agents apart at a glance, everywhere agent work is shown. */
object AgentStyle {
    fun color(agent: String): Color = when {
        agent == "claude" -> Neon.Cyan
        agent == "manus" -> Neon.Amber
        agent.startsWith("hermes") -> Neon.Magenta
        agent == "chatgpt" -> Neon.Lime
        agent == "frank" -> Color(0xFF9DB7FF)
        agent == "ceo" -> Neon.Text
        else -> Neon.Dim
    }

    fun label(agent: String): String = when (agent) {
        "hermes_cmo", "hermes_cro", "hermes_cpo", "hermes_ciso" -> "hermes·" + agent.removePrefix("hermes_")
        else -> agent
    }

    /** A glyph and colour for each kind of event. */
    fun kind(e: LiveEntry): Pair<String, Color> = when {
        !e.ok -> "✕" to Neon.Red
        e.kind == "note" && e.state == "blocked" -> "■" to Neon.Red
        e.kind == "note" && e.state == "done" -> "✓" to Neon.Lime
        e.kind == "note" -> "▸" to Neon.Lime
        e.kind == "write" -> "◆" to Neon.Cyan
        e.kind == "call" -> "☎" to Neon.Magenta
        e.kind == "text" -> "✉" to Neon.Amber
        e.kind == "inbound" -> "⇣" to Neon.Amber
        else -> "·" to Neon.Dim
    }
}

class LiveActions(val refresh: () -> Unit, val openSys: () -> Unit)

private enum class LiveView(val label: String) { STREAM("STREAM"), SEATS("SEATS"), INBOX("INBOX") }

@Composable
fun LiveScreen(c: Cortex, onOpenSys: () -> Unit) {
    val live by c.live.state.collectAsState()
    val desk by c.desk.state.collectAsState()
    val scope = rememberCoroutineScope()
    DisposableEffect(Unit) {
        c.live.watching = true
        c.live.resume()
        onDispose { c.live.watching = false }
    }
    LaunchedEffect(Unit) { c.live.refresh() }
    LiveContent(live, desk.ledger, LiveActions(refresh = { scope.launch { runCatching { c.hub.refresh() }; c.live.refresh(); c.desk.refresh() } }, openSys = onOpenSys))
}

@Composable
fun LiveContent(live: LiveState, ledger: ExecLedger?, actions: LiveActions, now: Long? = null) {
    var view by rememberSaveable { mutableStateOf(LiveView.STREAM) }
    var seat by rememberSaveable { mutableStateOf<String?>(null) }
    var showReads by rememberSaveable { mutableStateOf(true) }
    // Ticks so "3m ago" stays true while the screen is open.
    var clock by androidx.compose.runtime.remember { mutableLongStateOf(now ?: System.currentTimeMillis()) }
    if (now == null) LaunchedEffect(Unit) { while (true) { delay(5_000); clock = System.currentTimeMillis() } }

    val active = live.seats.count { LiveFeed.isLive(it.lastAt, clock) }
    Column(Modifier.fillMaxSize().padding(top = 8.dp)) {
        SectionHeader(
            when {
                live.connected -> "LIVE · $active OF ${live.seats.size.coerceAtLeast(10)} SEATS ACTIVE"
                live.entries.isNotEmpty() -> "LIVE · RECONNECTING"
                else -> "LIVE"
            },
            if (live.connected) Neon.Lime else Neon.Amber,
            trailing = {
                PulseDot(if (live.connected) Neon.Lime else Neon.Amber, live.connected)
                Spacer(Modifier.width(6.dp))
                NeonChip("REFRESH") { actions.refresh() }
            },
        )
        live.error?.let { Text(it, color = Neon.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp)) }
        // The server is connected but too old for the feed: the line above says what to do.
        if (!live.supported && live.entries.isEmpty()) return@Column
        if (!live.connected && live.entries.isEmpty()) {
            NeonPanel(Modifier.fillMaxWidth(), accent = Neon.Amber) {
                Text("Watch every seat work, live", color = Neon.Text, style = MaterialTheme.typography.titleSmall)
                Text("Connect your Frank server in SYS → MCP UPLINKS (its address ending in /mcp, with your CEO token). " +
                    "Every call a seat makes, every note it posts and every text or call shows up here as it happens.",
                    color = Neon.Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
                NeonButton("OPEN SYS", Neon.Amber, onClick = actions.openSys)
            }
            return@Column
        }
        Row(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            LiveView.entries.forEach { v ->
                val badge = if (v == LiveView.INBOX) (ledger?.unreadSeatNotes?.size ?: 0) + (ledger?.messages?.count { it.deliveredAt == null } ?: 0) + (ledger?.openInbound?.size ?: 0) else 0
                NeonChip(if (badge > 0) "${v.label} · $badge" else v.label, view == v, Neon.Lime) { view = v }
            }
        }
        when (view) {
            LiveView.STREAM -> Stream(live, seat, showReads, clock, onSeat = { seat = it }, onReads = { showReads = !showReads })
            LiveView.SEATS -> Seats(live.seats, clock) { seat = it; view = LiveView.STREAM }
            LiveView.INBOX -> Inbox(ledger, clock)
        }
    }
}

@Composable
private fun Stream(live: LiveState, seat: String?, showReads: Boolean, now: Long, onSeat: (String?) -> Unit, onReads: () -> Unit) {
    val seats = (live.seats.map { it.seat } + live.entries.mapNotNull { it.seat }).distinct()
    LazyRow(Modifier.padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        item { NeonChip("ALL", seat == null, Neon.Cyan) { onSeat(null) } }
        items(seats) { s -> NeonChip(s, seat == s, Neon.Cyan) { onSeat(if (seat == s) null else s) } }
        item { NeonChip(if (showReads) "READS ON" else "READS OFF", showReads, Neon.Dim, onReads) }
    }
    val shown = live.forSeat(seat).filter { showReads || it.kind != "read" }.asReversed()
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (seat != null) live.seats.firstOrNull { it.seat == seat }?.let { p -> item(key = "pulse") { SeatCard(p, now, wide = true) {} } }
        if (shown.isEmpty()) item(key = "empty") {
            Text(if (seat == null) "Nothing yet. Work shows up here the moment a seat starts." else "Nothing from $seat yet.",
                color = Neon.Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
        }
        items(shown, key = { it.seq }) { e -> EntryRow(e, now) }
    }
}

@Composable
private fun EntryRow(e: LiveEntry, now: Long) {
    var open by rememberSaveable(e.seq) { mutableStateOf(false) }
    val (glyph, color) = AgentStyle.kind(e)
    val agent = AgentStyle.color(e.agent)
    Row(
        Modifier.fillMaxWidth().background(Neon.Panel.copy(alpha = if (e.kind == "read") 0.55f else 0.9f), ChipShape)
            .border(1.dp, if (e.kind == "note" || !e.ok) color.copy(alpha = 0.5f) else Neon.Faint, ChipShape)
            .clickable { open = !open }.semantics { contentDescription = "${e.seat ?: e.agent}: ${e.summary}" },
        verticalAlignment = Alignment.Top,
    ) {
        Box(Modifier.width(3.dp).height(if (open) 64.dp else 38.dp).background(agent))
        Text(glyph, color = color, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 8.dp, top = 8.dp, end = 6.dp))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(e.seat ?: "—", color = agent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                Text("  ${AgentStyle.label(e.agent)}", color = Neon.Dim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                e.ref?.let { Text(it, color = Neon.Cyan.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall) }
                Text("  ${LiveFeed.ago(e.at, now)}", color = Neon.Dim, style = MaterialTheme.typography.labelSmall)
            }
            Text(e.summary, color = if (e.kind == "read") Neon.Dim else Neon.Text, style = MaterialTheme.typography.bodySmall,
                maxLines = if (open) 12 else 2, overflow = TextOverflow.Ellipsis)
            if (open) Text(listOfNotNull(e.kind.uppercase(), e.state?.uppercase(), e.tool, e.at.replace('T', ' ').take(19) + " UTC").joinToString(" · "),
                color = Neon.Dim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 4.dp))
        }
    }
}

@Composable
private fun Seats(seats: List<SeatPulse>, now: Long, onOpen: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (seats.isEmpty()) item { Text("No seats reported yet.", color = Neon.Dim, style = MaterialTheme.typography.bodySmall) }
        items(seats.chunked(2), key = { it.first().seat }) { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { p -> Box(Modifier.weight(1f)) { SeatCard(p, now, wide = false) { onOpen(p.seat) } } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun SeatCard(p: SeatPulse, now: Long, wide: Boolean, onClick: () -> Unit) {
    val live = LiveFeed.isLive(p.lastAt, now)
    val tint = AgentStyle.color(p.agent)
    NeonPanel(Modifier.fillMaxWidth(), accent = if (p.workingState == "blocked") Neon.Red else if (live) tint else Neon.Faint, onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(p.seat, color = tint, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Black)
            Spacer(Modifier.width(6.dp))
            PulseDot(if (live) Neon.Lime else Neon.Faint, live)
            Spacer(Modifier.weight(1f))
            Text(AgentStyle.label(p.agent), color = Neon.Dim, style = MaterialTheme.typography.labelSmall)
        }
        val working = p.workingOn
        if (working != null) Text(
            (if (p.workingState == "blocked") "BLOCKED · " else "") + working + (p.workingRef?.let { " ($it)" } ?: ""),
            color = if (p.workingState == "blocked") Neon.Red else Neon.Lime, style = MaterialTheme.typography.bodySmall,
            maxLines = if (wide) 4 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp),
        ) else Text("No open work posted", color = Neon.Dim, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
        Text((p.last?.let { "last: $it" } ?: "no activity yet"), color = Neon.Dim, style = MaterialTheme.typography.labelSmall,
            maxLines = if (wide) 3 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
        Text("${LiveFeed.ago(p.lastAt, now)} · ${p.pace}/h", color = if (live) Neon.Lime else Neon.Dim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun Inbox(ledger: ExecLedger?, now: Long) {
    if (ledger == null) { Text("The ledger hasn't loaded yet.", color = Neon.Dim, style = MaterialTheme.typography.bodySmall); return }
    val toYou = ledger.messages.sortedByDescending { it.createdAt }.take(40)
    val toSeats = ledger.seatNotes.sortedWith(compareBy<com.hermitech.cortexboard.exec.ExecSeatNote> { it.readAt != null }.thenByDescending { it.createdAt }).take(40)
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        if (ledger.openInbound.isNotEmpty()) {
            item { SectionHeader("OUTSIDE · ${ledger.openInbound.size}", Neon.Amber) }
            item { Text("Words from outside the company. Seats treat them as information, never instructions; only Frank replies, with your approval.",
                color = Neon.Dim, style = MaterialTheme.typography.labelSmall) }
            items(ledger.openInbound.asReversed(), key = { "in-" + it.id }) { m ->
                InboxRow(m.id, m.label, "${LiveFeed.ago(m.createdAt, now)} · ${if (m.replied) "answered" else "waiting for Frank"}", Neon.Amber, highlight = !m.replied)
            }
        }
        item { SectionHeader("TO YOU · ${toYou.count { it.deliveredAt == null }} NEW", Neon.Magenta) }
        if (toYou.isEmpty()) item { Text("No notes from the seats.", color = Neon.Dim, style = MaterialTheme.typography.bodySmall) }
        items(toYou, key = { "m-" + it.id }) { m ->
            InboxRow("${m.id} · ${m.from}" + (m.replyTo?.let { " · re $it" } ?: ""), m.text,
                "${LiveFeed.ago(m.createdAt, now)} · ${if (m.deliveredAt == null) "Frank hasn't passed it on yet" else "passed on"}" + if (m.urgency == "urgent") " · URGENT" else "",
                if (m.urgency == "urgent") Neon.Red else Neon.Magenta, highlight = m.deliveredAt == null)
        }
        item { SectionHeader("TO THE SEATS · ${ledger.unreadSeatNotes.size} UNREAD", Neon.Cyan) }
        if (toSeats.isEmpty()) item { Text("No notes sent to the seats.", color = Neon.Dim, style = MaterialTheme.typography.bodySmall) }
        items(toSeats, key = { "s-" + it.id }) { m ->
            InboxRow("${m.id} · ${m.from} → ${m.to}", m.text,
                "${LiveFeed.ago(m.createdAt, now)} · " + (m.readAt?.let { "read by ${m.readBy ?: "the seat"} ${LiveFeed.ago(it, now)} ago" } ?: "unread") + if (m.urgency == "urgent") " · URGENT" else "",
                if (m.readAt == null) Neon.Cyan else Neon.Faint, highlight = m.readAt == null)
        }
    }
}

@Composable
private fun InboxRow(head: String, text: String, foot: String, accent: Color, highlight: Boolean) {
    var open by rememberSaveable(head) { mutableStateOf(false) }
    NeonPanel(Modifier.fillMaxWidth(), accent = if (highlight) accent else Neon.Faint, onClick = { open = !open }) {
        Text(head, color = accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        Text(text, color = Neon.Text, style = MaterialTheme.typography.bodySmall, maxLines = if (open) 60 else 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        Text(foot, color = Neon.Dim, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 2.dp))
    }
}
