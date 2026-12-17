package com.hermitech.cortexboard.exec

import android.content.Context
import com.hermitech.cortexboard.data.Note
import com.hermitech.cortexboard.data.Store
import com.hermitech.cortexboard.mcp.McpHub
import com.hermitech.cortexboard.mcp.McpResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class ExecState(
    val ledger: ExecLedger? = null, val connected: Boolean = false, val canDecide: Boolean = false,
    val busy: Boolean = false, val error: String? = null, val syncedAt: Long = 0,
)

/**
 * The CEO's desk: reads the C-suite ledger from whichever uplink serves it, keeps the last copy for
 * offline reading, and sends the CEO's own answers. The on-device brain has no path to [decide].
 */
class ExecDesk(context: Context, private val store: Store, private val hub: McpHub) {
    private val cache = File(context.filesDir, "exec_ledger.json")
    private val lock = Mutex()
    private val _state = MutableStateFlow(ExecState())
    val state: StateFlow<ExecState> = _state

    suspend fun refresh() = lock.withLock { sync() }

    suspend fun decide(id: String, outcome: String, words: String) = act("record_ceo_decision", JSONObject().put("id", id).put("outcome", outcome).put("ceo_words", words))
    suspend fun ask(request: String) = act("capture_request", JSONObject().put("request", request))
    suspend fun finish(actionId: String) = act("update_action", JSONObject().put("id", actionId).put("status", "done"))

    /** Runs one ledger tool and re-reads the ledger. Returns an error message, or null when it worked. */
    private suspend fun act(tool: String, args: JSONObject): String? = lock.withLock {
        _state.value = _state.value.copy(busy = true, error = null)
        val result = hub.callLedger(tool, args)
        val problem = when {
            result == null -> "This uplink can't do that. Check that it uses your CEO token."
            result.isError -> result.text.removePrefix("ERROR: ")
            else -> null
        }
        sync()
        if (problem != null) _state.value = _state.value.copy(error = problem)
        problem
    }

    private suspend fun sync() {
        val before = _state.value
        val known = before.ledger ?: withContext(Dispatchers.IO) { runCatching { ExecLedger.parse(cache.readText()) }.getOrNull() }
        _state.value = before.copy(ledger = known, busy = true, error = null)
        hub.tools() // connects uplinks on first use
        val result: McpResult? = hub.callLedger("export_ledger", JSONObject().also { a -> known?.let { a.put("since_revision", it.revision) } })
        if (result == null) {
            _state.value = ExecState(ledger = known)
            return
        }
        val canDecide = hub.ledgerOffers("record_ceo_decision")
        val fresh = runCatching {
            if (result.isError) error(result.text.removePrefix("ERROR: "))
            if (JSONObject(result.text).optBoolean("unchanged")) known else ExecLedger.parse(result.text)
        }
        _state.value = fresh.fold(
            onSuccess = { ledger ->
                if (ledger != null && ledger !== known) withContext(Dispatchers.IO) {
                    mirror(ledger)
                    val part = File(cache.path + ".part")
                    part.writeText(result.text)
                    part.renameTo(cache)
                }
                ExecState(ledger, connected = true, canDecide = canDecide, syncedAt = System.currentTimeMillis())
            },
            onFailure = { ExecState(known, connected = true, canDecide = canDecide, error = it.message ?: "The ledger could not be read") },
        )
    }

    private fun mirror(ledger: ExecLedger) {
        (ledger.decisions.map(ExecNotes::decision) + ledger.briefs.map(ExecNotes::brief)).forEach { p ->
            val old = store.noteByTitleSync(p.title)
            if (old != null && old.body == p.body && old.summary == p.summary) return@forEach
            store.upsertNoteSync(
                (old ?: Note(title = p.title, organized = true)).copy(body = p.body, folder = p.folder, tags = p.tags, summary = p.summary),
                markUnorganized = false,
            )
        }
    }
}
