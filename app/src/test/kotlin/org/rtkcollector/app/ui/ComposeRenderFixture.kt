package org.rtkcollector.app.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal class ComposeRenderFixture(private val rule: ComposeContentTestRule, private val hostView: () -> View) {
    fun capture(
        name: String,
        widthDp: Int,
        heightDp: Int,
        dark: Boolean,
        fontScale: Float,
        content: @Composable () -> Unit,
    ): Bitmap {
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = fontScale)) {
                MaterialTheme(colorScheme = if (dark) darkColorScheme() else lightColorScheme()) {
                    Surface(Modifier.requiredSize(widthDp.dp, heightDp.dp).testTag(name)) {
                        Box { content() }
                    }
                }
            }
        }
        return draw(name)
    }

    fun draw(name: String, windowView: () -> View = hostView): Bitmap {
        val bounds = rule.onNodeWithTag(name).fetchSemanticsNode().boundsInWindow
        return rule.runOnIdle {
            val bitmap = Bitmap.createBitmap(bounds.width.roundToInt(), bounds.height.roundToInt(), Bitmap.Config.ARGB_8888)
            val view = windowView()
            val origin = IntArray(2)
            view.getLocationInWindow(origin)
            // Draw the same Android view and crop to the tagged layout without a window redraw callback.
            val canvas = Canvas(bitmap)
            canvas.translate(origin[0] - bounds.left, origin[1] - bounds.top)
            view.draw(canvas)
            bitmap
        }
    }
}
