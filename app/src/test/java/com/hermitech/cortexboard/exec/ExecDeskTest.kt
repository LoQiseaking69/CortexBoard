package com.hermitech.cortexboard.exec

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.hermitech.cortexboard.data.McpServerConfig
import com.hermitech.cortexboard.data.Store
import com.hermitech.cortexboard.mcp.BridgeHttp
import com.hermitech.cortexboard.mcp.JsonRpc
import com.hermitech.cortexboard.mcp.McpHub
import com.hermitech.cortexboard.mcp.McpResult
import com.hermitech.cortexboard.mcp.VaultMcpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Collections
import kotlin.concurrent.thread

/** The desk against a small real HTTP server that answers like Frank's gateway. */
@RunWith(RobolectricTestRunner::class)
class ExecDeskTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store = Store(ctx)
    private val hub = McpHub(store, VaultMcpServer(store))
    private val calls = Collections.synchronizedList(mutableListOf<JSONObject>())
    private var toolNames = listOf("export_ledger", "record_ceo_decision", "daily_brief", "assign_action")
    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))

    init {
        thread(isDaemon = true) {
            while (!server.isClosed) runCatching {
                server.accept().use { s ->
                    val input = s.getInputStream().buffered()
                    val head = BridgeHttp.readHead(input)!!
                    val rpc = JSONObject(String((BridgeHttp.readBody(head, input) as BridgeHttp.Body.Ok).bytes))
                    val body = if (rpc.has("id")) JsonRpc.result(rpc.get("id"), answer(rpc)).toString() else ""
                    s.getOutputStream().write("HTTP/1.1 ${if (body.isEmpty()) "202 Accepted" else "200 OK"}\r\nContent-Type: application/json\r\nContent-Length: ${body.toByteArray().size}\r\nConnection: close\r\n\r\n$body".toByteArray())
                }
            }
        }
    }

    private fun answer(rpc: JSONObject): JSONObject = when (rpc.getString("method")) {
        "tools/list" -> JSONObject().put("tools", JSONArray(toolNames.map { JSONObject().put("name", it).put("description", it) }))
        "tools/call" -> {
            val p = rpc.getJSONObject("params"); calls += p
            when (p.getString("name")) {
                "export_ledger" -> McpResult(if (p.getJSONObject("arguments").has("since_revision")) """{"revision":1,"unchanged":true}""" else ledgerJson())
                "record_ceo_decision" -> if (p.getJSONObject("arguments").getString("id") == "D-1") McpResult("{}") else McpResult("ERROR: D-9 doesn't exist", true)
                else -> McpResult("{}")
            }.toJson()
        }
        else -> JSONObject().put("protocolVersion", "2025-06-18")
    }

    private fun connect() = runBlocking { store.saveMcpServer(McpServerConfig(name = "Frank", url = "http://127.0.0.1:${server.localPort}/mcp", token = "t")); hub.refresh(); Unit }
    @After fun stop() = server.close()

    @Test fun syncsMirrorsAndSkipsUnchangedData() = runBlocking {
        connect()
        val desk = ExecDesk(ctx, store, hub)
        desk.refresh()
        val state = desk.state.value
        assertTrue(state.connected); assertTrue(state.canDecide); assertNull(state.error)
        val note = store.noteByTitleSync("Decision D-1")!!
        assertEquals("Executive/Decisions", note.folder); assertTrue(note.organized)
        desk.refresh()
        assertTrue(calls.last().getJSONObject("arguments").has("since_revision"))
        assertEquals(note.updated, store.noteByTitleSync("Decision D-1")!!.updated)
        // A fresh start with no connection still shows the last copy.
        val offline = ExecDesk(ctx, store, McpHub(store, VaultMcpServer(store)).also { store.deleteMcpServer(store.mcpServersSync().single().id) })
        offline.refresh()
        assertFalse(offline.state.value.connected)
        assertEquals(1, offline.state.value.ledger!!.ready.size)
    }

    @Test fun theCeoCanDecideAndSeesRefusals() = runBlocking {
        connect()
        val desk = ExecDesk(ctx, store, hub)
        assertNull(desk.decide("D-1", "approved", "Go"))
        val sent = calls.first { it.getString("name") == "record_ceo_decision" }.getJSONObject("arguments")
        assertEquals("Go", sent.getString("ceo_words"))
        assertEquals("D-9 doesn't exist", desk.decide("D-9", "approved", "Go"))
        assertEquals("D-9 doesn't exist", desk.state.value.error)
    }

    @Test fun theBrainCannotReachTheApprovalTool() = runBlocking {
        connect()
        assertEquals(listOf("frank__daily_brief"), hub.tools().filter { it.source != "local" }.map { it.name })
        assertTrue(hub.call("frank__record_ceo_decision", JSONObject().put("id", "D-1")).isError)
        assertTrue(calls.none { it.getString("name") == "record_ceo_decision" })
    }

    @Test fun aReadOnlyTokenCannotDecide() = runBlocking {
        toolNames = listOf("export_ledger", "daily_brief"); connect()
        val desk = ExecDesk(ctx, store, hub)
        desk.refresh()
        assertFalse(desk.state.value.canDecide)
        assertTrue(desk.decide("D-1", "approved", "Go")!!.contains("CEO token"))
    }
}
