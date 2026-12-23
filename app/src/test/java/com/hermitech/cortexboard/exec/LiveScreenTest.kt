package com.hermitech.cortexboard.exec

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.hermitech.cortexboard.ui.CyberBackground
import com.hermitech.cortexboard.ui.screens.AgentBoard
import com.hermitech.cortexboard.ui.screens.AgentTaskList
import com.hermitech.cortexboard.ui.screens.LiveActions
import com.hermitech.cortexboard.ui.screens.LiveContent
import com.hermitech.cortexboard.ui.theme.CortexTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class LiveScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val now = Instant.parse("2026-12-21T03:39:00Z").toEpochMilli()
    private val page = LiveFeed.parse(liveJson())
    private val ledger = ExecLedger.parse(liveLedgerJson())
    private val live = LiveState(page.entries, page.seats, connected = true, cursor = page.next)

    private fun shot(name: String) {
        val dir = System.getenv("EXEC_SHOTS") ?: return
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun show(state: LiveState = live) = rule.setContent {
        CortexTheme { CyberBackground { LiveContent(state, ledger, LiveActions({}, {}), now = now) } }
    }

    @Test fun theStreamShowsEverySeatsWorkNewestFirst() {
        show()
        rule.onNodeWithText("LIVE · 4 OF 10 SEATS ACTIVE").assertIsDisplayed()
        rule.onNodeWithText("Waiting on the Railway deploy").assertIsDisplayed()
        rule.onNodeWithText("list_actions owner CMO → 1 item").assertIsDisplayed()
        shot("live-stream")
        rule.onNodeWithText("READS ON").performClick()
        rule.onAllNodesWithText("list_actions owner CMO → 1 item").assertCountEquals(0)
    }

    @Test fun seatsShowWhoIsWorkingOnWhat() {
        show()
        rule.onNodeWithText("SEATS").performClick()
        rule.onNodeWithText("Drafting the LIVE tab launch post (A-30)").assertIsDisplayed()
        rule.onNodeWithText("BLOCKED · Waiting on the Railway deploy (A-22)").assertIsDisplayed()
        shot("live-seats")
        rule.onNodeWithText("CFO").performClick()
        rule.onNodeWithText("update_action A-16 · status in_progress → A-16 in_progress").assertIsDisplayed()
    }

    @Test fun theInboxHoldsNotesBothWaysAndOutsideTexts() {
        show()
        rule.onNodeWithText("INBOX · 3").performClick()
        rule.onNodeWithText("QUO INBOUND from +15555550123: Hi, is the IDE out?").assertIsDisplayed()
        rule.onNodeWithText("TO YOU · 1 NEW").assertIsDisplayed()
        rule.onAllNodesWithText("SM-17 · EA → CTO").onFirst().assertIsDisplayed()
        shot("live-inbox")
    }

    @Test fun withNoServerItSaysHowToConnect() {
        show(LiveState())
        rule.onNodeWithText("Watch every seat work, live").assertIsDisplayed()
    }

    @Test fun anOlderServerSaysToUpdateNotToConnect() {
        show(LiveState(supported = false, error = "This Frank server doesn't have the live feed yet."))
        rule.onNodeWithText("This Frank server doesn't have the live feed yet.").assertIsDisplayed()
        rule.onAllNodesWithText("Watch every seat work, live").assertCountEquals(0)
    }

    @Test fun agentTasksAreGroupedBySeatAndMarked() {
        rule.setContent { CortexTheme { CyberBackground { AgentTaskList(ledger, page.seats.associate { it.seat to it.agent }, true) } } }
        rule.onNodeWithText("◆ CTO").assertIsDisplayed()
        rule.onNodeWithText("Seat-per-agent lineup + soul.md registry").assertIsDisplayed()
        shot("tasks-agents")
    }

    @Test fun theCsuiteBoardPutsWorkInColumns() {
        rule.setContent { CortexTheme { CyberBackground { AgentBoard(ledger, page.seats.associate { it.seat to it.agent }) } } }
        rule.onNodeWithText("QUEUED · 2").assertIsDisplayed()
        rule.onNodeWithText("◆ CTO · code-reviewer").assertIsDisplayed()
        shot("board-csuite")
    }
}

private fun androidx.compose.ui.test.SemanticsNodeInteractionCollection.assertCountEquals(n: Int) {
    val size = fetchSemanticsNodes().size
    if (size != n) throw AssertionError("expected $n nodes, found $size")
}
