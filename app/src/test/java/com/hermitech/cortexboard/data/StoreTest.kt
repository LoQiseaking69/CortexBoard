package com.hermitech.cortexboard.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.hermitech.cortexboard.mcp.McpTool
import com.hermitech.cortexboard.mcp.VaultMcpServer
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Runs against real SQLite. */
@RunWith(RobolectricTestRunner::class)
class StoreTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store by lazy { Store(ctx) }
    private val vault by lazy { VaultMcpServer(store) }
    private fun call(tool: String, vararg args: Pair<String, Any>) = runBlocking { vault.callTool(tool, JSONObject(args.toMap())) }

    @Test fun cardsKeepTheOrderTheyWereAddedAndMovedIn() {
        val b = store.boardByNameSync(null)
        val ids = (1..3).map { store.addCardSync(Card(boardId = b.id, title = "c$it")) }
        assertEquals(listOf("c1", "c2", "c3"), store.cardsSync(b.id).map { it.title })
        store.moveCardSync(ids[2], "DOING"); store.moveCardSync(ids[0], "DOING")
        assertEquals(listOf("c3", "c1"), store.cardsSync(b.id).filter { it.column == "DOING" }.map { it.title })
        assertFalse(store.moveCardSync(999, "DONE"))
    }

    @Test fun upgradingRepairsScrambledBoards() {
        store.boardsSync()
        val path = ctx.getDatabasePath("cortex.db").path
        SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("INSERT INTO cards(board_id,col,title,position) VALUES(1,'TODO','older',2147480000),(1,'TODO','newer',5)")
            db.version = 2
        }
        assertEquals(listOf("older", "newer"), Store(ctx).cardsSync(1).map { it.title })
    }

    @Test fun renamingANoteMovesItsLinks() {
        store.upsertNoteSync(Note(title = "Plan"))
        val other = store.upsertNoteSync(Note(title = "Log", body = "see [[Plan]], [[plan#Goals]] and [[Plan|the plan]] not [[Planet]]"))
        assertFalse(call("update_note", "title" to "Plan", "new_title" to "Roadmap").isError)
        assertEquals("see [[Roadmap]], [[Roadmap#Goals]] and [[Roadmap|the plan]] not [[Planet]]", store.noteSync(other)!!.body)
    }

    @Test fun exportKeepsEveryNoteAndUsesSafePaths() = runBlocking {
        store.upsertNoteSync(Note(title = "a/b", folder = "X")); store.upsertNoteSync(Note(title = "a:b", folder = "X"))
        store.upsertNoteSync(Note(title = "climb", folder = "../../etc"))
        val paths = store.exportMarkdown().keys
        assertEquals(store.notesSync().size, paths.size)
        assertTrue(paths.containsAll(listOf("X/a_b.md", "X/a_b (2).md")))
        assertTrue(paths.none { ".." in it })
    }

    @Test fun aCallIsRecordedOnce() {
        val args = arrayOf("call_id" to "c1", "summary" to "Agreed", "cortexboard_task_id" to "7", "decisions" to JSONArray(listOf("Yes")))
        assertFalse(call("record_call_outcome", *args).isError)
        assertTrue(call("record_call_outcome", *args).text.contains("already recorded"))
        assertEquals(1, store.notesSync(folder = "Executive/Calls").size)
        assertNotNull(store.noteByTitleSync("Frank Call · c1"))
    }

    @Test fun briefsAcceptEverySeatAndNothingElse() {
        fun save(role: String) = call("save_executive_brief", "brief_id" to "B-1", "subject" to "S", "objective" to "O", "role" to role, "status" to "NEW")
        assertFalse(save("CISO").isError); assertFalse(save("ciso").isError)
        assertTrue(save("JANITOR").text.contains("role must be one of"))
        assertEquals(1, store.notesSync(folder = "Executive/Briefs").size)
    }

    @Test fun listLimitsAreBounded() {
        repeat(5) { store.upsertNoteSync(Note(title = "n$it")) }
        assertEquals(1, call("list_notes", "limit" to -1).text.lines().size)
    }

    @Test fun everyToolDescribesItself() = runBlocking {
        val tools: List<McpTool> = vault.listTools()
        assertTrue(tools.all { it.description.isNotBlank() && it.inputSchema.getString("type") == "object" })
    }
}
