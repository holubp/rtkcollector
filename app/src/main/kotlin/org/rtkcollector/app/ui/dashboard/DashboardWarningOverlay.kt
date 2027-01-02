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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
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
import org.rtkcollector.app.R
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

data class DashboardWarningViewportMetrics(
    val firstVisibleKey: WarningKey?,
    val firstVisibleOffsetPx: Int,
    val viewportStartPx: Int,
    val viewportEndPx: Int,
    val lastVisibleIndex: Int,
)

private fun WarningKey.overlayItemKey() = "$owner:${source.length}:$source:$occurrence"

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
    recallInFooter: Boolean = false,
    restoredKey: WarningKey? = null,
    onRestoreHandled: () -> Unit = {},
) {
    if (capPx <= 0) return
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val currentOnMetrics by rememberUpdatedState(onMetrics)
    var previousKeys by remember { mutableStateOf(emptySet<WarningKey>()) }
    var beforeRecall by remember { mutableStateOf<Set<WarningKey>?>(null) }
    var unreadKeys by remember { mutableStateOf(emptySet<WarningKey>()) }
    val unread = unreadKeys.size
    val keys = rows.map { it.key }
    val headerCount = if (extraContent != null) 1 else 0
    // Sample the old layout before applying the new rows, even if its tail is being removed.
    val wasFollowing = remember(keys, headerCount) {
        Snapshot.withoutReadObservation { !listState.canScrollForward }
    }
    LaunchedEffect(keys, hiddenCount, headerCount, restoredKey) {
        val recalledIndex = restoredKey?.let { keys.indexOf(it).takeIf { index -> index >= 0 } } ?: beforeRecall?.takeIf { hiddenCount == 0 }?.let { visibleBefore ->
            beforeRecall = null
            keys.indexOfLast { it !in visibleBefore }.takeIf { it >= 0 }
        }
        val currentKeys = keys.toSet()
        if (recalledIndex != null) {
            // An explicit bell press may move the viewport; background arrivals still preserve it.
            listState.scrollToItem(recalledIndex + headerCount)
            unreadKeys = emptySet()
        } else if (rows.isEmpty()) {
            unreadKeys = emptySet()
        } else if (currentKeys != previousKeys && wasFollowing) {
            listState.scrollToItem(rows.lastIndex + headerCount)
            unreadKeys = emptySet()
        } else unreadKeys = (unreadKeys intersect currentKeys) + (currentKeys - previousKeys)
        previousKeys = currentKeys
        if (restoredKey != null) onRestoreHandled()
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
        }.collect { atEnd -> if (atEnd) unreadKeys = emptySet() }
    }
    val cap = with(LocalDensity.current) { capPx.coerceAtLeast(0).toDp() }
    var panelOrigin by remember { mutableStateOf(Offset.Zero) }
    val surface = MaterialTheme.colorScheme.surface
    val blurTint = surface.copy(alpha = if (surface.luminance() < 0.5f) 0.7f else 0.5f)
    val fallbackTint = surface.copy(alpha = 0.97f)
    val activate: () -> Unit = {
        if (unread > 0) {
            val covered = unreadKeys
            scope.launch {
                if (rows.isNotEmpty()) listState.animateScrollToItem(rows.lastIndex + headerCount)
                unreadKeys = unreadKeys - covered
            }
        } else {
            if (hiddenCount > 0) beforeRecall = keys.toSet()
            onRecall()
        }
    }
    Row(modifier.heightIn(max = cap).testTag("warning-overlay"), verticalAlignment = Alignment.Bottom,
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        if (rows.isNotEmpty() || extraContent != null) {
            Surface(modifier = Modifier.weight(1f).heightIn(max = cap).testTag("warning-panel"),
                color = Color.Transparent,
                shape = MaterialTheme.shapes.small,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Box {
                    if (backdropLayer != null) Box(Modifier.matchParentSize()
                        .onGloballyPositioned { panelOrigin = it.positionInRoot() }
                        .drawWithContent { if (drawContext.canvas.nativeCanvas.isHardwareAccelerated) drawContent() }
                        .graphicsLayer { renderEffect = BlurEffect(7.dp.toPx(), 7.dp.toPx()) }
                        .drawBehind {
                            val offset = backdropOrigin - panelOrigin
                            translate(offset.x, offset.y) { drawLayer(backdropLayer) }
                        })
                    Box(Modifier.matchParentSize().drawBehind {
                        drawRect(if (backdropLayer != null && drawContext.canvas.nativeCanvas.isHardwareAccelerated) blurTint else fallbackTint)
                    })
                    LazyColumn(state = listState, modifier = Modifier.testTag("warning-list")) {
                        if (extraContent != null) item(key = "legacy-content") { extraContent() }
                        items(rows, key = { it.key.overlayItemKey() }) { row ->
                            WarningOverlayRow(row, onAction, onExpand)
                        }
                    }
                }
            }
        } else Spacer(Modifier.weight(1f))
        if (recallInFooter && unread > 0) {
            IconButton(onClick = activate, modifier = Modifier.size(48.dp)
                .semantics { contentDescription = "$unread new warnings. Show latest" }) {
                Text("$unread", color = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier.background(MaterialTheme.colorScheme.errorContainer, MaterialTheme.shapes.small)
                        .padding(8.dp))
            }
        } else if (!recallInFooter && (activeCount > 0 || hiddenCount > 0)) {
            WarningRecallControl(activeCount, hiddenCount, unread, activate)
        }
    }
}

