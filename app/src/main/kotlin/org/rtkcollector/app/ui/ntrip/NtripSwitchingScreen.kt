package org.rtkcollector.app.ui.ntrip

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import org.rtkcollector.app.recording.CorrectionHandoverPhase

private data class SwitchingPalette(
    val paper: Color, val ink: Color, val secondary: Color, val divider: Color, val tone: Color,
    val action: Color, val onAction: Color, val good: Color, val green: Color, val bad: Color,
    val amber: Color, val hint: Color, val danger: Color, val dark: Boolean,
)

private val light = SwitchingPalette(Color.White, Color(0xff192633), Color(0xff516475), Color(0xffd4dde6),
    Color(0xfff4f7fa), Color(0xff1767ae), Color.White, Color(0xff145a18), Color(0xffe8f5e9),
    Color(0xff9b4016), Color(0xfffff1df), Color(0xffedf5fd), Color(0xffbf3932), false)
private val dark = SwitchingPalette(Color(0xff111827), Color(0xffe5edf8), Color(0xffacbbcc), Color(0xff304256),
    Color(0xff172235), Color(0xff9cc9ff), Color(0xff112640), Color(0xff87da90), Color(0xff13342b),
    Color(0xffffc77f), Color(0xff382a1b), Color(0xff1d3451), Color(0xffff8f87), true)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NtripSwitchingScreen(state: SwitchingState, onAction: (SwitchingAction) -> Unit) {
    val colors = if (MaterialTheme.colorScheme.surface.luminance() < 0.4f) dark else light
    BoxWithConstraints(Modifier.fillMaxSize().background(colors.paper).systemBarsPadding()) {
        val compact = maxWidth <= 395.dp
        val showSourceGlyph = maxWidth > 350.dp
        Column(Modifier.fillMaxSize().testTag("ntrip-switching")) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                GlyphButton("Back", "back", colors.ink) { onAction(SwitchingAction.Back) }
                Text("NTRIP switching", Modifier.weight(1f), color = colors.ink, fontSize = 19.sp,
                    lineHeight = 22.sp, fontWeight = FontWeight.Medium)
                if (state.recording) {
                    Box(Modifier.size(8.dp).background(colors.danger, CircleShape))
                    Text("REC", Modifier.padding(start = 5.dp), color = colors.danger, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold)
                } else Text("Idle", color = colors.secondary, fontSize = 12.sp)
                GlyphButton("Refresh station list", "refresh", colors.action) { onAction(SwitchingAction.Refresh) }
            }
            val connected = state.connected && !state.switching && state.handoverPhase == null
            val activeColor = if (connected) colors.good else colors.action
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp)
                .background(if (connected) colors.green else colors.hint)
                .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 7.dp else 11.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (showSourceGlyph) StationGlyph(if (state.switching) "refresh" else "tower", activeColor,
                    Modifier.size(if (compact) 19.dp else 24.dp))
                Column(Modifier.weight(1f).testTag("ntrip-active-label")) {
                    Text(listOfNotNull(state.sourceHeading, state.currentRow?.candidate?.casterName).joinToString(" · "),
                        color = activeColor, fontSize = if (compact) 11.sp else 12.sp, lineHeight = 16.sp)
                    Text(state.current?.mountpoint ?: "None", color = activeColor, fontSize = if (compact) 15.sp else 16.sp,
                        lineHeight = 20.sp, fontWeight = FontWeight.Bold)
                }
                Column(horizontalAlignment = Alignment.End) {
                    state.currentRow?.km?.let { Distance(it, activeColor, 16) }
                    Text(when {
                        state.handoverPhase == CorrectionHandoverPhase.PREVIOUS -> "Previous"
                        state.handoverPhase == CorrectionHandoverPhase.CHECKING -> "Checking RTCM"
                        state.handoverPhase == CorrectionHandoverPhase.RESTORING -> "Restoring"
                        state.handoverPhase == CorrectionHandoverPhase.DISCONNECTED -> "Disconnected"
                        state.switching -> "Switch in progress"
                        connected -> "RTCM active"
                        state.recording -> "Disconnected"
                        state.currentRow?.candidate?.saved?.isNotEmpty() == true -> "Saved profile"
                        state.current != null -> "Temporary"
                        else -> ""
                    }, color = activeColor, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 7.dp)) {
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(7.dp)).border(1.dp, colors.action, RoundedCornerShape(7.dp))) {
                    SwitchingScope.entries.forEach { scope ->
                        val selected = state.scope == scope
                        Box(Modifier.weight(1f).heightIn(min = 38.dp)
                            .background(if (selected) colors.action else colors.paper)
                            .clickable(enabled = !state.scopeLocked, role = Role.Tab) { onAction(SwitchingAction.Scope(scope)) },
                            contentAlignment = Alignment.Center) {
                            Text(if (scope == SwitchingScope.CURRENT) "Current caster" else "All casters",
                                color = if (selected) colors.onAction else colors.action, fontSize = 14.sp,
                                lineHeight = 17.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 11.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StationGlyph("target", colors.action, Modifier.size(19.dp))
                    Text(state.position?.let {
                        val origin = if (!it.fromPhone) "Rover" else if (it.approximate) "Phone (approximate)" else "Phone"
                        "$origin · ${it.ageMs / 1000} s ago"
                    } ?: "No position", Modifier.weight(1f), color = colors.ink, fontSize = 14.sp,
                        lineHeight = 17.sp, fontWeight = FontWeight.Bold)
                    Text(state.cacheLabel, color = colors.secondary, fontSize = 12.sp, lineHeight = 15.sp)
                }
                Spacer(Modifier.height(6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).heightIn(min = 28.dp)
                        .toggleable(state.fallback, role = Role.Checkbox) { onAction(SwitchingAction.Fallback(it)) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(18.dp).background(if (state.fallback) colors.action else colors.paper, RoundedCornerShape(3.dp))
                            .border(1.dp, colors.secondary, RoundedCornerShape(3.dp)), contentAlignment = Alignment.Center) {
                            if (state.fallback) StationGlyph("check", colors.onAction, Modifier.size(14.dp))
                        }
                        Text("Allow using device position as fallback", color = colors.secondary,
                            fontSize = 13.sp, lineHeight = 16.sp)
                    }
                    if (state.scope == SwitchingScope.ALL && state.casterOptions.isNotEmpty() && !state.scopeLocked) {
                        TextButton(onClick = { onAction(SwitchingAction.OpenCasterOptions(true)) }) { Text("Casters") }
                    }
                }
            }
            state.progress?.let { progress ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${progress.caster} · ${progress.ordinal}/${progress.total}", Modifier.weight(1f),
                            color = colors.action, fontSize = 13.sp)
                        TextButton(onClick = { onAction(SwitchingAction.CancelRefresh) }) { Text("Cancel") }
                    }
                    LinearProgressIndicator(progress = { if (progress.total > 0) progress.ordinal.toFloat() / progress.total else 0f },
                        modifier = Modifier.fillMaxWidth().height(5.dp), color = colors.action, trackColor = colors.divider)
                }
            }
            val notices = listOfNotNull(state.message) + state.problems
            if (notices.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().heightIn(max = 112.dp).background(colors.amber)
                    .verticalScroll(rememberScrollState())) {
                    notices.forEach { notice ->
                        Text(notice, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                            color = colors.bad, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                }
            }
            if (state.position == null) {
                Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    StationGlyph("target", colors.secondary, Modifier.size(32.dp))
                    Text("Position unavailable", color = colors.ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    if (state.fallback && state.phoneFallbackBlocked) {
                        Text("Phone fallback requires Mock GPS off and no pending setup or cleanup.", color = colors.secondary,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    state.phoneFallbackNotice?.let {
                        Text(it, color = colors.secondary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    if (state.offerPrecisePhoneRetry) {
                        TextButton(onClick = { onAction(SwitchingAction.RequestPrecisePhonePosition) }) {
                            Text("Retry with precise phone location")
                        }
                    }
                    TextButton(onClick = { onAction(SwitchingAction.OpenSaved) }) { Text("Saved mountpoints") }
                }
            } else {
                Row(Modifier.fillMaxWidth().background(colors.tone).heightIn(min = 34.dp).padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("Physical stations (${state.ranked.size})", Modifier.weight(1f),
                        color = colors.secondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text("Distance", color = colors.secondary, fontSize = 12.sp)
                    StationGlyph("chevron", colors.secondary, Modifier.size(15.dp))
                }
                LazyColumn(Modifier.weight(1f)) {
                    items(state.ranked, key = { "station:${it.key.casterId}/${it.key.mountpoint}" }) { row ->
                        StationListRow(row, state.current == row.key && connected, compact, colors, onAction)
                    }
                    if (state.unsupported.isNotEmpty()) {
                        item {
                            Row(Modifier.fillMaxWidth().background(colors.tone).heightIn(min = 48.dp)
                                .clickable { onAction(SwitchingAction.ToggleNetwork) }.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Text("Virtual & network services", Modifier.weight(1f), color = colors.secondary, fontSize = 14.sp)
                                Text(state.unsupported.size.toString(), color = colors.secondary, fontSize = 14.sp)
                                StationGlyph("chevron", colors.secondary, Modifier.size(16.dp))
                            }
                        }
                        if (state.networkExpanded) items(state.unsupported, key = { "network:${it.key.casterId}/${it.key.mountpoint}" }) { row ->
                            Row(Modifier.fillMaxWidth().background(colors.tone).heightIn(min = 48.dp)
                                .padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(row.key.mountpoint, color = colors.ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                    Text(stationLocality(row), color = colors.secondary, fontSize = 12.sp)
                                }
                                Text("Not supported", color = colors.bad, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        if (state.casterOptionsOpen) {
            AlertDialog(
                onDismissRequest = { onAction(SwitchingAction.OpenCasterOptions(false)) },
                title = { Text("All casters") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 360.dp)) {
                        items(state.casterOptions, key = { it.id }) { caster ->
                            val enabled = !caster.current && !state.casterOptionsSaving
                            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(caster.included, enabled = enabled, role = Role.Checkbox) {
                                    onAction(SwitchingAction.IncludeCaster(caster.id, it))
                                }, verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = caster.included, onCheckedChange = null, enabled = enabled)
                                Column(Modifier.weight(1f).padding(start = 9.dp)) {
                                    Text(caster.label)
                                    if (caster.current) Text("Current caster", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { onAction(SwitchingAction.OpenCasterOptions(false)) }) { Text("Close") }
                },
            )
        }
        state.details?.let { SwitchingDetails(state, it, colors, onAction) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StationListRow(row: StationView, active: Boolean, compact: Boolean, colors: SwitchingPalette,
    onAction: (SwitchingAction) -> Unit) {
    val saved = row.candidate.saved.isNotEmpty()
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).heightIn(min = 48.dp)
        .background(if (active) colors.green else colors.paper).drawBehind {
            drawLine(colors.divider, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f))
            if (active) drawLine(colors.good, Offset(1.5.dp.toPx(), 0f), Offset(1.5.dp.toPx(), size.height), 3.dp.toPx())
        }.testTag("station-${row.key.casterId}-${row.key.mountpoint}"),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).fillMaxHeight().clickable(role = Role.Button) { onAction(SwitchingAction.Details(row)) }
            .padding(start = if (compact) 11.dp else 15.dp, end = if (compact) 9.dp else 13.dp,
                top = 6.dp, bottom = if (compact) 6.dp else 8.dp)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val size = if (compact) 14 else 15
                Text(row.key.mountpoint, Modifier.weight(1f), color = if (active) colors.good else colors.ink,
                    fontSize = size.sp, lineHeight = (size + 3).sp, fontWeight = FontWeight.SemiBold)
                row.km?.let { Distance(it, if (active) colors.good else colors.action, if (compact) 15 else 16) }
            }
            Row(Modifier.padding(top = 1.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                if (active) StationGlyph("check", colors.good, Modifier.size(12.dp))
                Text((if (active) "Connected · " else "") + stationLocality(row),
                    color = if (active) colors.good else colors.secondary, fontSize = 12.sp, lineHeight = 16.sp)
            }
            val systems = stationSystemsLabel(row)
            val version = row.candidate.advertised?.rtcmVersion
            if (systems.isNotEmpty() || version != null || row.plaintext) {
                FlowRow(Modifier.padding(top = 5.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 3.dp else 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    systems.forEach { system ->
                        val (background, text) = chipColors(system, colors)
                        Box(Modifier.widthIn(min = if (compact) 30.dp else 33.dp).background(background, RoundedCornerShape(4.dp))
                            .padding(horizontal = 4.dp, vertical = 2.dp), contentAlignment = Alignment.Center) {
                            Text(system, color = text, fontSize = if (compact) 10.sp else 10.5.sp,
                                lineHeight = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    version?.let { Text("RTCM $it", color = colors.secondary, fontSize = 11.sp, lineHeight = 17.sp) }
                    if (row.plaintext) Text("PLAINTEXT", Modifier.semantics {
                        contentDescription = "Plaintext NTRIP. Credentials are transmitted without encryption."
                    }, color = colors.bad, fontSize = 10.sp, lineHeight = 17.sp)
                }
            }
            row.bands?.let { bands ->
                Text("${bands.compactLabel} · ${bands.provenance}", Modifier.padding(top = 3.dp).testTag("ntrip-row-bands"),
                    color = colors.secondary, fontSize = 11.sp, lineHeight = 15.sp)
            }
        }
        val label = if (saved) "Saved" else "Save"
        val color = if (saved) colors.good else colors.action
        Column(Modifier.width(if (compact) 55.dp else 62.dp).fillMaxHeight().heightIn(min = 48.dp).drawBehind {
            drawLine(colors.divider, Offset(0.5f, size.height * .2f), Offset(0.5f, size.height * .8f))
        }.clickable(enabled = !saved, role = Role.Button) { onAction(SwitchingAction.Save(row)) }
            .semantics { contentDescription = "$label ${row.key.mountpoint}" },
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
            StationGlyph(if (saved) "saved" else "save", color, Modifier.size(20.dp))
            Text(label, color = color, fontSize = 12.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwitchingDetails(state: SwitchingState, row: StationView, colors: SwitchingPalette,
    onAction: (SwitchingAction) -> Unit) {
    val current = state.current == row.key
    ModalBottomSheet(onDismissRequest = { onAction(SwitchingAction.Dismiss) }, containerColor = colors.paper,
        contentColor = colors.ink, shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp),
        dragHandle = null,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().testTag("ntrip-source-details").verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp).padding(top = 12.dp, bottom = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(row.key.mountpoint, Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                GlyphButton("Close details", "close", colors.action) { onAction(SwitchingAction.Dismiss) }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stationLocality(row), Modifier.weight(1f), color = colors.ink, fontSize = 14.sp)
                row.km?.let { Distance(it, colors.action, 20) }
            }
            val delta = state.currentRow?.km?.let { active -> row.km?.let { active - it } }
            val comparison = if (current) {
                if (state.recording) "Current correction source" else "Selected for next recording"
            } else delta?.let {
                if (kotlin.math.abs(it) < .05) "Same distance as ${state.current?.mountpoint}"
                else "${distanceLabel(kotlin.math.abs(it))} ${if (it > 0) "closer than" else "farther than"} ${state.current?.mountpoint}"
            }
            comparison?.let { Text(it, Modifier.padding(vertical = 12.dp), color = colors.secondary, fontSize = 14.sp) }
            DetailRule("Corrections", colors) {
                Text(row.candidate.advertised?.rtcmVersion?.let { "RTCM $it" } ?: "Unknown",
                    fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            DetailRule("GNSS", colors, note = "Bands: Not reported".takeIf { row.bands == null }) {
                Text(stationSystemsLabel(row).joinToString(", ").ifEmpty { "Unknown" },
                    fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }
            row.bands?.let { bands -> DetailRule("Bands", colors) {
                Column(horizontalAlignment = Alignment.End) {
                    Text("${bands.compactLabel} · ${bands.provenance}",
                        fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    bands.byConstellation.groupBy({ it.first }, { it.second }).forEach { (system, signalBands) ->
                        Text("${system.name}: ${signalBands.sorted().joinToString(", ") { stationBandName(system, it) }}",
                            color = colors.secondary, fontSize = 12.sp)
                    }
                    Text("Other bands may be present.", color = colors.secondary, fontSize = 11.sp)
                }
            } }
            val savedCount = row.candidate.saved.size
            DetailRule("Profile", colors, minimum = 48) {
                if (savedCount == 0) TextButton(onClick = { onAction(SwitchingAction.Save(row)) },
                    modifier = Modifier.testTag("ntrip-source-save"),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.action),
                    contentPadding = PaddingValues(horizontal = 4.dp)) {
                    StationGlyph("bookmark", colors.action, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Save")
                } else Text("Saved", color = colors.good, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            if (savedCount == 0) {
                Text("Temporary selection · Not in saved profiles", fontSize = 12.sp, color = colors.secondary)
            } else if (savedCount > 1) {
                row.candidate.compatibleSaved.forEach { profile ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onAction(SwitchingAction.SavedIdentity(profile.id)) },
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = profile.id == state.detailSavedId, onClick = null)
                        Text(profile.name, Modifier.padding(start = 8.dp))
                    }
                }
            }
            if (row.plaintext) Text("Plaintext NTRIP. Credentials are transmitted without encryption.",
                Modifier.padding(top = 8.dp), color = colors.bad, fontSize = 13.sp)
            val checkingSaved = state.detailSavedId != null && state.loadingSavedCatalog
            if (checkingSaved) Text("Reading the saved sourcetable", color = colors.secondary, fontSize = 12.sp)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = { onAction(SwitchingAction.Dismiss) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("ntrip-source-dismiss"),
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.tone, contentColor = colors.action)) {
                    Text(if (current) "Close" else "Cancel")
                }
                if (!current) Button(onClick = { onAction(SwitchingAction.Confirm(row, state.detailSavedId)) },
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("ntrip-source-confirm"),
                    enabled = !checkingSaved && state.validateSelection(row, state.detailSavedId),
                    colors = ButtonDefaults.buttonColors(containerColor = colors.action, contentColor = colors.onAction),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    StationGlyph("switch", LocalContentColor.current, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.recording) "Switch now" else "Select")
                }
            }
        }
    }
}

@Composable
private fun DetailRule(
    label: String, colors: SwitchingPalette, minimum: Int = 39, note: String? = null,
    value: @Composable () -> Unit,
) {
    HorizontalDivider(color = colors.divider)
    Row(Modifier.fillMaxWidth().heightIn(min = minimum.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = colors.secondary, fontSize = 14.sp)
            note?.let { Text(it, Modifier.padding(start = 4.dp), color = colors.secondary, fontSize = 9.sp, lineHeight = 12.sp) }
        }
        Box(Modifier.weight(1.7f), contentAlignment = Alignment.CenterEnd) { value() }
    }
}

private fun stationLocality(row: StationView): String =
    listOf(row.candidate.casterName, listOfNotNull(row.candidate.advertised?.locality, row.candidate.advertised?.country)
        .filter(String::isNotBlank).joinToString(", "))
        .filter(String::isNotBlank).joinToString(" · ")

private fun distanceLabel(km: Double) = String.format(Locale.ROOT, "%.1f km", km)

@Composable
private fun Distance(km: Double, color: Color, size: Int) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(distanceLabel(km).substringBefore(' '), color = color, fontSize = size.sp, lineHeight = (size + 3).sp,
            fontWeight = FontWeight.Bold, maxLines = 1)
        Text("km", color = color, fontSize = 12.sp, maxLines = 1)
    }
}

private fun chipColors(system: String, colors: SwitchingPalette): Pair<Color, Color> = when (system) {
    "GPS" -> if (colors.dark) Color(0xff203f66) to Color(0xffacd4ff) else Color(0xffe2eeff) to Color(0xff18549c)
    "GAL" -> if (colors.dark) Color(0xff153f3d) to Color(0xff99e7d4) else Color(0xffdcf4ee) to Color(0xff066659)
    "GLO" -> if (colors.dark) Color(0xff392951) to Color(0xffdbc3ff) else Color(0xfff0e9fb) to Color(0xff6b419e)
    "BDS" -> if (colors.dark) Color(0xff4b331c) to Color(0xffffcf8b) else Color(0xffffefd7) to Color(0xff854810)
    else -> colors.tone to colors.secondary
}

@Composable
private fun GlyphButton(name: String, icon: String, color: Color, action: () -> Unit) {
    IconButton(onClick = action, modifier = Modifier.size(48.dp).semantics { contentDescription = name }) {
        StationGlyph(icon, color, Modifier.size(21.dp))
    }
}

@Composable
private fun StationGlyph(name: String, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        fun point(x: Float, y: Float) = Offset(size.width * x / 24f, size.height * y / 24f)
        fun lines(vararg positions: Pair<Float, Float>) {
            for (index in 1 until positions.size) {
                val a = positions[index - 1]
                val b = positions[index]
                drawLine(color, point(a.first, a.second), point(b.first, b.second), 1.65.dp.toPx())
            }
        }
        fun check() = lines(8f to 11f, 11f to 14f, 16f to 9f)
        when (name) {
            "back" -> { lines(20f to 12f, 5f to 12f); lines(12f to 5f, 5f to 12f, 12f to 19f) }
            "close" -> { lines(6f to 6f, 18f to 18f); lines(18f to 6f, 6f to 18f) }
            "switch" -> { lines(4f to 8f, 20f to 8f); lines(16f to 4f, 20f to 8f, 16f to 12f)
                lines(20f to 16f, 4f to 16f); lines(8f to 12f, 4f to 16f, 8f to 20f) }
            "refresh" -> {
                drawArc(color, 12f, 286f, false, topLeft = point(4f, 4f),
                    size = androidx.compose.ui.geometry.Size(size.width * 2f / 3, size.height * 2f / 3),
                    style = Stroke(1.65.dp.toPx()))
                lines(20f to 4f, 20f to 10f, 14f to 10f)
            }
            "target" -> {
                drawCircle(color, size.width * .28f, style = Stroke(1.6.dp.toPx()))
                drawCircle(color, size.width * .08f)
                lines(12f to 1f, 12f to 5f); lines(12f to 19f, 12f to 23f)
                lines(1f to 12f, 5f to 12f); lines(19f to 12f, 23f to 12f)
            }
            "tower" -> { lines(5f to 21f, 12f to 7f, 19f to 21f); lines(9f to 15f, 15f to 15f)
                lines(4f to 4f, 3f to 8f, 4f to 12f); lines(20f to 4f, 21f to 8f, 20f to 12f) }
            "chevron" -> lines(6f to 9f, 12f to 15f, 18f to 9f)
            "check" -> check()
            else -> {
                val bookmark = Path().apply {
                    moveTo(point(5f, 3f).x, point(5f, 3f).y)
                    for ((x, y) in listOf(19f to 3f, 19f to 21f, 12f to 17f, 5f to 21f)) {
                        val p = point(x, y); lineTo(p.x, p.y)
                    }
                    close()
                }
                drawPath(bookmark, color, style = Stroke(1.65.dp.toPx()))
                if (name == "saved") check()
            }
        }
    }
}
