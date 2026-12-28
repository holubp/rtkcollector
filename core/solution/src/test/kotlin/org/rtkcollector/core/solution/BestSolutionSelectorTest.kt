package org.rtkcollector.core.solution

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BestSolutionSelectorTest {
    @Test
    fun `selects higher quality fresh candidate`() {
        val now = 10_000L
        val single = candidate("single", FixClass.SINGLE, updatedAtMillis = now - 500)
        val rtkFloat = candidate("float", FixClass.RTK_FLOAT, updatedAtMillis = now - 900)

        val selected = BestSolutionSelector.select(listOf(single, rtkFloat), nowMillis = now)

        assertEquals("float", selected?.sourceId)
        assertEquals(FixClass.RTK_FLOAT, selected?.fixClass)
    }

    @Test
    fun `drops stale candidates`() {
        val now = 10_000L
        val stale = candidate("old", FixClass.RTK_FIXED, updatedAtMillis = now - 6_000)

        val selected = BestSolutionSelector.select(listOf(stale), nowMillis = now)

        assertNull(selected)
    }

    @Test
    fun `uses better accuracy when quality is tied`() {
        val now = 10_000L
        val coarse = candidate("coarse", FixClass.DGPS, updatedAtMillis = now - 100, horizontalAccuracyM = 2.0)
        val precise = candidate("precise", FixClass.DGPS, updatedAtMillis = now - 300, horizontalAccuracyM = 0.4)

        val selected = BestSolutionSelector.select(listOf(coarse, precise), nowMillis = now)

        assertEquals("precise", selected?.sourceId)
    }

    @Test
    fun `ppp converging does not outrank dgps`() {
        val now = 10_000L
        val dgps = candidate("dgps", FixClass.DGPS, updatedAtMillis = now - 500)
        val pppConverging = candidate("ppp", FixClass.PPP_CONVERGING, updatedAtMillis = now - 100)

        val selected = BestSolutionSelector.select(listOf(dgps, pppConverging), nowMillis = now)

        assertEquals("dgps", selected?.sourceId)
    }

    @Test
    fun `ignores candidate dated in the future`() {
        val now = 10_000L
        val future = candidate("future", FixClass.RTK_FIXED, updatedAtMillis = now + 1_000)

        val selected = BestSolutionSelector.select(listOf(future), nowMillis = now)

        assertNull(selected)
    }

    @Test
    fun `prefers more recent candidate when rank and accuracy tie`() {
        val now = 10_000L
        val older = candidate(
            "older",
            FixClass.SINGLE,
            updatedAtMillis = now - 1_500,
            horizontalAccuracyM = 1.0,
        )
        val newer = candidate(
            "newer",
            FixClass.SINGLE,
            updatedAtMillis = now - 500,
            horizontalAccuracyM = 1.0,
        )

        val selected = BestSolutionSelector.select(listOf(older, newer), nowMillis = now)

        assertEquals("newer", selected?.sourceId)
    }

    @Test
    fun `respects custom maxAgeMillis`() {
        val now = 10_000L
        val recent = candidate("recent", FixClass.RTK_FIXED, updatedAtMillis = now - 3_000)

        val selectedDefault = BestSolutionSelector.select(listOf(recent), nowMillis = now)
        val selectedTight = BestSolutionSelector.select(listOf(recent), nowMillis = now, maxAgeMillis = 1_000)

        assertEquals("recent", selectedDefault?.sourceId)
        assertNull(selectedTight)
    }

    @Test
    fun `snapshot freshness can be evaluated against caller max age`() {
        val selected = BestSolutionSelector.select(
            candidates = listOf(candidate("recent", FixClass.SINGLE, updatedAtMillis = 7_000L)),
            nowMillis = 10_000L,
            maxAgeMillis = 4_000L,
        )

        assertEquals(true, selected?.isFreshFor(maxAgeMillis = 4_000L))
        assertEquals(false, selected?.isFreshFor(maxAgeMillis = 2_000L))
    }

    @Test
    fun `sbas and dgps share rank so accuracy breaks the tie`() {
        val now = 10_000L
        val sbas = candidate(
            "sbas",
            FixClass.SBAS,
            updatedAtMillis = now - 100,
            horizontalAccuracyM = 2.0,
        )
        val dgps = candidate(
            "dgps",
            FixClass.DGPS,
            updatedAtMillis = now - 100,
            horizontalAccuracyM = 0.4,
        )

        val selected = BestSolutionSelector.select(listOf(sbas, dgps), nowMillis = now)

        assertEquals("dgps", selected?.sourceId)
    }

    @Test
    fun `manual device policy excludes rtklib candidate`() {
        val now = 10_000L
        val rtklib = candidate("rtklib", FixClass.RTK_FIXED, updatedAtMillis = now - 100, engine = SolutionEngine.RTKLIB_REALTIME)
        val device = candidate("device", FixClass.DGPS, updatedAtMillis = now - 100, engine = SolutionEngine.DEVICE_INTERNAL)

        val selected = BestSolutionSelector.select(
            candidates = listOf(rtklib, device),
            nowMillis = now,
            policy = SolutionSourcePolicy.DEVICE_INTERNAL_ONLY,
        )

        assertEquals("device", selected?.sourceId)
    }

    @Test
    fun `manual rtklib policy excludes device candidate`() {
        val now = 10_000L
        val rtklib = candidate("rtklib", FixClass.RTK_FLOAT, updatedAtMillis = now - 100, engine = SolutionEngine.RTKLIB_REALTIME)
        val device = candidate("device", FixClass.RTK_FIXED, updatedAtMillis = now - 100, engine = SolutionEngine.DEVICE_INTERNAL)

        val selected = BestSolutionSelector.select(
            candidates = listOf(rtklib, device),
            nowMillis = now,
            policy = SolutionSourcePolicy.RTKLIB_ONLY,
        )

        assertEquals("rtklib", selected?.sourceId)
    }

    @Test
    fun `preferred RTKLIB falls back to fresh receiver position until solver produces a usable fix`() {
        val now = 10_000L
        val device = candidate("device", FixClass.DGPS, now - 100)
        val solver = candidate("solver", FixClass.SINGLE, now - 100, engine = SolutionEngine.RTKLIB_REALTIME)
        fun source(candidate: SolutionCandidate) =
            BestSolutionSelector.select(listOf(device, candidate), now, policy = SolutionSourcePolicy.RTKLIB_PREFERRED)
                ?.sourceId
        assertEquals("device", source(solver.copy(fixClass = FixClass.NONE)))
        assertEquals("device", source(solver.copy(updatedAtMillis = now - 5_001)))
        assertEquals("solver", source(solver))
    }

    @Test
    fun `off policy returns no selected solution`() {
        val selected = BestSolutionSelector.select(
            candidates = listOf(candidate("device", FixClass.RTK_FIXED, updatedAtMillis = 10_000L)),
            nowMillis = 10_000L,
            policy = SolutionSourcePolicy.OFF,
        )

        assertNull(selected)
    }

    private fun candidate(
        id: String,
        fixClass: FixClass,
        updatedAtMillis: Long,
        horizontalAccuracyM: Double? = null,
        engine: SolutionEngine = SolutionEngine.DEVICE_INTERNAL,
    ): SolutionCandidate =
        SolutionCandidate(
            sourceId = id,
            receiverFamily = "test",
            engine = engine,
            fixClass = fixClass,
            updatedAtMillis = updatedAtMillis,
            latDeg = 50.0,
            lonDeg = 14.0,
            ellipsoidalHeightM = 300.0,
            mslAltitudeM = 255.0,
            horizontalAccuracyM = horizontalAccuracyM,
            verticalAccuracyM = null,
            satellitesUsed = 12,
            satellitesInView = 18,
        )
}
