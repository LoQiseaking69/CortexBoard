package com.hermitech.cortexboard.exec

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.hermitech.cortexboard.ui.CyberBackground
import com.hermitech.cortexboard.ui.screens.ExecActions
import com.hermitech.cortexboard.ui.screens.ExecContent
import com.hermitech.cortexboard.ui.theme.CortexTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xhdpi")
class ExecScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val answers = mutableListOf<Triple<String, String, String>>()

    private fun show(state: ExecState) = rule.setContent {
        CortexTheme { CyberBackground { ExecContent(state, ExecActions({}, { a, b, c -> answers += Triple(a, b, c) }, {}, {}, {})) } }
    }

    /** Set EXEC_SHOTS to a folder to keep pictures of the screen. */
    private fun shot(name: String) {
        val dir = System.getenv("EXEC_SHOTS") ?: return
        rule.waitForIdle()
        val view = rule.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        rule.runOnUiThread { view.draw(Canvas(bitmap)) }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun approvingTakesASecondTap() {
        show(ExecState(ExecLedger.parse(ledgerJson()), connected = true, canDecide = true))
        rule.onNodeWithText("Against: COO").assertIsDisplayed()
        shot("exec")
        rule.onAllNodesWithText("APPROVE").onFirst().performClick()
        assertTrue(answers.isEmpty())
        shot("exec_confirm")
        rule.onNodeWithText("CONFIRM APPROVE").performClick()
        assertEquals(Triple("D-1", "approved", "Approve (tapped in CortexBoard)"), answers.single())
    }

    @Test fun opensTheFullCase() {
        show(ExecState(ExecLedger.parse(ledgerJson()), connected = true, canDecide = true))
        rule.onNodeWithText("Price the pilot").performClick()
        rule.onNodeWithText("The team is full until January.").assertExists()
        shot("exec_open")
    }

    @Test fun withoutTheCeoTokenThereIsNothingToApprove() {
        show(ExecState(ExecLedger.parse(ledgerJson()), connected = true, canDecide = false))
        rule.onAllNodesWithText("APPROVE").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun explainsHowToConnect() {
        show(ExecState())
        rule.onNode(hasText("CEO token", substring = true)).assertIsDisplayed()
        shot("exec_empty")
    }
}
