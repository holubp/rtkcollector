package org.rtkcollector.app.ui.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

data class DashboardWarningViewportMetrics(
    val firstVisibleKey: WarningKey?,
    val firstVisibleOffsetPx: Int,
    val viewportStartPx: Int,
    val viewportEndPx: Int,
    val lastVisibleIndex: Int,
)

/** Independently scrolling warning surface; row keys remain stable across updates. */
@Composable
fun DashboardWarningOverlay(
    rows: List<DashboardWarning>,
    activeCount: Int,
    hiddenCount: Int,
    onRecall: () -> Unit,
    capPx: Int,
    onAction: (WarningKey, WarningAction) -> Unit,
    modifier: Modifier = Modifier,
    extraContent: (@Composable () -> Unit)? = null,
    onExpand: (WarningKey) -> Unit = {},
    onMetrics: (DashboardWarningViewportMetrics) -> Unit = {},
    backdropLayer: GraphicsLayer? = null,
    backdropOrigin: Offset = Offset.Zero,
) {
    if (capPx <= 0) return
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val currentOnMetrics by rememberUpdatedState(onMetrics)
    var previousKeys by remember { mutableStateOf(emptySet<WarningKey>()) }
    var beforeRecall by remember { mutableStateOf<Set<WarningKey>?>(null) }
    var unread by remember { mutableIntStateOf(0) }
    val keys = rows.map { it.key }
    val headerCount = if (extraContent != null) 1 else 0
    LaunchedEffect(keys, hiddenCount, headerCount) {
        val recalledIndex = beforeRecall?.takeIf { hiddenCount == 0 }?.let { visibleBefore ->
            beforeRecall = null
            keys.indexOfLast { it !in visibleBefore }.takeIf { it >= 0 }
        }
        val layout = listState.layoutInfo
        val lastVisible = layout.visibleItemsInfo.lastOrNull()
        val following = previousKeys.isEmpty() || lastVisible != null &&
            lastVisible.index == layout.totalItemsCount - 1 &&
            lastVisible.offset + lastVisible.size <= layout.viewportEndOffset
        val added = keys.count { it !in previousKeys }
        if (recalledIndex != null) {
            // An explicit bell press may move the viewport; background arrivals still preserve it.
            listState.scrollToItem(recalledIndex + headerCount)
            unread = 0
        } else if (following && rows.isNotEmpty()) {
            listState.scrollToItem(rows.lastIndex + headerCount)
            unread = 0
        } else unread += added
        previousKeys = keys.toSet()
    }
    LaunchedEffect(keys, headerCount) {
        snapshotFlow {
            val info = listState.layoutInfo
            val first = info.visibleItemsInfo.firstOrNull()
            DashboardWarningViewportMetrics(
                rows.getOrNull((first?.index ?: -1) - headerCount)?.key,
                first?.offset ?: 0, info.viewportStartOffset, info.viewportEndOffset,
                info.visibleItemsInfo.lastOrNull()?.index ?: -1,
            )
        }.collect { currentOnMetrics(it) }
    }
    LaunchedEffect(listState) {
        snapshotFlow {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()
            last != null && last.index == info.totalItemsCount - 1 &&
                last.offset + last.size <= info.viewportEndOffset
        }.collect { atEnd -> if (atEnd) unread = 0 }
    }
    val cap = with(LocalDensity.current) { capPx.coerceAtLeast(0).toDp() }
    var panelOrigin by remember { mutableStateOf(Offset.Zero) }
    val tint = MaterialTheme.colorScheme.surface.copy(alpha = if (backdropLayer == null) 0.97f
        else if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) 0.7f else 0.5f)
    Row(modifier.heightIn(max = cap).testTag("warning-overlay"), verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (rows.isNotEmpty() || extraContent != null) {
            Surface(modifier = Modifier.weight(1f).heightIn(max = cap),
                color = Color.Transparent,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Box {
                    if (backdropLayer != null) Box(Modifier.matchParentSize()
                        .onGloballyPositioned { panelOrigin = it.positionInRoot() }
                        .graphicsLayer { renderEffect = BlurEffect(7.dp.toPx(), 7.dp.toPx()) }
                        .drawBehind {
                            val offset = backdropOrigin - panelOrigin
                            translate(offset.x, offset.y) { drawLayer(backdropLayer) }
                        })
                    Box(Modifier.matchParentSize().background(tint))
                    LazyColumn(state = listState, modifier = Modifier.testTag("warning-list")) {
                        if (extraContent != null) item(key = "legacy-content") { extraContent() }
                        items(rows, key = { "${it.key.owner}:${it.key.source.length}:${it.key.source}:${it.key.occurrence}" }) { row ->
                            WarningOverlayRow(row, onAction, onExpand)
                        }
                    }
                }
            }
        } else Spacer(Modifier.weight(1f))
        if (activeCount > 0 || hiddenCount > 0 || unread > 0) {
            if (unread > 0) {
                TextButton(onClick = {
                    scope.launch {
                        if (rows.isNotEmpty()) listState.animateScrollToItem(rows.lastIndex + headerCount)
                        unread = 0
                    }
                }, modifier = Modifier.semantics { contentDescription = "$unread new warnings. Show latest" }) {
                    Icon(painterResource(android.R.drawable.arrow_down_float), contentDescription = null)
                    Text("$unread")
                }
            } else {
                IconButton(onClick = {
                    if (hiddenCount > 0) beforeRecall = keys.toSet()
                    onRecall()
                }, modifier = Modifier.semantics {
                    contentDescription = "$activeCount active warnings, $hiddenCount hidden. Restore hidden warnings"
                }) {
                    Box {
                        Icon(painterResource(android.R.drawable.ic_popup_reminder), contentDescription = null)
                        Text("$activeCount", Modifier.align(Alignment.BottomEnd).background(MaterialTheme.colorScheme.surface),
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WarningOverlayRow(row: DashboardWarning, onAction: (WarningKey, WarningAction) -> Unit,
    onExpand: (WarningKey) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(start = 8.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 3.dp, height = 32.dp).background(MaterialTheme.colorScheme.error))
        Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 5.dp)) {
            val expandModifier = if (row.pinned && !row.detailsExpanded && row.detail != null)
                Modifier.clickable { onExpand(row.key) }.semantics { contentDescription = "Expand details for ${row.title}" }
            else Modifier
            Text(row.title, modifier = expandModifier, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
            if (row.detailsExpanded) row.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            val secondaryActions = row.actions.filterIsInstance<WarningAction.Firmware>()
            if (secondaryActions.isNotEmpty()) FlowRow {
                secondaryActions.forEach { action ->
                    TextButton(onClick = { onAction(row.key, action) }) { Text(action.actionId) }
                }
            }
        }
        row.actions.filterNot { it == WarningAction.Hide || it is WarningAction.Firmware }.forEach { action ->
            val label = when (action) {
                WarningAction.Ack -> "Ack"
                WarningAction.Copy -> "Copy"
                WarningAction.FixIt -> "Fix it"
                WarningAction.Stop -> "Stop"
                is WarningAction.Firmware -> action.actionId
                WarningAction.Hide -> "Hide"
            }
            TextButton(onClick = { onAction(row.key, action) }, modifier = Modifier.semantics {
                contentDescription = "${if (action == WarningAction.Ack) "Acknowledge" else label} ${row.title}"
            }) { Text(label) }
        }
        if (WarningAction.Hide in row.actions) IconButton(onClick = { onAction(row.key, WarningAction.Hide) },
            modifier = Modifier.semantics { contentDescription = "Hide ${row.title}" }) {
            Icon(painterResource(android.R.drawable.ic_menu_close_clear_cancel), contentDescription = null)
        }
    }
}
