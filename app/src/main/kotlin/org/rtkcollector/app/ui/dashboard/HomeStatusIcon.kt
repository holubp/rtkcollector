package org.rtkcollector.app.ui.dashboard

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.rtkcollector.app.ui.usb.HomeStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomeStatusIcon(status: HomeStatus) {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val (foreground, background) = when (status) {
        HomeStatus.DISCONNECTED -> if (dark) Color(0xFFFFC474) to Color(0xFF49331A)
            else Color(0xFF934805) to Color(0xFFFFEDCF)
        HomeStatus.READY -> if (dark) Color(0xFF83DA9D) to Color(0xFF153B2A)
            else Color(0xFF14672E) to Color(0xFFE1F4E7)
        HomeStatus.STARTING -> if (dark) Color(0xFF9BCFFF) to Color(0xFF1F3B5B)
            else Color(0xFF195FA9) to Color(0xFFDEEEFF)
        HomeStatus.RECORDING -> if (dark) Color(0xFFFF93A1) to Color(0xFF51222F)
            else Color(0xFFC01D32) to Color(0xFFFFE4E7)
    }
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(status.accessibleName) } },
        state = rememberTooltipState(),
    ) {
        Surface(
            color = background,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.size(32.dp).semantics {
                role = Role.Image
                contentDescription = status.accessibleName
            },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(22.dp)) {
                    val stroke = Stroke(width = 2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    scale(size.width / 24f, size.height / 24f, pivot = Offset.Zero) {
                        val center = Offset(12f, 12f)
                        when (status) {
                            HomeStatus.DISCONNECTED -> drawPath(unplugPath, foreground, style = stroke)
                            HomeStatus.READY -> {
                                drawCircle(foreground, radius = 10f, center = center, style = stroke)
                                drawPath(checkPath, foreground, style = stroke)
                            }
                            HomeStatus.STARTING -> drawPath(startPath, foreground, style = stroke)
                            HomeStatus.RECORDING -> {
                                drawCircle(foreground, radius = 10f, center = center, style = stroke)
                                drawCircle(foreground, radius = 5.6f, center = center)
                            }
                        }
                    }
                }
            }
        }
    }
}

// Paths correspond to the Lucide glyphs used in the approved Home reference.
private val unplugPath = PathParser().parsePathString(
    "M19 5L22 2 M2 22L5 19 M6.3 20.3C7.2 21.2 8.8 21.2 9.7 20.3L12 18L6 12L3.7 14.3" +
        "C2.8 15.2 2.8 16.8 3.7 17.7Z M7.5 13.5L10 11 M10.5 16.5L13 14 " +
        "M12 6L18 12L20.3 9.7C21.2 8.8 21.2 7.2 20.3 6.3L17.7 3.7C16.8 2.8 15.2 2.8 14.3 3.7Z",
).toPath()
private val checkPath = PathParser().parsePathString("M9 12L11 14L15 10").toPath()
private val startPath = PathParser().parsePathString(
    "M21 12C21 15.9 18.5 19.36 14.78 20.56C11.07 21.77 7.01 20.45 4.72 17.29" +
        "C2.43 14.14 2.43 9.86 4.72 6.71C7.01 3.55 11.07 2.23 14.78 3.44",
).toPath()
