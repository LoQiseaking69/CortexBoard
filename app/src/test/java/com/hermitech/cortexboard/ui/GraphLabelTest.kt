package com.hermitech.cortexboard.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** 0.3.0 crashed with "maxWidth(-2771) must be >= than minWidth(0)" when a node was panned off the graph. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GraphLabelTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test fun labelsFarOffEveryEdgeDontCrash() {
        rule.setContent {
            val measurer = rememberTextMeasurer()
            Canvas(Modifier.size(200.dp).testTag("graph")) {
                for (at in listOf(Offset(size.width + 2771f, 50f), Offset(50f, size.height + 2771f), Offset(-5000f, -5000f), Offset(size.width - 1f, 10f), Offset(10f, 10f)))
                    drawNodeLabel(measurer, "Roadmap", at, TextStyle(fontSize = 10.sp))
            }
        }
        rule.onNodeWithTag("graph").captureToImage().asAndroidBitmap()
    }
}
