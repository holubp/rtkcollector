package org.rtkcollector.app.ui.dashboard

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.key
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import android.graphics.Bitmap
import android.content.Intent
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.rtkcollector.app.ui.ComposeRenderFixture
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.recording.RecordingForegroundService
import org.json.JSONObject
import org.json.JSONArray
import androidx.compose.ui.geometry.Rect

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w900dp-h1500dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WarningOverlayRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun rejectedCoordinateCopyIsPresentOnceInVerboseExport() {
        val activity = compose.activity
        val settings = org.rtkcollector.app.diagnostics.DiagnosticsSettings(activity)
        val previous = settings.level
        val store = org.rtkcollector.app.diagnostics.DiagnosticsStore(activity.filesDir)
        val runtime = org.rtkcollector.app.diagnostics.RuntimeDiagnostics(store) { true }
        try {
            settings.level = DiagnosticLevel.VERBOSE
            val state = DashboardState.planned(workflow = "Rover", mountpoint = "Private mountpoint",
                initProfile = "Receiver", storage = "Private")
            compose.setContent {
                androidx.compose.material3.MaterialTheme {
                    HomeDashboard(state = state, onPrimaryAction = {}, onMenu = {}, onNtrip = {},
                        onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {}, onDevice = {},
                        onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
                }
            }
            compose.onNodeWithContentDescription("Position coordinates").performClick()
            compose.waitForIdle()
            assertTrue(runtime.flushForSnapshot())
            val zip = org.rtkcollector.app.diagnostics.DiagnosticsZipExporter(activity.cacheDir)
                .exportRuntimeLogs(store, store.status(true, false))
            java.util.zip.ZipFile(zip).use { archive ->
                val records = archive.entries().asSequence().filter { it.name.startsWith("runtime/") && !it.isDirectory }
                    .flatMap { archive.getInputStream(it).bufferedReader().use { reader -> reader.readLines().asSequence().map(::JSONObject) } }
                    .filter { it.optString("type") == "coordinate-copy-unavailable" }.toList()
                assertEquals(1, records.size)
                assertEquals("ABSENT", records.single().getJSONObject("attributes").getString("causeCode"))
                assertTrue(!records.toString().contains("Private mountpoint"))
            }
        } finally {
            settings.level = previous
        }
    }

    @Test fun admittedStartupOffersStopBeforeTheStreamIsVerified() {
        val owner = "admitted-session"
        val state = dashboardStateFromRecordingIntent(Intent()
            .putExtra(RecordingForegroundService.EXTRA_STATE_LIFECYCLE, "STARTING")
            .putExtra(RecordingForegroundService.EXTRA_STATE_SETUP_SESSION_ID, owner))
        val authority = org.rtkcollector.app.recording.RecordingStopConfirmation
        val activity = compose.activity
        authority.activate(owner)
        try {
            compose.setContent {
                androidx.compose.material3.MaterialTheme {
                    HomeDashboard(state = state, startInProgress = true,
                        onPrimaryAction = {
                            org.rtkcollector.app.ui.common.StopRecordingConfirmation.show(
                                activity, "home", expectedOwnerId = state.stopSessionId)
                        }, onMenu = {}, onNtrip = {}, onUsbPermission = {},
                        onMockGps = {}, onWorkflow = {}, onSettingsSet = {}, onDevice = {}, onInitProfiles = {},
                        onUpload = {}, onStorage = {}, onSessions = {})
                }
            }
            assertTrue("An unverified stream is not recording in Home", !state.isRecording)
            assertEquals(owner, state.stopSessionId)
            val stop = compose.onNodeWithTag("home-primary-action")
            compose.onNodeWithText("Stop").assertIsDisplayed()
            stop.assertIsEnabled().performClick()
            compose.runOnIdle {
                assertEquals(owner, authority.pending()?.ownerId)
                val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                dialog.getButton(android.app.AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            compose.waitForIdle()
            assertEquals(null, authority.pending())
            assertEquals(null, org.robolectric.Shadows.shadowOf(activity).nextStartedService)
            stop.performClick()
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
                .idleFor(java.time.Duration.ofSeconds(2))
            compose.runOnIdle {
                val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog()
                val confirm = dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE)
                assertTrue(confirm.isEnabled)
                confirm.performClick()
            }
            val request = requireNotNull(authority.pending())
            val submitted = requireNotNull(org.robolectric.Shadows.shadowOf(activity).nextStartedService)
            val expected = RecordingForegroundService.confirmedStopIntent(activity, request.requestId)
            assertEquals(expected.action, submitted.action)
            assertEquals(expected.extras?.keySet(), submitted.extras?.keySet())
            expected.extras?.keySet()?.forEach { assertEquals(expected.getStringExtra(it), submitted.getStringExtra(it)) }
            assertEquals(owner, request.ownerId)
        } finally {
            compose.runOnIdle { org.rtkcollector.app.ui.common.StopRecordingConfirmation.dismissForNavigation(activity) }
            authority.retire(owner)
        }
    }

    @Test fun onlyDebugAddsItsAdvisoryWhileRealFailuresRemainVisible() {
        val level = mutableStateOf(DiagnosticLevel.VERBOSE)
        val recording = mutableStateOf(false)
        val error = "Receiver stream failed"
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
            .copy(lastError = error, errorCategory = "USB", errorSeverity = "FATAL")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-debug-level", 360, 780, dark = false, fontScale = 1f) {
            HomeDashboard(state = state.copy(isRecording = recording.value), loggingAdvisory = level.value.advisory,
                onPrimaryAction = {}, onMenu = {}, onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {},
                onSettingsSet = {}, onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        for (running in listOf(false, true)) {
            compose.runOnIdle { recording.value = running }
            for (selection in DiagnosticLevel.entries) {
                compose.runOnIdle { level.value = selection }
                compose.onNodeWithText(error).assertIsDisplayed()
                val advisory = compose.onNodeWithText("Debug logging enabled")
                if (selection == DiagnosticLevel.DEBUG) advisory.assertIsDisplayed() else advisory.assertDoesNotExist()
            }
        }
    }

    @Test fun rc23_360x640_light_10() = captureRc23(360, 640, false, 1f)
    @Test fun rc23_360x640_light_15() = captureRc23(360, 640, false, 1.5f)
    @Test fun rc23_360x640_dark_10() = captureRc23(360, 640, true, 1f)
    @Test fun rc23_360x640_dark_15() = captureRc23(360, 640, true, 1.5f)
    @Test fun rc23_360x780_light_10() = captureRc23(360, 780, false, 1f)
    @Test fun rc23_360x780_light_15() = captureRc23(360, 780, false, 1.5f)
    @Test fun rc23_360x780_dark_10() = captureRc23(360, 780, true, 1f)
    @Test fun rc23_360x780_dark_15() = captureRc23(360, 780, true, 1.5f)
    @Test fun rc23_780x360_light_10() = captureRc23(780, 360, false, 1f)
    @Test fun rc23_780x360_light_15() = captureRc23(780, 360, false, 1.5f)
    @Test fun rc23_780x360_dark_10() = captureRc23(780, 360, true, 1f)
    @Test fun rc23_780x360_dark_15() = captureRc23(780, 360, true, 1.5f)
    @Test fun rc23_800x1280_light_10() = captureRc23(800, 1280, false, 1f)
    @Test fun rc23_800x1280_light_15() = captureRc23(800, 1280, false, 1.5f)
    @Test fun rc23_800x1280_dark_10() = captureRc23(800, 1280, true, 1f)
    @Test fun rc23_800x1280_dark_15() = captureRc23(800, 1280, true, 1.5f)
    @Test fun rc23_320x640_light_10() = captureRc23(320, 640, false, 1f)
    @Test fun rc23_320x640_light_15() = captureRc23(320, 640, false, 1.5f)
    @Test fun rc23_320x640_dark_10() = captureRc23(320, 640, true, 1f)
    @Test fun rc23_320x640_dark_15() = captureRc23(320, 640, true, 1.5f)

    private fun captureRc23(width: Int, height: Int, dark: Boolean, fontScale: Float) {
        val source = System.getenv("SOURCE_SHA")?.takeIf { it.isNotBlank() }
            ?: ProcessBuilder("git", "rev-parse", "HEAD").redirectErrorStream(true).start().let { process ->
                val value = process.inputStream.bufferedReader().readText().trim()
                check(process.waitFor() == 0) { "Cannot obtain candidate SHA: $value" }
                value
            }
        require(source.matches(Regex("[0-9a-f]{40}"))) { "Expected a full candidate SHA" }
        val viewport = "${width}x${height}-${if (dark) "dark" else "light"}-${if (fontScale == 1f) "1.0" else "1.5"}"
        val dir = File("build/reports/alarm-visual/rc23/$viewport").also { check(it.mkdirs() || it.isDirectory) }
        val variant = mutableStateOf("empty")
        val rows = mutableStateOf(emptyList<DashboardWarning>())
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        fun warning(id: String, title: String, detail: String, icon: WarningIcon, ack: Boolean = false, pinned: Boolean = false) =
            DashboardWarning(WarningKey(1, id, 1), title, detail, pinned = pinned,
                actions = if (ack) listOf(WarningAction.Ack, WarningAction.Hide) else listOf(WarningAction.Hide), icon = icon)
        val examples = listOf(
            warning("debug", "Debug logging is enabled.", "Extra storage and processing in use.", WarningIcon.DEBUG),
            warning("battery", "Battery optimisation may interrupt long GNSS recordings.", "", WarningIcon.BATTERY),
            warning("data", "NTRIP corrections lost", "Reconnecting to EXAMPLE", WarningIcon.FIRMWARE, ack = true),
        )
        val gallery = listOf("unplug" to WarningIcon.USB, "map-pin-off" to WarningIcon.POSITION,
            "radio-tower" to WarningIcon.FIRMWARE, "battery-warning" to WarningIcon.BATTERY,
            "moon" to WarningIcon.DND, "file-text" to WarningIcon.DEBUG,
            "triangle-alert" to WarningIcon.GENERIC, "bell-off" to WarningIcon.MUTED,
            "satellite-dish" to WarningIcon.RTKLIB, "sliders-horizontal" to WarningIcon.CONFIGURATION,
            "download" to WarningIcon.DOWNLOAD, "upload" to WarningIcon.UPLOAD, "storage" to WarningIcon.STORAGE)
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("rc23-home", width, height, dark, fontScale) {
            key(variant.value) {
                if (variant.value == "reset") {
                    Box(Modifier.fillMaxSize().padding(24.dp)) {
                        org.rtkcollector.app.ui.profiles.ResetLocalOverridesButton("Factory setup", {},
                            modifier = Modifier.testTag("rc23-reset"),
                            glyphModifier = Modifier.testTag("rc23-reset-glyph"))
                    }
                } else if (variant.value == "icon-gallery") {
                    Column(Modifier.fillMaxSize().padding(16.dp)) {
                        gallery.chunked(3).forEach { group ->
                            Row(Modifier.fillMaxWidth()) {
                                group.forEach { (name, icon) ->
                                    Column(Modifier.weight(1f).padding(bottom = 12.dp)) {
                                        Icon(painterResource(icon.drawableRes), null, Modifier.size(18.dp).testTag("rc23-icon-$name"))
                                        Text(name)
                                    }
                                }
                            }
                        }
                    }
                } else {
                    HomeDashboard(state = state, externalWarnings = rows.value, onPrimaryAction = {}, onMenu = {},
                        onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                        onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
                }
            }
        }.recycle()
        fun box(rect: Rect, origin: Rect) = JSONObject().put("x", (rect.left - origin.left).toDouble())
            .put("y", (rect.top - origin.top).toDouble()).put("w", rect.width.toDouble()).put("h", rect.height.toDouble())
        fun tag(name: String) = compose.onAllNodesWithTag(name, useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        fun description(name: String) = compose.onAllNodesWithContentDescription(name, useUnmergedTree = true)
            .fetchSemanticsNodes().firstOrNull()?.boundsInRoot
        fun emit(name: String, current: List<DashboardWarning>, open: Int, minimized: Int, unread: Int = 0) {
            val origin = requireNotNull(tag("rc23-home"))
            fun value(rect: Rect?) = rect?.let { box(it, origin) } ?: JSONObject.NULL
            val hideAll = description("Minimize $open warning${if (open == 1) "" else "s"}")
            val restore = description("Restore $minimized warning${if (minimized == 1) "" else "s"}")
            val unreadBounds = description("$unread new warnings. Show latest")
            if (open > 0) checkNotNull(hideAll) { "$name missing minimize count $open" }
            if (minimized > 0) checkNotNull(restore) { "$name missing restore count $minimized" }
            if (unread > 0) checkNotNull(unreadBounds) { "$name missing unread count $unread" }
            val minimizeBell = tag("warning-minimize-bell")
            val minimizeChevron = tag("warning-minimize-chevron")
            val restoreBell = tag("warning-restore-bell")
            val restoreChevron = tag("warning-restore-chevron")
            check((minimizeChevron != null) == (open > 0)) { "$name Minimize chevron visibility differs" }
            check((minimizeBell != null) == (open > 0 && minimized == 0)) { "$name Minimize bell visibility differs" }
            check((restoreChevron != null) == (minimized > 0)) { "$name Restore chevron visibility differs" }
            check((restoreBell != null) == (minimized > 0)) { "$name Restore bell visibility differs" }
            val rowData = JSONArray()
            val iconData = JSONArray()
            if (name == "icon-gallery") gallery.forEach { (icon, _) ->
                iconData.put(JSONObject().put("key", icon).put("bounds", value(tag("rc23-icon-$icon"))))
            }
            current.forEach { row ->
                val bounds = tag("warning-row-${row.key.source}") ?: return@forEach
                rowData.put(JSONObject().put("key", row.key.source).put("bounds", value(bounds))
                    .put("ack", value(description("Acknowledge ${row.title}")))
                    .put("face", value(tag("warning-close-face-${row.key.source}")))
                    .put("glyph", value(tag("warning-close-glyph-${row.key.source}")))
                    .put("close", value(description(if (row.pinned) "Collapse details for ${row.title}" else "Hide ${row.title}"))))
            }
            val info = JSONObject().put("screen", box(origin, origin)).put("footer", value(tag("home-bottom-controls")))
                .put("overlay", value(tag("warning-overlay"))).put("panel", value(tag("warning-panel")))
                .put("hideAll", value(hideAll)).put("restore", value(restore)).put("unread", value(unreadBounds))
                .put("hideAllBell", value(minimizeBell)).put("hideAllChevron", value(minimizeChevron))
                .put("restoreBell", value(restoreBell)).put("restoreChevron", value(restoreChevron))
                .put("reset", value(tag("rc23-reset"))).put("resetGlyph", value(tag("rc23-reset-glyph")))
                .put("openCount", if (open > 0) open.toString() else JSONObject.NULL)
                .put("minimizedCount", if (minimized > 0) minimized.toString() else JSONObject.NULL)
                .put("rows", rowData).put("icons", iconData).put("source_sha", source)
                .put("original_reference_sha256", "08565af0080532d73dcdd554cbeb1ef397aa604b17d2d040dfbd3d966e72f435")
                .put("reference_sha256", "a4cccf31ec61a1647f084be262de424b61873788280831d416f641fc5d2c6f31")
                .put("viewport", viewport).put("state", name).put("theme", if (dark) "dark" else "light")
                .put("font_scale", fontScale.toDouble()).put("width", width).put("height", height)
            val bitmap = fixture.draw("rc23-home")
            try { File(dir, "$name.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            File(dir, "$name.json").writeText(info.toString(2) + "\n")
        }
        emit("empty", emptyList(), 0, 0)
        compose.runOnIdle { variant.value = "shown"; rows.value = examples }
        emit("shown", examples, 3, 0)
        compose.onNodeWithTag("warning-list").performScrollToIndex(0)
        compose.onNodeWithContentDescription("Hide Debug logging is enabled.").performClick()
        emit("mixed", examples, 2, 1)
        compose.onNodeWithContentDescription("Minimize 2 warnings").performClick()
        emit("minimized", examples, 0, 3)
        val pinned = listOf(warning("pinned", "Raw recording disabled", "Only solutions are being saved.", WarningIcon.RECORDING, pinned = true))
        compose.runOnIdle { variant.value = "pinned"; rows.value = pinned }
        compose.onNodeWithContentDescription("Collapse details for Raw recording disabled").performClick()
        emit("pinned", pinned, 0, 1)
        val history = listOf(
            examples[2], examples[1],
            warning("fixlost", "Position lost", "Waiting for a valid receiver fix", WarningIcon.POSITION, ack = true),
            warning("quiet", "Do Not Disturb is on.", "Audible alarms may not be heard.", WarningIcon.DND),
            warning("disconnect", "Receiver connection lost", "USB reconnect in progress", WarningIcon.USB, ack = true),
            warning("capacity", "Low storage space", "Recording continues. Check free space.", WarningIcon.GENERIC),
        )
        compose.runOnIdle { variant.value = "unread"; rows.value = history }
        compose.onNodeWithTag("warning-list").performScrollToIndex(0)
        compose.runOnIdle { rows.value = history + examples[0] }
        emit("unread", history + examples[0], 7, 0, 1)
        compose.runOnIdle { variant.value = "icon-gallery"; rows.value = emptyList() }
        emit("icon-gallery", emptyList(), 0, 0)
        compose.runOnIdle { variant.value = "reset" }
        requireNotNull(tag("rc23-reset"))
        emit("reset", emptyList(), 0, 0)
    }

    @Test fun mixedBellActionsAndAnchor() {
        val rows = (1..3).map { DashboardWarning(WarningKey(1, "alarm-$it", 1),
            "Failure $it", "Waiting for recovery", actions = listOf(WarningAction.Ack, WarningAction.Hide)) }
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        var actions = 0
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("mixed-bell", 360, 640, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, externalWarnings = rows, onExternalWarningAction = { _, _ -> actions++ },
                onPrimaryAction = { actions++ }, onMenu = {}, onNtrip = {}, onUsbPermission = { actions++ },
                onMockGps = {}, onWorkflow = {}, onSettingsSet = {}, onDevice = {}, onInitProfiles = {},
                onUpload = {}, onStorage = {}, onSessions = {})
        }
        val dashboard = compose.onNodeWithTag("home-dashboard-scroll")
        dashboard.performTouchInput { swipeUp() }
        compose.waitForIdle()
        fun offset() = dashboard.fetchSemanticsNode().config[
            androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
        val before = offset()
        assertTrue(before > 0f)
        compose.onNodeWithContentDescription("Hide Failure 3").performClick()
        val left = compose.onNodeWithContentDescription("Minimize 2 warnings")
        val right = compose.onNodeWithContentDescription("Restore 1 warning")
        assertTrue(left.fetchSemanticsNode().boundsInRoot.right <= right.fetchSemanticsNode().boundsInRoot.left)
        left.performTouchInput { click() }
        compose.onNodeWithTag("warning-panel").assertDoesNotExist()
        compose.onNodeWithContentDescription("Restore 3 warnings").performTouchInput { click() }
        compose.onNodeWithContentDescription("Minimize 3 warnings").assertIsDisplayed()
        compose.onNodeWithText("Failure 1").assertIsDisplayed()
        assertEquals(before, offset(), 1f)
        compose.runOnIdle { assertEquals(0, actions) }
    }

    @Test fun ackAndHideAreSeparateAndRecallIsAccessible() {
        val key = WarningKey(4, "receiver", 2)
        val calls = mutableListOf<Pair<WarningKey, WarningAction>>()
        var recalls = 0
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-fixture", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(listOf(DashboardWarning(key, "Receiver disconnected", "Retrying",
                    actions = listOf(WarningAction.Ack, WarningAction.Copy, WarningAction.Hide))), 1, 1, { recalls++ }, 180,
                    { id, action -> calls.add(id to action) })
        }
        compose.onNodeWithTag("warning-overlay").assertIsDisplayed()
        compose.onNodeWithText("Receiver disconnected").assertIsDisplayed()
        val copy = compose.onNodeWithContentDescription("Copy Receiver disconnected").fetchSemanticsNode().boundsInRoot
        val ack = compose.onNodeWithContentDescription("Acknowledge Receiver disconnected").fetchSemanticsNode().boundsInRoot
        val hide = compose.onNodeWithContentDescription("Hide Receiver disconnected").fetchSemanticsNode().boundsInRoot
        assertTrue(copy.right <= ack.left && ack.right <= hide.left)
        compose.onNodeWithContentDescription("Acknowledge Receiver disconnected").performClick()
        compose.onNodeWithContentDescription("Hide Receiver disconnected").performClick()
        compose.onNodeWithContentDescription("1 active warnings, 1 hidden. Restore hidden warnings").performClick()
        compose.runOnIdle {
            assertEquals(listOf(key to WarningAction.Ack, key to WarningAction.Hide), calls)
            assertEquals(1, recalls)
        }
    }

    @Test fun pinnedCollapsedWarningRetainsItsName() {
        val rows = mutableStateOf(listOf(DashboardWarning(WarningKey(2, "storage", 1), "Not saving",
            "Storage unavailable", pinned = true, actions = listOf(WarningAction.Hide), detailsExpanded = false)))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("pinned-warning", 320, 220, dark = true, fontScale = 1.5f) {
            DashboardWarningOverlay(rows.value, 1, 0, {}, 160, { _, _ -> })
        }
        compose.onNodeWithText("Not saving").assertIsDisplayed()
        compose.onNodeWithText("Storage unavailable").assertDoesNotExist()
    }

    @Test fun historyAnchorRemainsStableWhenNewWarningArrives() {
        fun warning(index: Int) = DashboardWarning(WarningKey(1, "test", index.toLong()), "Warning $index",
            actions = listOf(WarningAction.Hide))
        val rows = mutableStateOf((1..10).map(::warning))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-history", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(rows.value, rows.value.size, 0, {}, 170, { _, _ -> })
        }
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        val before = compose.onNodeWithText("Warning 3").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { rows.value = rows.value + warning(11) }
        val after = compose.onNodeWithText("Warning 3").fetchSemanticsNode().boundsInRoot.top
        assertEquals(before, after, 1f)
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
    }

    @Test fun draggingWarningsDoesNotActivateUnderlyingDashboard() {
        var underlyingClicks = 0
        var viewport: DashboardWarningViewportMetrics? = null
        val rows = (1..10).map { DashboardWarning(WarningKey(1, "drag", it.toLong()), "Warning $it",
            actions = listOf(WarningAction.Hide)) }
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-drag", 360, 240, false, 1f) {
            Box(Modifier.fillMaxSize().testTag("warning-underlay").clickable { underlyingClicks++ }) {
                DashboardWarningOverlay(rows, rows.size, 0, {}, 170, { _, _ -> }, onMetrics = { viewport = it })
            }
        }
        // The clickable dashboard ancestor merges the list's tag in the default semantics tree.
        val list = compose.onNodeWithTag("warning-list", useUnmergedTree = true)
        list.performScrollToIndex(0)
        val before = compose.runOnIdle { requireNotNull(viewport) }
        assertEquals(rows.first().key, before.firstVisibleKey)
        list.performTouchInput { swipeUp() }
        compose.runOnIdle {
            val after = requireNotNull(viewport)
            assertTrue("The swipe must advance the warning list", after.firstVisibleKey != before.firstVisibleKey ||
                after.firstVisibleOffsetPx < before.firstVisibleOffsetPx)
            assertEquals(0, underlyingClicks)
        }
        // The area below the warnings still receives dashboard taps.
        compose.onNodeWithTag("warning-underlay").performTouchInput { click(bottomCenter) }
        compose.runOnIdle { assertEquals(1, underlyingClicks) }
    }

    @Test fun showLatestDoesNotConsumeWarningsArrivingDuringItsAnimation() {
        fun warning(index: Int) = DashboardWarning(WarningKey(1, "jump", index.toLong()), "Warning $index",
            actions = listOf(WarningAction.Hide))
        val rows = mutableStateOf((1..10).map(::warning))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-jump", 360, 240, dark = false, fontScale = 1f) {
            DashboardWarningOverlay(rows.value, rows.value.size, 0, {}, 170, { _, _ -> })
        }
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        compose.runOnIdle { rows.value = rows.value + warning(11) }
        val latest = compose.onNodeWithContentDescription("1 new warnings. Show latest")
        latest.assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            latest.performClick()
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { rows.value = rows.value + (12..30).map(::warning) }
            compose.mainClock.advanceTimeByFrame()
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.onNodeWithText("Warning 11").assertIsDisplayed()
        compose.onNodeWithContentDescription("19 new warnings. Show latest").performClick()
        compose.onNodeWithText("Warning 30").assertIsDisplayed()
        compose.onNodeWithContentDescription("19 new warnings. Show latest").assertDoesNotExist()
    }

    @Test fun homeControlsRemainFixedWhenWarningAppears() {
        val warning = mutableStateOf<String?>(null)
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-home", 360, 780, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, usbCompatibilityWarning = warning.value, onPrimaryAction = {}, onMenu = {},
                onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        val menu = compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot
        val controls = compose.onNodeWithTag("home-bottom-controls").fetchSemanticsNode().boundsInRoot
        val primary = compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { warning.value = "Receiver needs attention" }
        assertEquals(menu, compose.onNodeWithTag("home-menu").fetchSemanticsNode().boundsInRoot)
        assertEquals(controls, compose.onNodeWithTag("home-bottom-controls").fetchSemanticsNode().boundsInRoot)
        assertEquals(primary, compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithContentDescription("Minimize 1 warning").assertIsDisplayed()
        val overlay = compose.onNodeWithTag("warning-overlay").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(overlay.bottom <= controls.top)
    }

    @Test fun footerDoesNotKeepAnUnreadRecallActionAfterWarningsClear() {
        fun warning(index: Int) = DashboardWarning(WarningKey(1, "history", index.toLong()), "History $index",
            actions = listOf(WarningAction.Hide))
        val rows = mutableStateOf((1..10).map(::warning))
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-footer-clear", 360, 780, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, externalWarnings = rows.value, onPrimaryAction = {}, onMenu = {},
                onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        val primary = compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithText("History 10").assertIsDisplayed()
        compose.onNodeWithContentDescription("Hide History 10").performClick()
        compose.onNodeWithContentDescription("Restore 1 warning").assertIsDisplayed()
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        val historyTop = compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle { rows.value = rows.value.dropLast(1) }
        compose.onNodeWithContentDescription("Minimize 9 warnings").assertIsDisplayed()
        assertEquals(historyTop, compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.runOnIdle { rows.value = rows.value + warning(11) }
        assertEquals(historyTop, compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
        compose.runOnIdle { rows.value = rows.value.dropLast(1) + (12..14).map(::warning) }
        assertEquals(historyTop, compose.onNodeWithText("History 3").fetchSemanticsNode().boundsInRoot.top, 1f)
        compose.onNodeWithContentDescription("3 new warnings. Show latest").performClick()
        compose.onNodeWithText("History 14").assertIsDisplayed()
        compose.runOnIdle { rows.value = rows.value.dropLast(1) + (15..17).map(::warning) }
        compose.onNodeWithText("History 17").assertIsDisplayed()
        compose.onNodeWithContentDescription("3 new warnings. Show latest").assertDoesNotExist()
        compose.onNodeWithTag("warning-list").performScrollToIndex(2)
        compose.runOnIdle { rows.value = rows.value + warning(18) }
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
        compose.runOnIdle { rows.value = rows.value.dropLast(1) }
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertDoesNotExist()
        compose.runOnIdle { rows.value = rows.value + warning(19) }
        compose.onNodeWithContentDescription("1 new warnings. Show latest").assertIsDisplayed()
        compose.runOnIdle { rows.value = emptyList() }
        compose.onNodeWithTag("warning-recall").assertDoesNotExist()
        compose.onNodeWithTag("warning-overlay").assertDoesNotExist()
        assertEquals(primary, compose.onNodeWithTag("home-primary-action").fetchSemanticsNode().boundsInRoot)
    }

    @Test fun phoneLightGeometry() = captureGeometry(320, 640, false, 1f)
    @Test fun phoneDarkLargeGeometry() = captureGeometry(360, 780, true, 1.5f)
    @Test fun landscapeLightGeometry() = captureGeometry(780, 360, false, 1f)
    @Test fun tabletDarkLargeGeometry() = captureGeometry(800, 1280, true, 1.5f)

    @Test fun referenceCompact() = captureHome("compact-portrait", 360, 640)
    @Test fun referencePhone() = captureHome("p30-portrait", 360, 780)
    @Test fun referenceLandscape() = captureHome("p30-landscape", 780, 360)
    @Test fun referenceTablet() = captureHome("tablet-portrait", 800, 1280)

    private fun captureHome(name: String, width: Int, height: Int) {
        val rows = mutableStateOf(emptyList<DashboardWarning>())
        val state = DashboardState.planned(workflow = "Rover", mountpoint = "Base", initProfile = "Receiver", storage = "Private")
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("warning-reference-home", width, height, dark = false, fontScale = 1f) {
            HomeDashboard(state = state, externalWarnings = rows.value, onExternalWarningAction = { warning, action ->
                if (action == WarningAction.Ack) rows.value = rows.value.map {
                    if (it.key == warning.key) it.copy(detail = "Acknowledged", actions = it.actions - WarningAction.Ack) else it
                }
            }, onPrimaryAction = {}, onMenu = {},
                onNtrip = {}, onUsbPermission = {}, onMockGps = {}, onWorkflow = {}, onSettingsSet = {},
                onDevice = {}, onInitProfiles = {}, onUpload = {}, onStorage = {}, onSessions = {})
        }
        fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot
        fun rect(r: Rect) = JSONObject().put("x", r.left.toDouble()).put("y", r.top.toDouble())
            .put("w", r.width.toDouble()).put("h", r.height.toDouble())
        val menu = bounds("home-menu")
        val footer = bounds("home-bottom-controls")
        val primary = bounds("home-primary-action")
        compose.runOnIdle {
            rows.value = (1..5).map { DashboardWarning(WarningKey(1, "alarm-$it", 1), "Warning $it",
                "Recording continues", actions = listOf(WarningAction.Ack, WarningAction.Hide)) }
        }
        val overlay = bounds("warning-panel")
        val row = bounds("warning-row-alarm-5")
        val recall = bounds("warning-recall")
        assertEquals(menu, bounds("home-menu"))
        assertEquals(footer, bounds("home-bottom-controls"))
        assertEquals(primary, bounds("home-primary-action"))
        assertTrue(recall.top >= footer.top && recall.bottom <= footer.bottom)
        val ack = compose.onNodeWithContentDescription("Acknowledge Warning 5").fetchSemanticsNode().boundsInRoot
        val hide = compose.onNodeWithContentDescription("Hide Warning 5").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(ack.right <= hide.left + 1)
        org.junit.Assert.assertTrue(overlay.bottom <= footer.top)
        val dir = File("build/reports/alarm-visual").also { it.mkdirs() }
        val burst = fixture.draw("warning-reference-home")
        val sample = mutableSetOf<Int>()
        for (x in 0 until burst.width step 20) for (y in 0 until burst.height step 20) sample.add(burst.getPixel(x, y))
        org.junit.Assert.assertTrue("blank native capture", sample.size > 2)
        File(dir, "native-$name.png").outputStream().use {
            org.junit.Assert.assertTrue(burst.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        compose.onNodeWithContentDescription("Acknowledge Warning 5").performClick()
        compose.onNodeWithContentDescription("Acknowledge Warning 5").assertDoesNotExist()
        compose.onNodeWithContentDescription("Hide Warning 5").performClick()
        compose.onNodeWithText("Warning 5").assertDoesNotExist()
        compose.onNodeWithContentDescription("Restore 1 warning").performClick()
        compose.onNodeWithText("Warning 5").assertIsDisplayed()
        compose.onNodeWithContentDescription("Minimize 5 warnings").assertIsDisplayed()
        compose.onNodeWithContentDescription("Acknowledge Warning 5").assertDoesNotExist()
        assertEquals(menu, bounds("home-menu"))
        assertEquals(footer, bounds("home-bottom-controls"))
        assertTrue(bounds("warning-overlay").bottom <= footer.top)
        File(dir, "native-recalled-$name.png").outputStream().use {
            org.junit.Assert.assertTrue(fixture.draw("warning-reference-home").compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        File(dir, "native-$name.json").writeText(JSONObject().put("width", width).put("height", height)
            .put("menuBefore", rect(menu)).put("menuAfter", rect(bounds("home-menu")))
            .put("footerBefore", rect(footer)).put("footerAfter", rect(bounds("home-bottom-controls")))
            .put("panel", rect(overlay)).put("row", rect(row)).put("recall", rect(recall))
            .put("primaryBefore", rect(primary)).put("primaryAfter", rect(bounds("home-primary-action")))
            .put("ack", rect(ack)).put("hide", rect(hide)).toString())
    }

    private fun captureGeometry(width: Int, height: Int, dark: Boolean, fontScale: Float) {
        val rows = (1..5).map { DashboardWarning(WarningKey(1, "geometry", it.toLong()),
            "Warning $it", "Recording continues", actions = listOf(WarningAction.Ack, WarningAction.Hide)) }
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("warning-geometry", width, height, dark, fontScale) {
            DashboardWarningOverlay(rows, rows.size, 0, {}, height / 5, { _, _ -> })
        }
        val bounds = compose.onNodeWithTag("warning-overlay").fetchSemanticsNode().boundsInRoot
        org.junit.Assert.assertTrue(bounds.height <= height / 5f + 1f)
        val dir = File("build/reports/alarm-visual").also { it.mkdirs() }
        File(dir, "warning-$width-$height-${if (dark) "dark" else "light"}.png").outputStream().use {
            org.junit.Assert.assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
