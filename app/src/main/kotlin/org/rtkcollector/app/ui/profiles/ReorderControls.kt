package org.rtkcollector.app.ui.profiles

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.rtkcollector.app.profile.OrderDraft
import org.rtkcollector.app.profile.reconcileDisplayOrder

internal class ProfileReorderBinding(
    val order: List<String>,
    val open: () -> OrderDraft?,
    val save: suspend (OrderDraft, List<String>) -> Boolean,
)

internal fun List<ProfileListRow>.inPresentationOrder(order: List<String>): List<ProfileListRow> {
    val pinned = setOf("__rtkcollector_upload_off__", "__none__")
    val indexed = associateBy(ProfileListRow::id)
    return filter { it.id in pinned } + reconcileDisplayOrder(order, map { it.id }.filterNot(pinned::contains))
        .map(indexed::getValue)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReorderButton(enabled: Boolean, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text("Reorder") } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.semantics { contentDescription = "Reorder" }) {
            val color = MaterialTheme.colorScheme.onSurface
            Canvas(Modifier.size(20.dp)) {
                val w = size.width
                val h = size.height
                val stroke = 1.6.dp.toPx()
                drawLine(color, Offset(w * .3f, h * .2f), Offset(w * .3f, h * .8f), stroke)
                drawLine(color, Offset(w * .3f, h * .2f), Offset(w * .12f, h * .38f), stroke)
                drawLine(color, Offset(w * .3f, h * .2f), Offset(w * .48f, h * .38f), stroke)
                drawLine(color, Offset(w * .7f, h * .2f), Offset(w * .7f, h * .8f), stroke)
                drawLine(color, Offset(w * .7f, h * .8f), Offset(w * .52f, h * .62f), stroke)
                drawLine(color, Offset(w * .7f, h * .8f), Offset(w * .88f, h * .62f), stroke)
            }
        }
    }
}

