package org.rtkcollector.app.ui.ntrip

import android.Manifest
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.location.Location
import android.location.LocationManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.rtkcollector.app.profile.CasterRevision
import org.rtkcollector.app.profile.NtripMountpointProfile
import org.rtkcollector.app.profile.StationKey
import org.rtkcollector.app.recording.CorrectionHandoverPhase
import org.rtkcollector.app.ui.ComposeRenderFixture
import org.rtkcollector.core.correction.SatelliteConstellation
import org.rtkcollector.core.correction.SatelliteFrequencyBand
import org.rtkcollector.core.correction.StationGga
import org.rtkcollector.core.correction.StationRow
import org.rtkcollector.core.correction.StationService
import org.json.JSONArray
import org.json.JSONObject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w480dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NtripSwitchingRenderTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun previousFineGrantDoesNotReadOrRequestAnyProviderBeforePreciseRetry() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        val manager = checkNotNull(app.getSystemService(LocationManager::class.java))
        val locations = shadowOf(manager)
        locations.setLocationEnabled(true)
        locations.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        locations.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        val accurate = Location(LocationManager.GPS_PROVIDER).apply {
            latitude = 49.46375
            longitude = 15.45125
            time = 1L
            elapsedRealtimeNanos = 1_000_000L
        }
        locations.setLastKnownLocation(LocationManager.GPS_PROVIDER, accurate)
        locations.setLastKnownLocation("fused", Location(accurate).apply { provider = "fused" })
        val samples = mutableMapOf<String, PhoneDiscoveryPosition?>()
        assertNull(AndroidPhonePositionSource(app, preciseRequested = false).listen { provider, sample ->
            samples[provider] = sample
        })
        assertTrue(samples.isEmpty())
        assertTrue(listOf(LocationManager.GPS_PROVIDER, "fused", LocationManager.NETWORK_PROVIDER)
            .all { locations.getLocationRequests(it).isEmpty() })
        checkNotNull(AndroidPhonePositionSource(app, preciseRequested = true).listen { provider, sample ->
            samples[provider] = sample
        }).use {
            assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isNotEmpty())
            assertEquals(StationCoordinates(49.46375, 15.45125), samples[LocationManager.GPS_PROVIDER]?.coordinates)
            assertEquals(false, samples[LocationManager.GPS_PROVIDER]?.approximate)
        }
        assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty())
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        checkNotNull(AndroidPhonePositionSource(app, preciseRequested = false).listen { _, _ -> }).use {
            assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isNotEmpty())
        }
    }

    @Test
    fun narrowLightViewHasSeparateSaveTarget() {
        val actions = mutableListOf<SwitchingAction>()
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("ntrip-nearby-render", 360, 720, dark = false, fontScale = 1f) {
            NtripSwitchingScreen(reference(), actions::add)
        }
        saveArtifact(bitmap, "ntrip-360-light.png")
        verifyAndWriteMetrics(360, 720, "light", bitmap)
        verifyRasterCrops(bitmap, 360, "light")
        val firstSave = compose.onNodeWithContentDescription("Save SLAP01CZE0", useUnmergedTree = true)
        firstSave.assertIsDisplayed()
        val rail = firstSave.fetchSemanticsNode().boundsInRoot
        val row = compose.onNodeWithTag("station-regional-SLAP01CZE0").fetchSemanticsNode().boundsInRoot
        assertTrue(rail.width >= 48f && rail.height >= 48f)
        assertEquals(55f, rail.width, 1f)
        assertEquals(row.right, rail.right, 1f)
        firstSave.performClick()
        compose.runOnIdle {
            assertEquals(1, actions.filterIsInstance<SwitchingAction.Save>().size)
            assertEquals(0, actions.filterIsInstance<SwitchingAction.Confirm>().size)
            assertEquals(0, actions.filterIsInstance<SwitchingAction.Details>().size)
        }
    }

    @Test
    fun allCastersShortcutLocksCurrentAndLetsOperatorToggleMirror() {
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val state = mutableStateOf(reference().copy(casterOptions = listOf(
            DiscoveryCasterOption("current", "Primary network", included = true, current = true),
            DiscoveryCasterOption("mirror", "Regional mirror", included = true, current = false),
        )))
        val changes = mutableListOf<SwitchingAction.IncludeCaster>()
        fixture.capture("ntrip-caster-options", 360, 800, dark = false, fontScale = 1f) {
            NtripSwitchingScreen(state.value) { action ->
                when (action) {
                    is SwitchingAction.OpenCasterOptions -> state.value = state.value.copy(casterOptionsOpen = action.open)
                    is SwitchingAction.IncludeCaster -> changes += action
                    else -> Unit
                }
            }
        }
        compose.onNodeWithText("Casters").performClick()
        compose.onNodeWithText("Primary network").assertIsNotEnabled()
        compose.onNodeWithText("Regional mirror").performClick()
        compose.runOnIdle { assertEquals(listOf(SwitchingAction.IncludeCaster("mirror", false)), changes) }
    }

    @Test
    fun allCasterFailuresRemainVisibleWithoutPosition() {
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("ntrip-no-position-failures", 360, 800, dark = false, fontScale = 1f) {
            NtripSwitchingScreen(reference().copy(position = null, scope = SwitchingScope.ALL,
                problems = listOf("Caster A: Choose a transport.", "Caster B: Caster unreachable."))) { }
        }
        compose.onNodeWithText("Caster A: Choose a transport.").assertIsDisplayed()
        compose.onNodeWithText("Caster B: Caster unreachable.").assertIsDisplayed()
    }

    @Test
    fun standardDarkViewRetainsPaletteAndFrozenRows() {
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("ntrip-nearby-render", 412, 820, dark = true, fontScale = 1f) {
            NtripSwitchingScreen(reference()) { }
        }
        saveArtifact(bitmap, "ntrip-412-dark.png")
        verifyAndWriteMetrics(412, 820, "dark", bitmap)
        verifyRasterCrops(bitmap, 412, "dark")
        compose.onNodeWithText("Physical stations (7)").assertIsDisplayed()
        compose.onNodeWithText("Rover · 1 s ago").assertIsDisplayed()
        compose.onNodeWithContentDescription("Saved CPAR00CZE0", useUnmergedTree = true).assertIsDisplayed()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue(pixels.count { it == 0xff13342b.toInt() } > 100)
        assertTrue(pixels.count { it == 0xff203f66.toInt() } > 50)
    }

    @Test
    fun narrowDarkViewMatchesReferenceAnchors() = captureAndCheck(360, 720, dark = true)

    @Test
    fun standardLightViewMatchesReferenceAnchors() = captureAndCheck(412, 820, dark = false)

    @Test
    @Config(qualifiers = "w360dp-h720dp-mdpi")
    fun detailsKeepSaveDismissAndConfirmIndependent() {
        val initial = reference()
        val ui = mutableStateOf(initial)
        val actions = mutableListOf<SwitchingAction>()
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("ntrip-nearby-render", 360, 720, dark = false, fontScale = 1f) {
            NtripSwitchingScreen(ui.value) { action ->
                actions.add(action)
                when (action) {
                    is SwitchingAction.Details -> ui.value = ui.value.copy(details = action.row)
                    SwitchingAction.Dismiss -> ui.value = ui.value.copy(details = null)
                    else -> Unit
                }
            }
        }
        val row = initial.ranked[1]
        compose.onNodeWithText(row.key.mountpoint, substring = false).performClick()
        compose.onNodeWithText("69.9 km closer than CPAR00CZE0").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close details").assertIsDisplayed()
        compose.onNodeWithText("Bands: Not reported").assertIsDisplayed()
        val inSheet = hasAnyAncestor(hasTestTag("ntrip-source-details"))
        for ((label, value) in listOf("Corrections" to "RTCM 3.3", "GNSS" to "GPS, GAL, GLO")) {
            val labelBounds = compose.onNode(hasText(label) and inSheet).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            val valueBounds = compose.onNode(hasText(value) and inSheet).assertIsDisplayed()
                .fetchSemanticsNode().boundsInRoot
            assertTrue(valueBounds.left > labelBounds.left)
            assertEquals(labelBounds.center.y, valueBounds.center.y, 2f)
        }
        val save = compose.onNodeWithTag("ntrip-source-save").assertIsDisplayed()
        val confirm = compose.onNodeWithTag("ntrip-source-confirm").assertIsDisplayed()
        val dismiss = compose.onNodeWithTag("ntrip-source-dismiss").assertIsDisplayed()
        val confirmBounds = confirm.fetchSemanticsNode().boundsInRoot
        val dismissBounds = dismiss.fetchSemanticsNode().boundsInRoot
        assertTrue(dismissBounds.right < confirmBounds.left)
        assertTrue(confirmBounds.height >= 48f && dismissBounds.height >= 48f)
        val sheet = fixture.draw("ntrip-source-details") {
            checkNotNull(ShadowDialog.getLatestDialog()?.window) { "Station details have no dialog window." }.decorView
        }
        val pixels = IntArray(sheet.width * sheet.height)
        sheet.getPixels(pixels, 0, sheet.width, 0, 0, sheet.width, sheet.height)
        assertTrue(pixels.count { it == 0xffffffff.toInt() } > 100)
        assertTrue(pixels.count { it == 0xff1767ae.toInt() } > 100)
        saveArtifact(sheet, "ntrip-details-unsaved-360-light.png")
        verifyRasterCrops(sheet, "ntrip-details-unsaved-360-light", listOf(
            Rect(12, 12, 348, 132), // Title, distance and comparison
            Rect(12, 132, 348, 285), // Metadata and Save action
            Rect(12, 292, 348, 347), // Visually distinct Cancel and Switch
        ))
        save.performClick()
        dismiss.performClick()
        compose.runOnIdle {
            assertEquals(listOf(SwitchingAction.Details(row), SwitchingAction.Save(row), SwitchingAction.Dismiss), actions)
        }
        compose.runOnIdle { ui.value = initial.copy(recording = false, connected = false, details = row) }
        compose.onNodeWithText("Select", substring = false).assertIsDisplayed()
        compose.onNodeWithTag("ntrip-source-confirm").performClick()
        compose.runOnIdle { assertEquals(SwitchingAction.Confirm(row, null), actions.last()) }
    }

    @Test
    @Config(qualifiers = "w360dp-h820dp-mdpi")
    fun observedBandsStayInsideTheStationRowAndKeepTheirConstellationInDetails() {
        val original = reference()
        val first = original.ranked.first()
        val firstWithBands = first.copy(bands = StationBandDisplay(
            listOf(SatelliteFrequencyBand.L1, SatelliteFrequencyBand.L5, SatelliteFrequencyBand.L7),
            "Observed",
            setOf(
                SatelliteConstellation.GPS to SatelliteFrequencyBand.L1,
                SatelliteConstellation.GPS to SatelliteFrequencyBand.L5,
                SatelliteConstellation.GALILEO to SatelliteFrequencyBand.L7,
            ),
        ))
        val ui = mutableStateOf(original.copy(ranked = listOf(firstWithBands) + original.ranked.drop(1)))
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("ntrip-nearby-render", 360, 820, dark = true, fontScale = 1.5f) {
            NtripSwitchingScreen(ui.value) { action ->
                if (action is SwitchingAction.Details) ui.value = ui.value.copy(details = action.row)
            }
        }
        val label = compose.onNodeWithTag("ntrip-row-bands", useUnmergedTree = true).assertIsDisplayed()
        val bounds = label.fetchSemanticsNode().boundsInRoot
        val save = compose.onNodeWithContentDescription("Saved ${first.key.mountpoint}")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(bounds.right <= save.left)
        compose.onNodeWithText(first.key.mountpoint, substring = false).performClick()
        val inSheet = hasAnyAncestor(hasTestTag("ntrip-source-details"))
        compose.onNode(hasText("L1/L5/L7 · Observed") and inSheet).assertIsDisplayed()
        compose.onNode(hasText("GALILEO: E5b") and inSheet).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h720dp-mdpi")
    fun narrowDarkStationSheet() = captureStationSheet(360, 720, dark = true)

    @Test
    @Config(qualifiers = "w412dp-h820dp-mdpi")
    fun standardLightStationSheet() = captureStationSheet(412, 820, dark = false)

    @Test
    @Config(qualifiers = "w412dp-h820dp-mdpi")
    fun standardDarkStationSheet() = captureStationSheet(412, 820, dark = true)

    private fun captureStationSheet(width: Int, height: Int, dark: Boolean) {
        val state = mutableStateOf(reference())
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("ntrip-nearby-render", width, height, dark, fontScale = 1f) {
            NtripSwitchingScreen(state.value) { action ->
                if (action is SwitchingAction.Details) state.value = state.value.copy(details = action.row)
            }
        }
        compose.onNodeWithText("SLAP01CZE0", substring = false).performClick()
        compose.onNodeWithTag("ntrip-source-details").assertIsDisplayed()
        compose.onNodeWithTag("ntrip-source-save").assertIsDisplayed()
        compose.onNodeWithTag("ntrip-source-confirm").assertIsDisplayed()
        val bitmap = fixture.draw("ntrip-source-details") {
            checkNotNull(ShadowDialog.getLatestDialog()?.window) { "Station details have no dialog window." }.decorView
        }
        saveArtifact(bitmap, "ntrip-details-unsaved-$width-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun statusStripSeparatesPhysicalConnectionFromHandoverAndDiscovery() = captureScenarios(360, 720, dark = false)

    @Test
    fun narrowDarkStatusScenarios() = captureScenarios(360, 720, dark = true)

    @Test
    fun standardLightStatusScenarios() = captureScenarios(412, 820, dark = false)

    @Test
    fun standardDarkStatusScenarios() = captureScenarios(412, 820, dark = true)

    private fun captureScenarios(width: Int, height: Int, dark: Boolean) {
        val original = reference()
        val state = mutableStateOf(original)
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        fixture.capture("ntrip-nearby-render", width, height, dark, fontScale = 1f) {
            NtripSwitchingScreen(state.value) { action ->
                if (action is SwitchingAction.Save) {
                    val saved = action.row
                    val profile = NtripMountpointProfile(saved.key.mountpoint, saved.key.mountpoint,
                        saved.key.casterId, saved.key.mountpoint)
                    state.value = state.value.copy(ranked = state.value.ranked.map {
                        if (it.key != saved.key) it else it.copy(candidate = it.candidate.copy(saved = listOf(profile)))
                    })
                }
            }
        }
        val mode = if (dark) "dark" else "light"
        fun save(label: String) = saveArtifact(fixture.draw("ntrip-nearby-render"), "ntrip-scenario-$label-$width-$mode.png")
        fun capture(label: String, status: String, next: SwitchingState) {
            compose.runOnIdle { state.value = next }
            compose.onNodeWithText(status, substring = false).assertIsDisplayed()
            save(label)
        }
        compose.onNodeWithContentDescription("Save SLAP01CZE0", useUnmergedTree = true).performClick()
        compose.onNodeWithContentDescription("Saved SLAP01CZE0", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("RTCM active", substring = false).assertIsDisplayed()
        save("saved")
        val candidatePhases = listOf(
            CorrectionHandoverPhase.PREVIOUS to "Previous",
            CorrectionHandoverPhase.CHECKING to "Checking RTCM",
            CorrectionHandoverPhase.RESTORING to "Restoring",
            CorrectionHandoverPhase.DISCONNECTED to "Disconnected",
        )
        for ((phase, label) in candidatePhases) {
            capture(phase.name.lowercase(), label, original.copy(handoverPhase = phase,
                switching = phase != CorrectionHandoverPhase.DISCONNECTED))
            compose.onNodeWithText("RTCM active").assertDoesNotExist()
        }
        capture("restore-failed", "Previous source could not be restored.",
            original.copy(connected = false, handoverPhase = CorrectionHandoverPhase.DISCONNECTED,
                message = "Previous source could not be restored."))
        capture("idle", "Idle", original.copy(recording = false, connected = false))
        capture("no-fix", "Position unavailable", original.copy(position = null))
        capture("refresh", "EUREF · 2/3", original.copy(progress = SwitchingRefresh("EUREF", 2, 3)))
        capture("phone", "Phone (approximate) · 1 s ago",
            original.copy(fallback = true, position = original.position?.copy(fromPhone = true, approximate = true)))
    }

    private fun captureAndCheck(width: Int, height: Int, dark: Boolean) {
        val mode = if (dark) "dark" else "light"
        val fixture = ComposeRenderFixture(compose) { compose.activity.findViewById(android.R.id.content) }
        val bitmap = fixture.capture("ntrip-nearby-render", width, height, dark, fontScale = 1f) {
            NtripSwitchingScreen(reference()) { }
        }
        saveArtifact(bitmap, "ntrip-$width-$mode.png")
        verifyAndWriteMetrics(width, height, mode, bitmap)
        verifyRasterCrops(bitmap, width, mode)
    }

    private fun verifyRasterCrops(bitmap: Bitmap, width: Int, theme: String) {
        val split = width - if (width <= 395) 55 else 62
        verifyRasterCrops(bitmap, "ntrip-$width-$theme", listOf(
            Rect(0, 0, width, 107), // Header and connected strip
            Rect(0, 107, width, 222), // Caster scope and position
            Rect(0, 256, split, 405), // Station content and distance
            Rect(split, 256, width, 405), // Independent Save rail
        ))
    }

    private fun verifyRasterCrops(bitmap: Bitmap, key: String, crops: List<Rect>) {
        val name = "/rc20/$key.png"
        val baseline = checkNotNull(javaClass.getResourceAsStream(name)) { "Missing reviewed baseline $name" }
            .use { checkNotNull(BitmapFactory.decodeStream(it)) { "Invalid baseline $name" } }
        assertEquals(baseline.width, bitmap.width)
        assertEquals(baseline.height, bitmap.height)
        for (crop in crops) {
            val expected = IntArray(crop.width() * crop.height())
            val actual = IntArray(expected.size)
            for ((image, target) in listOf(baseline to expected, bitmap to actual))
                image.getPixels(target, 0, crop.width(), crop.left, crop.top, crop.width(), crop.height())
            val changed = expected.indices.count { substantiallyDifferent(expected[it], actual[it]) }
            assertTrue("$name crop $crop: $changed/${expected.size} pixels changed",
                changed * 100 <= expected.size)
        }
    }

    private fun substantiallyDifferent(a: Int, b: Int): Boolean =
        kotlin.math.abs(Color.red(a) - Color.red(b)) > 12 ||
            kotlin.math.abs(Color.green(a) - Color.green(b)) > 12 ||
            kotlin.math.abs(Color.blue(a) - Color.blue(b)) > 12 ||
            kotlin.math.abs(Color.alpha(a) - Color.alpha(b)) > 12

    private fun verifyAndWriteMetrics(width: Int, height: Int, mode: String, bitmap: Bitmap) {
        val content = compose.onNodeWithTag("ntrip-switching").fetchSemanticsNode().boundsInRoot
        val back = compose.onNodeWithContentDescription("Back").fetchSemanticsNode().boundsInRoot
        val stripColor = if (mode == "dark") 0xff13342b.toInt() else 0xffe8f5e9.toInt()
        val leftStrip = (0 until 222).filter { bitmap.getPixel(0, it) == stripColor }
        val activeLabel = compose.onNodeWithTag("ntrip-active-label").fetchSemanticsNode().boundsInRoot
        val rightStrip = (0 until 222).filter { bitmap.getPixel(bitmap.width - 1, it) == stripColor }
        assertTrue("Connected strip must fill the width", leftStrip.isNotEmpty() && leftStrip == rightStrip)
        assertEquals(leftStrip.last() - leftStrip.first() + 1, leftStrip.size)
        val rowHeight = if (width <= 395) 75.09375f else 76.71875f
        val expectedVisible = if (width <= 395) 6 else 7
        val rows = JSONArray()
        for (row in reference().ranked) {
            val bounds = compose.onAllNodesWithTag("station-${row.key.casterId}-${row.key.mountpoint}")
                .fetchSemanticsNodes().singleOrNull()?.boundsInRoot ?: continue
            val top = bounds.top - content.top
            if (top < 0f || bounds.height < rowHeight - 2f || top + bounds.height > height + 1f) continue
            rows.put(JSONObject().put("label", row.key.mountpoint).put("top", top.toDouble())
                .put("height", bounds.height.toDouble()).put("left", (bounds.left - content.left).toDouble())
                .put("width", bounds.width.toDouble()))
        }
        File("build/reports/rc20-visual/ntrip-$width-$mode.json").writeText(JSONObject()
            .put("contentWidth", width).put("contentHeight", height).put("rows", rows)
            .put("header", JSONObject().put("top", (back.top - content.top).toDouble()).put("height", back.height.toDouble()))
            .put("active", JSONObject().put("top", leftStrip.first()).put("height", leftStrip.size)
                .put("labelLeft", (activeLabel.left - content.left).toDouble())).toString())
        assertEquals(expectedVisible, rows.length())
        for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            assertEquals("top of ${row.getString("label")}", 256f + rowHeight * index, row.getDouble("top").toFloat(), 2f)
            assertEquals("height of ${row.getString("label")}", rowHeight, row.getDouble("height").toFloat(), 2f)
            assertEquals(0f, row.getDouble("left").toFloat(), 2f)
            assertEquals(width.toFloat(), row.getDouble("width").toFloat(), 2f)
        }
    }

    private fun saveArtifact(bitmap: Bitmap, name: String) {
        File("build/reports/rc20-visual", name).let { file ->
            file.parentFile?.mkdirs()
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        }
    }

    private fun reference(): SwitchingState {
        fun station(name: String, km: Double, caster: String, place: String, country: String = "CZ",
            version: String = "3.2", systems: List<String> = listOf("GPS", "GAL", "GLO", "BDS"),
            saved: Boolean = false): StationView {
            val label = when (caster) { "euref" -> "EUREF"; "regional" -> "Regional RTK"; else -> "SurveyNet" }
            val key = StationKey(caster, name)
            val profiles = if (!saved) emptyList() else listOf(NtripMountpointProfile(name, name, caster, name))
            return StationView(StationCandidate(key, label, StationRow(name, place, country, 49.0, 15.0,
                systems, StationService.PHYSICAL, StationGga.NOT_REQUIRED, true, version), profiles),
                CasterRevision(caster, 0), km, false)
        }
        val rows = listOf(
            station("TUBO00CZE0", 12.4, "euref", "Brno", saved = true),
            station("SLAP01CZE0", 22.7, "regional", "\u0160lapanice", version = "3.3", systems = listOf("GPS", "GAL", "GLO")),
            station("VYKO00CZE0", 36.2, "survey", "Vy\u0161kov"),
            station("MICO00CZE0", 45.9, "euref", "Mikulov", systems = listOf("GPS", "GLO")),
            station("ZNOJ00CZE0", 59.1, "regional", "Znojmo", systems = listOf("GPS", "GAL", "GLO"), saved = true),
            station("CPAR00CZE0", 92.6, "euref", "Pardubice", saved = true),
            station("WROC00CZE0", 206.8, "euref", "Wroc\u0142aw", country = "PL"),
        )
        fun network(name: String, caster: String, service: StationService): StationView {
            val sample = station(name, 0.0, caster, "")
            return sample.copy(km = null, candidate = sample.candidate.copy(advertised =
                checkNotNull(sample.candidate.advertised).copy(service = service, gga = StationGga.REQUIRED)))
        }
        return SwitchingState(true, rows[5].key, true,
            scope = SwitchingScope.ALL,
            position = PositionSample(StationCoordinates(49.0, 15.0), 1_000L, false, false),
            cacheLabel = "Cache · up to 6 h", ranked = rows,
            unsupported = listOf(network("VRS_RTCM3", "euref", StationService.VIRTUAL),
                network("NEAR_AUTO", "regional", StationService.NEAR)))
    }
}