@Composable
fun WarningRecallControl(
    bulk: WarningBulk,
    sounding: Boolean,
    onMinimize: (List<WarningKey>) -> Unit,
    onRestore: (List<WarningKey>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val empty = bulk.expanded.isEmpty() && bulk.minimized.isEmpty()
    val container = modifier.height(48.dp)
    if (empty) {
        Spacer(container)
        return
    }
    Surface(
        modifier = container.testTag("warning-recall"),
        shape = androidx.compose.foundation.shape.CircleShape,
        color = if (sounding) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (sounding) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurface,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (bulk.expanded.isNotEmpty()) {
                WarningRecallAction("Minimize", bulk.expanded.size, showBell = bulk.minimized.isEmpty(),
                    up = false, modifier = Modifier.weight(1f)) {
                    onMinimize(bulk.expanded)
                }
            }
            if (bulk.expanded.isNotEmpty() && bulk.minimized.isNotEmpty()) {
                Box(Modifier.width(1.dp).height(24.dp).background(MaterialTheme.colorScheme.outlineVariant))
            }
            if (bulk.minimized.isNotEmpty()) {
                WarningRecallAction("Restore", bulk.minimized.size, showBell = true,
                    up = true, modifier = Modifier.weight(1f)) {
                    onRestore(bulk.minimized)
                }
            }
        }
    }
}