internal fun List<String>.moveWithinOrder(id: String, to: Int): List<String> {
    val from = indexOf(id)
    if (from < 0 || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

@Composable
internal fun ReorderControls(
    draft: OrderDraft,
    rows: List<ProfileListRow>,
    onSave: suspend (List<String>) -> Boolean,
    onReload: () -> Unit,
    onCancel: () -> Unit,
) {
    var ids by remember(draft) { mutableStateOf(draft.movable) }
    var failed by remember(draft) { mutableStateOf(false) }
    var saving by remember(draft) { mutableStateOf(false) }
    val saveScope = rememberCoroutineScope()
    val list = rememberLazyListState()
    var dragged by remember(draft) { mutableStateOf<String?>(null) }
    var dragY by remember(draft) { mutableFloatStateOf(0f) }
    val edge = with(LocalDensity.current) { 40.dp.toPx() }
    fun move(id: String, direction: Int): Boolean {
        if (saving) return false
        val next = ids.moveWithinOrder(id, ids.indexOf(id) + direction)
        if (next == ids) return false
        ids = next
        return true
    }
    LaunchedEffect(dragged, edge) {
        val id = dragged ?: return@LaunchedEffect
        while (true) {
            val info = list.layoutInfo
            val up = dragY < info.viewportStartOffset + edge
            val down = dragY > info.viewportEndOffset - edge
            if (up != down) list.scrollBy(if (up) -edge / 4 else edge / 4)
            val visible = list.layoutInfo.visibleItemsInfo
            val target = visible.filter { item -> (item.key as? String)?.let(ids::contains) == true }.minByOrNull {
                kotlin.math.abs(dragY - (it.offset + it.size / 2f))
            }?.key as? String
            if (target != null) ids = ids.moveWithinOrder(id, ids.indexOf(target))
            delay(32)
        }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Column {
                Text("Reorder")
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SortOrderButton(descending = false, enabled = !saving) { ids = draft.sortedIds(false, ids) }
                    SortOrderButton(descending = true, enabled = !saving) { ids = draft.sortedIds(true, ids) }
                    HeaderActionButton(if (saving) "Close" else "Cancel", enabled = true, confirm = false, onClick = onCancel)
                    HeaderActionButton("Save", enabled = dragged == null && !saving, confirm = true) {
                        val selection = ids
                        saving = true
                        saveScope.launch {
                            try { failed = !onSave(selection) } finally { saving = false }
                        }
                    }
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (failed && !saving) {
                    Text("Order could not be saved. Retry or reload the list.", color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { failed = false; onReload() }) { Text("Reload") }
                }
                LazyColumn(state = list, modifier = Modifier.heightIn(max = 350.dp).testTag("reorder-list")) {
                    items(rows.inPresentationOrder(draft.merge(ids)), key = { it.id }) { row ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = if (row.isSelected) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surface,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(row.displayName, style = MaterialTheme.typography.bodyMedium)
                                    val detail = listOfNotNull(
                                        "Active".takeIf { row.isSelected },
                                        "Built-in".takeIf { row.isProtected },
                                        "Outside filter".takeIf { row.outsideFilter },
                                    ).joinToString(" / ")
                                    if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.labelSmall)
                                }
                                if (row.id in ids && !saving) DragHandle(
                                    name = row.name,
                                    onMove = { move(row.id, it) },
                                    onStart = {
                                        val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == row.id }
                                        if (item != null) {
                                            dragY = item.offset + item.size / 2f
                                            dragged = row.id
                                        }
                                    },
                                    onDrag = { dragY += it },
                                    onEnd = { dragged = null },
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeaderActionButton(label: String, enabled: Boolean, confirm: Boolean, onClick: () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
            val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f)
            Canvas(Modifier.size(20.dp)) {
                val stroke = 1.8.dp.toPx()
                if (confirm) {
                    drawLine(color, Offset(size.width * .15f, size.height * .5f), Offset(size.width * .4f, size.height * .75f), stroke)
                    drawLine(color, Offset(size.width * .4f, size.height * .75f), Offset(size.width * .88f, size.height * .22f), stroke)
                } else {
                    drawLine(color, Offset(size.width * .2f, size.height * .2f), Offset(size.width * .8f, size.height * .8f), stroke)
                    drawLine(color, Offset(size.width * .8f, size.height * .2f), Offset(size.width * .2f, size.height * .8f), stroke)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortOrderButton(descending: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val label = if (descending) "Sort Z-A" else "Sort A-Z"
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
    ) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
            val color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else .38f)
            Canvas(Modifier.size(20.dp)) {
                val w = size.width
                val h = size.height
                val stroke = 1.6.dp.toPx()
                listOf(.25f, .45f, .65f).let { sizes ->
                    (if (descending) sizes.reversed() else sizes).forEachIndexed { index, length ->
                        val y = h * (.24f + .25f * index)
                        drawLine(color, Offset(w * .08f, y), Offset(w * (.08f + length), y), stroke)
                    }
                }
                val start = if (descending) .79f else .21f
                val end = 1f - start
                val corner = if (descending) end + .16f else end - .16f
                drawLine(color, Offset(w * .82f, h * start), Offset(w * .82f, h * end), stroke)
                drawLine(color, Offset(w * .68f, h * corner), Offset(w * .82f, h * end), stroke)
                drawLine(color, Offset(w * .96f, h * corner), Offset(w * .82f, h * end), stroke)
            }
        }
    }
}

@Composable
private fun DragHandle(
    name: String,
    onMove: (Int) -> Boolean,
    onStart: () -> Unit,
    onDrag: (Float) -> Unit,
    onEnd: () -> Unit,
) {
    val start by rememberUpdatedState(onStart)
    val drag by rememberUpdatedState(onDrag)
    val end by rememberUpdatedState(onEnd)
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier.size(48.dp)
            .semantics {
                contentDescription = "Reorder $name"
                customActions = listOf(
                    CustomAccessibilityAction("Move up") { onMove(-1) },
                    CustomAccessibilityAction("Move down") { onMove(1) },
                )
            }
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) false
                else when (event.key) {
                    Key.DirectionUp -> onMove(-1)
                    Key.DirectionDown -> onMove(1)
                    else -> false
                }
            }
            .focusable()
            .pointerInput(Unit) {
                detectVerticalDragGestures(onDragStart = { start() }, onDragEnd = { end() }, onDragCancel = { end() }) {
                        change, amount ->
                    change.consume()
                    drag(amount)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(18.dp)) {
            for (column in 1..2) for (row in 1..3) {
                drawCircle(color, 1.4.dp.toPx(), Offset(size.width * column / 3, size.height * row / 4))
            }
        }
    }
}
