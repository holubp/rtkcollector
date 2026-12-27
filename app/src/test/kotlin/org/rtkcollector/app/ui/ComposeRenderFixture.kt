package org.rtkcollector.app.ui

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

internal class ComposeRenderFixture(private val rule: ComposeContentTestRule) {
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
        return rule.onNodeWithTag(name).captureToImage().asAndroidBitmap()
    }
}
