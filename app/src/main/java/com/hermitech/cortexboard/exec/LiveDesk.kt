package com.hermitech.cortexboard.exec

import com.hermitech.cortexboard.mcp.McpHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** One thing a seat did, as Frank's server logged it. */
data class LiveEntry(
    val seq: Long, val at: String, val agent: String, val seat: String?, val kind: String, val tool: String?,
    val summary: String, val ref: String?, val ok: Boolean, val state: String?,
) {
    /** Changes the record, so the ledger copy behind TASKS, BOARD and EXEC should be re-read. */
    val changesLedger: Boolean get() = ok && (kind == "write" || kind == "inbound")
}

/** A seat's last move and what it says it is working on. */
data class SeatPulse(
    val seat: String, val agent: String, val lastAt: String?, val last: String?,
    val workingOn: String?, val workingState: String?, val workingRef: String?, val pace: Int,
)

data class LiveState(
    val entries: List<LiveEntry> = emptyList(), val seats: List<SeatPulse> = emptyList(),
    val connected: Boolean = false, val supported: Boolean = true, val error: String? = null,
    val syncedAt: Long = 0, val cursor: Long? = null,
) {
    fun forSeat(seat: String?) = if (seat == null) entries else entries.filter { it.seat == seat }
}

/** Pure parsing of activity_feed, so it is unit tested. */
object LiveFeed {
    data class Page(val entries: List<LiveEntry>, val seats: List<SeatPulse>, val next: Long, val more: Boolean)

    fun parse(text: String): Page = JSONObject(text).let { o ->
        Page(
            entries = o.optJSONArray("entries").objects().map { e ->
                LiveEntry(
                    e.getLong("seq"), e.optString("at"), e.optString("agent"), e.str("seat"), e.optString("kind"), e.str("tool"),
                    e.optString("summary"), e.str("ref"), e.optBoolean("ok", true), e.str("state"),
                )
            },
            seats = o.optJSONArray("seats").objects().map { s ->
                val w = s.optJSONObject("working_on")
                SeatPulse(s.getString("seat"), s.optString("agent"), s.str("last_at"), s.str("last"), w?.str("text"), w?.str("state"), w?.str("ref"), s.optInt("pace"))
            },
            next = o.optLong("next"), more = o.optBoolean("more"),
        )
    }

    /** Joins a new page onto what is held, without duplicates, keeping the newest [cap]. */
    fun merge(held: List<LiveEntry>, page: List<LiveEntry>, cap: Int = MAX_HELD): List<LiveEntry> {
        if (page.isEmpty()) return held
        val seen = held.mapTo(HashSet()) { it.seq }
        return (held + page.filter { it.seq !in seen }).sortedBy { it.seq }.takeLast(cap)
    }

    /** "now", "42s", "5m", "3h", "2d": how long ago an ISO time was. */
    fun ago(iso: String?, now: Long = System.currentTimeMillis()): String {
        val at = iso?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: return "—"
        val s = ((now - at) / 1000).coerceAtLeast(0)
        return when {
            s < 10 -> "now"; s < 60 -> "${s}s"; s < 3600 -> "${s / 60}m"; s < 86_400 -> "${s / 3600}h"; else -> "${s / 86_400}d"
        }
    }

    /** Active in the last two minutes. */
    fun isLive(iso: String?, now: Long = System.currentTimeMillis()): Boolean =
        iso?.let { runCatching { now - Instant.parse(it).toEpochMilli() < 120_000 }.getOrNull() } == true

    const val MAX_HELD = 600

    private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key).ifBlank { null }
    private fun JSONArray?.objects(): List<JSONObject> = this?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } } ?: emptyList()
}

/**
 * Keeps the LIVE view current: polls Frank's activity feed every few seconds while the app is in
 * front (faster on the LIVE tab), backs off when the server is unreachable, and re-reads the ledger
 * whenever a seat changes the record, so TASKS, BOARD and EXEC move as the work happens.
 */
class LiveDesk(private val hub: McpHub, private val desk: ExecDesk, private val scope: CoroutineScope) {
    private val _state = MutableStateFlow(LiveState())
    val state: StateFlow<LiveState> = _state
    private val lock = Mutex()
    private var loop: Job? = null
    @Volatile var watching: Boolean = false
    @Volatile private var lastLedgerRead = 0L

    /** Starts polling; call when the app comes to the front. */
    @Synchronized fun resume() {
        if (loop?.isActive == true) return
        loop = scope.launch {
            var failures = 0
            while (isActive) {
                val ok = runCatching { poll() }.getOrDefault(false)
                failures = if (ok) 0 else (failures + 1).coerceAtMost(6)
                val base = if (watching) FAST_MS else SLOW_MS
                delay(if (failures == 0) base else (base shl failures).coerceAtMost(MAX_BACKOFF_MS))
            }
        }
    }

    /** Stops polling; call when the app goes to the background. */
    @Synchronized fun pause() { loop?.cancel(); loop = null }

    suspend fun refresh() { poll() }

    /** One read of the feed. Returns false when the server couldn't be read. */
    private suspend fun poll(): Boolean = lock.withLock {
        hub.tools()
        val before = _state.value
        val args = JSONObject().put("limit", 200).also { a -> before.cursor?.let { a.put("since", it) } }
        // The tool list is cached. When the feed isn't in it, read the list again, so a Frank server that
        // was updated or came back while the app was open is picked up without a restart.
        val result = hub.callLedger("activity_feed", args) ?: run { hub.refresh(); hub.callLedger("activity_feed", args) }
        if (result == null) {
            // No uplink, or one whose server predates the live feed.
            val olderServer = hub.ledgerOffers("export_ledger")
            _state.value = before.copy(connected = false, supported = !olderServer,
                error = if (olderServer) "This Frank server doesn't have the live feed yet. Update it to see seats working live." else null)
            return false
        }
        if (result.isError) {
            _state.value = before.copy(connected = false, error = result.text.removePrefix("ERROR: "))
            return false
        }
        val page = runCatching { LiveFeed.parse(result.text) }.getOrElse {
            _state.value = before.copy(error = "The live feed couldn't be read: ${it.message}")
            return false
        }
        _state.value = before.copy(
            entries = LiveFeed.merge(before.entries, page.entries), seats = page.seats.ifEmpty { before.seats },
            connected = true, supported = true, error = null, syncedAt = System.currentTimeMillis(), cursor = page.next,
        )
        // A seat changed the record: re-read it, at most every few seconds.
        val now = System.currentTimeMillis()
        if (page.entries.any { it.changesLedger } && now - lastLedgerRead > LEDGER_MIN_GAP_MS) {
            lastLedgerRead = now
            scope.launch { runCatching { desk.refresh() } }
        }
        if (page.more) scope.launch { runCatching { poll() } }
        true
    }

    companion object {
        const val FAST_MS = 3_000L
        const val SLOW_MS = 15_000L
        const val MAX_BACKOFF_MS = 120_000L
        const val LEDGER_MIN_GAP_MS = 4_000L
    }
}