@Composable
private fun WarningRecallAction(
    verb: String,
    count: Int,
    showBell: Boolean,
    up: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    Row(modifier.height(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
        .semantics { contentDescription = "$verb $count ${if (count == 1) "warning" else "warnings"}" },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        if (showBell) Icon(painterResource(R.drawable.ic_rc23_bell), null, Modifier.size(14.dp)
            .testTag(if (up) "warning-restore-bell" else "warning-minimize-bell"))
        Icon(painterResource(if (up) R.drawable.ic_rc23_chevron_up else R.drawable.ic_rc23_chevron_down),
            contentDescription = null, modifier = Modifier.size(16.dp)
                .testTag(if (up) "warning-restore-chevron" else "warning-minimize-chevron"))
        Text(count.toString(), style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun WarningRecallControl(activeCount: Int, hiddenCount: Int, unread: Int, onClick: () -> Unit) {
    val description = if (unread > 0) "$unread new warnings. Show latest"
        else "$activeCount active warnings, $hiddenCount hidden. Restore hidden warnings"
    Surface(onClick = onClick, modifier = Modifier.size(width = 56.dp, height = 40.dp)
        .testTag("warning-recall").semantics { contentDescription = description },
        shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer) {
        Row(horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(if (unread > 0) android.R.drawable.arrow_down_float else android.R.drawable.ic_popup_reminder), null,
                modifier = Modifier.size(20.dp))
            Text("${if (unread > 0) unread else activeCount}", style = MaterialTheme.typography.labelMedium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WarningOverlayRow(row: DashboardWarning, onAction: (WarningKey, WarningAction) -> Unit,
    onExpand: (WarningKey) -> Unit) {
    val inlineActions = row.actions.count { it !is WarningAction.Firmware } <= 2
    val hasDetail = !row.detail.isNullOrBlank()
    Column(Modifier.fillMaxWidth().testTag("warning-row-${row.key.source}")) {
        Row(Modifier.fillMaxWidth().heightIn(min = 50.dp).padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(width = 3.dp, height = 32.dp).background(MaterialTheme.colorScheme.error))
            Icon(painterResource(row.icon.drawableRes), null, Modifier.padding(start = 5.dp).size(18.dp),
                tint = MaterialTheme.colorScheme.error)
            Column(Modifier.weight(1f).padding(horizontal = 5.dp, vertical = 5.dp)) {
                Text(row.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                if (row.detailsExpanded) row.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                val secondaryActions = row.actions.filterIsInstance<WarningAction.Firmware>()
                if (secondaryActions.isNotEmpty()) FlowRow {
                    secondaryActions.forEach { action ->
                        TextButton(onClick = { onAction(row.key, action) }) { Text(action.actionId) }
                    }
                }
            }
            if (inlineActions) WarningActions(row, hasDetail, onAction, onExpand)
        }
        if (!inlineActions) FlowRow(Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.End, verticalArrangement = Arrangement.Center) {
            WarningActions(row, hasDetail, onAction, onExpand)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)))
    }
}

@Composable
private fun WarningActions(
    row: DashboardWarning,
    hasDetail: Boolean,
    onAction: (WarningKey, WarningAction) -> Unit,
    onExpand: (WarningKey) -> Unit,
) {
    row.actions.filterNot { it == WarningAction.Hide || it is WarningAction.Firmware }
        .sortedBy { it == WarningAction.Ack }.forEach { action ->
            val label = when (action) {
                WarningAction.Ack -> "Ack"
                WarningAction.Copy -> "Copy"
                WarningAction.FixIt -> "Fix it"
                WarningAction.Stop -> "Stop"
                is WarningAction.Firmware -> action.actionId
                WarningAction.Hide -> "Hide"
            }
            TextButton(onClick = { onAction(row.key, action) }, colors = ButtonDefaults.textButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
                modifier = Modifier.widthIn(min = 48.dp).heightIn(min = 48.dp).semantics {
                    contentDescription = "${if (action == WarningAction.Ack) "Acknowledge" else label} ${row.title}"
                }) { Text(label) }
        }
    if (WarningAction.Hide !in row.actions || (row.pinned && !hasDetail)) return
    val expanding = row.pinned && !row.detailsExpanded
    val label = when {
        expanding -> "Expand details for"
        row.pinned -> "Collapse details for"
        else -> "Hide"
    }
    IconButton(onClick = { if (expanding) onExpand(row.key) else onAction(row.key, WarningAction.Hide) },
        modifier = Modifier.size(48.dp).semantics { contentDescription = "$label ${row.title}" }) {
        Box(Modifier.size(36.dp).testTag("warning-close-face-${row.key.source}").background(
            MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.65f),
            androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
            val icon = when {
                expanding -> R.drawable.ic_rc23_chevron_down
                row.pinned -> R.drawable.ic_rc23_chevron_up
                else -> R.drawable.ic_rc23_x
            }
            Icon(painterResource(icon), null, Modifier.size(16.dp).testTag("warning-close-glyph-${row.key.source}"))
        }
    }
}
