package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.rtkcollector.core.correction.Rtcm3Frame
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.app.alarms.TransferDirection

class RecordingServiceStateTest {
    @Test fun `download recovery clears only a download owned degraded error`() {
        val download = RecordingServiceState(lastError = "download", errorCategory = RecordingErrorCategory.NTRIP,
            errorSeverity = RecordingErrorSeverity.DEGRADED, errorTransferDirection = TransferDirection.DOWNLOAD,
            correctionStallError = true)
        val recovered = download.afterCorrectionsRecovered()
        assertNull(recovered.lastError)
        assertNull(recovered.errorTransferDirection)
        assertEquals(true, recovered.correctionsActive)
        for (direction in listOf(TransferDirection.UPLOAD, null)) {
            val other = download.copy(lastError = "other", errorTransferDirection = direction)
            assertEquals(other.copy(correctionsActive = true), other.afterCorrectionsRecovered())
        }
        val provisional = download.copy(correctionStallError = false)
        assertEquals(provisional.copy(correctionsActive = true), provisional.afterCorrectionsRecovered())
        val fatal = download.copy(errorSeverity = RecordingErrorSeverity.FATAL)
        assertEquals(fatal.copy(correctionsActive = true), fatal.afterCorrectionsRecovered())
    }

    @Test fun `fatal preservation and deferred finalization retain transfer ownership`() {
        val original = RecordingServiceState(lastError = "upload", errorCategory = RecordingErrorCategory.NTRIP,
            errorSeverity = RecordingErrorSeverity.FATAL, errorTransferDirection = TransferDirection.UPLOAD)
        val changed = original.copy(lastError = "download", errorSeverity = RecordingErrorSeverity.DEGRADED,
            errorTransferDirection = TransferDirection.DOWNLOAD).preservingFatalError(original)
        assertEquals(original.recordingErrorSnapshot(), changed.recordingErrorSnapshot())
        val before = original.copy(errorSeverity = RecordingErrorSeverity.DEGRADED).recordingErrorSnapshot()
        val waiting = RecordingServiceState(lifecycle = RecordingLifecycleState.STOPPING,
            lastError = "Stopping: waiting for writers to release session writers.",
            errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE, errorSeverity = RecordingErrorSeverity.DEGRADED)
        assertEquals(before, waiting.restoreErrorAfterCompletedFinalization(before).recordingErrorSnapshot())
    }
    @Test fun `only CRC valid correction frames refresh the monitor`() {
        val state = RecordingServiceState(rtcmFrames = 3, correctionInputRtcmAtMillis = 100L,
            correctionLastUpdatedAtMillis = 1_000L)
        val rejected = Rtcm3Frame(byteArrayOf(), 0, null, false)
        assertEquals(state, state.withCorrectionRtcmFrames(listOf(rejected), 200L, 2_000L))
        val recovered = state.withCorrectionRtcmFrames(listOf(rejected, rejected.copy(crcValid = true)), 200L, 2_000L)
        assertEquals(4L, recovered.rtcmFrames)
        assertEquals(200L, recovered.correctionInputRtcmAtMillis)
        assertEquals(2_000L, recovered.correctionLastUpdatedAtMillis)
    }

    @Test fun `saving failure remains visible even when receiver and corrections flow`() {
        val running = RecordingServiceState(running = true, receiverRxBytes = 512, correctionInputBytes = 1024)
        val failed = running.copy(solutionSavingFailed = true)
        assertEquals("Recording failed: no positions are being saved", recordingNotificationText(failed))
        assertEquals("Recording inactive", recordingNotificationText(failed.copy(running = false)))
    }

    @Test fun `additional cleanup error cannot downgrade fatal recording failure`() {
        val fatal = RecordingServiceState(lastError = "raw failed", errorCategory = RecordingErrorCategory.STORAGE,
            errorSeverity = RecordingErrorSeverity.FATAL)
        val additional = fatal.copy(lastError = "TX close failed", errorCategory = RecordingErrorCategory.RECEIVER_COMMAND,
            errorSeverity = RecordingErrorSeverity.DEGRADED).preservingFatalError(fatal)
        assertEquals(fatal.recordingErrorSnapshot(), additional.recordingErrorSnapshot())
    }

    @Test
    fun `completed deferred finalization clears its temporary wait status`() {
        val beforeWait = RecordingServiceState().recordingErrorSnapshot()
        val completed = RecordingServiceState(
            lifecycle = RecordingLifecycleState.STOPPING,
            lastError = "Stopping: waiting for NTRIP correction intake to release session writers.",
            errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
            errorSeverity = RecordingErrorSeverity.DEGRADED,
        ).restoreErrorAfterCompletedFinalization(beforeWait)

        assertNull(completed.lastError)
        assertEquals(RecordingErrorCategory.NONE, completed.errorCategory)
        assertEquals(RecordingErrorSeverity.NONE, completed.errorSeverity)
    }

    @Test
    fun `completed deferred finalization restores the error present before waiting`() {
        val beforeWait = RecordingServiceState(
            lastError = "NTRIP stream ended unexpectedly.",
            errorCategory = RecordingErrorCategory.NTRIP,
            errorSeverity = RecordingErrorSeverity.DEGRADED,
        ).recordingErrorSnapshot()
        val completed = RecordingServiceState(
            lifecycle = RecordingLifecycleState.STOPPING,
            lastError = "Stopping: waiting for NTRIP correction intake to release session writers.",
            errorCategory = RecordingErrorCategory.SERVICE_LIFECYCLE,
            errorSeverity = RecordingErrorSeverity.DEGRADED,
        ).restoreErrorAfterCompletedFinalization(beforeWait)

        assertEquals("NTRIP stream ended unexpectedly.", completed.lastError)
        assertEquals(RecordingErrorCategory.NTRIP, completed.errorCategory)
        assertEquals(RecordingErrorSeverity.DEGRADED, completed.errorSeverity)
    }

    @Test
    fun `completed deferred finalization does not overwrite a writer close failure`() {
        val beforeWait = RecordingServiceState().recordingErrorSnapshot()
        val failed = RecordingServiceState(
            lifecycle = RecordingLifecycleState.STOPPING,
            lastError = "Could not close receiver-rx.raw.",
            errorCategory = RecordingErrorCategory.STORAGE,
            errorSeverity = RecordingErrorSeverity.FATAL,
        ).restoreErrorAfterCompletedFinalization(beforeWait)

        assertEquals("Could not close receiver-rx.raw.", failed.lastError)
        assertEquals(RecordingErrorCategory.STORAGE, failed.errorCategory)
        assertEquals(RecordingErrorSeverity.FATAL, failed.errorSeverity)
    }

    @Test
    fun `clearBestSolutionFields removes stale position and best-solution display state`() {
        val cleared = RecordingServiceState(
            latDeg = 50.0,
            lonDeg = 14.0,
            latLon = "50.000000000, 14.000000000",
            ellipsoidalHeight = "300.000 m",
            altitude = "250.000 m",
            latError = "0.011 m",
            lonError = "0.022 m",
            selectedRtklibLatError = "0.003 m",
            selectedRtklibLonError = "0.004 m",
            baseCandidateLatDeg = 50.0,
            baseCandidateLonDeg = 14.0,
            baseCandidateEllipsoidalHeightM = 300.0,
            baseCandidateMslAltitudeM = 250.0,
            horizontalAccuracy = "1.200 m",
            verticalAccuracy = "2.400 m",
            satellites = "12 / 18",
            satellitesUsed = 12,
            satellitesInView = 18,
            bestSolutionSource = "UBX-NAV-PVT",
            bestSolutionFix = "SINGLE",
            bestSolutionAgeMs = 500L,
            mockLocationState = "PUBLISHED",
            ubloxFrequency = "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA 1/1/1/1/1/-/1 Hz",
        ).clearBestSolutionFields(
            mockLocationState = "Disabled",
            ubloxFrequency = "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz",
        )

        assertNull(cleared.latDeg)
        assertNull(cleared.lonDeg)
        assertEquals("n/a", cleared.latLon)
        assertEquals("n/a", cleared.ellipsoidalHeight)
        assertEquals("n/a", cleared.altitude)
        assertEquals("n/a", cleared.latError)
        assertEquals("n/a", cleared.lonError)
        assertNull(cleared.selectedRtklibLatError)
        assertNull(cleared.selectedRtklibLonError)
        assertNull(cleared.baseCandidateLatDeg)
        assertNull(cleared.baseCandidateLonDeg)
        assertNull(cleared.baseCandidateEllipsoidalHeightM)
        assertNull(cleared.baseCandidateMslAltitudeM)
        assertEquals("n/a", cleared.horizontalAccuracy)
        assertEquals("n/a", cleared.verticalAccuracy)
        assertEquals("n/a", cleared.satellites)
        assertNull(cleared.satellitesUsed)
        assertNull(cleared.satellitesInView)
        assertEquals("n/a", cleared.bestSolutionSource)
        assertEquals("n/a", cleared.bestSolutionFix)
        assertNull(cleared.bestSolutionAgeMs)
        assertEquals("Disabled", cleared.mockLocationState)
        assertEquals("Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz", cleared.ubloxFrequency)
    }

    @Test
    fun `best solution tick with sparse candidate does not borrow telemetry from an older fix`() {
        val previous = RecordingServiceState(
            latDeg = 50.0,
            lonDeg = 14.0,
            latLon = "50.000000000, 14.000000000",
            ellipsoidalHeight = "300.000 m",
            altitude = "250.000 m",
            horizontalAccuracy = "0.012 m",
            verticalAccuracy = "0.030 m",
            satellites = "4 / 19",
            satellitesUsed = 4,
            satellitesInView = 19,
        )

        val updated = previous.applyBestSolutionDisplayDelta(
            delta = BestSolutionStateDelta(
                bestSolutionSource = "NMEA-GGA",
                bestSolutionFix = "DGPS",
                bestSolutionAgeMs = 250L,
                latDeg = 50.1,
                lonDeg = 14.1,
                ellipsoidalHeightM = 301.0,
                mslAltitudeM = 251.0,
                horizontalAccuracyM = null,
                verticalAccuracyM = null,
                satellitesUsed = 16,
                satellitesInView = null,
            ),
            ubloxFrequency = previous.ubloxFrequency,
            formatLatLon = { lat, lon -> "%.1f, %.1f".format(java.util.Locale.US, lat, lon) },
            formatMeters = { "%.3f m".format(java.util.Locale.US, it) },
            formatSatellites = { used, inView ->
                when {
                    used == null && inView == null -> "n/a"
                    inView == null -> used.toString()
                    used == null -> "n/a / $inView"
                    else -> "$used / $inView"
                }
            },
        )

        assertEquals("NMEA-GGA", updated.bestSolutionSource)
        assertEquals("DGPS", updated.bestSolutionFix)
        assertEquals("50.1, 14.1", updated.latLon)
        assertEquals("n/a", updated.horizontalAccuracy)
        assertEquals("n/a", updated.verticalAccuracy)
        assertEquals(16, updated.satellitesUsed)
        assertNull(updated.satellitesInView)
        assertEquals("16", updated.satellites)
    }

    @Test
    fun `best solution tick clears base candidate MSL when selected solution lacks MSL`() {
        val previous = RecordingServiceState(
            latDeg = 50.0,
            lonDeg = 14.0,
            latLon = "50.000000000, 14.000000000",
            ellipsoidalHeight = "300.000 m",
            altitude = "250.000 m",
            baseCandidateLatDeg = 50.0,
            baseCandidateLonDeg = 14.0,
            baseCandidateEllipsoidalHeightM = 300.0,
            baseCandidateMslAltitudeM = 250.0,
        )

        val updated = previous.applyBestSolutionDisplayDelta(
            delta = BestSolutionStateDelta(
                bestSolutionSource = "UM980-BESTNAV",
                bestSolutionFix = "RTK_FIXED",
                bestSolutionAgeMs = 20L,
                latDeg = 50.1,
                lonDeg = 14.1,
                ellipsoidalHeightM = 301.0,
                mslAltitudeM = null,
                horizontalAccuracyM = null,
                verticalAccuracyM = null,
                satellitesUsed = null,
                satellitesInView = null,
            ),
            ubloxFrequency = previous.ubloxFrequency,
            formatLatLon = { lat, lon -> "%.1f, %.1f".format(java.util.Locale.US, lat, lon) },
            formatMeters = { "%.3f m".format(java.util.Locale.US, it) },
            formatSatellites = { used, inView ->
                when {
                    used == null && inView == null -> "n/a"
                    inView == null -> used.toString()
                    used == null -> "n/a / $inView"
                    else -> "$used / $inView"
                }
            },
        )

        assertEquals("n/a", updated.altitude)
        assertEquals(50.1, updated.baseCandidateLatDeg)
        assertEquals(14.1, updated.baseCandidateLonDeg)
        assertEquals(301.0, updated.baseCandidateEllipsoidalHeightM)
        assertNull(updated.baseCandidateMslAltitudeM)
    }

    @Test
    fun `best solution tick without candidate clears the stale position and accuracy`() {
        val previous = RecordingServiceState(
            latDeg = 50.0,
            lonDeg = 14.0,
            latLon = "50.000000000, 14.000000000",
            ellipsoidalHeight = "300.000 m",
            altitude = "250.000 m",
            horizontalAccuracy = "0.012 m",
            verticalAccuracy = "0.030 m",
            satellites = "4 / 19",
            satellitesUsed = 4,
            satellitesInView = 19,
            bestSolutionSource = "UM980-BESTNAV",
            bestSolutionFix = "RTK_FLOAT",
            bestSolutionAgeMs = 500L,
        )

        val updated = previous.applyBestSolutionDisplayDelta(
            delta = BestSolutionStateDelta(
                bestSolutionSource = "n/a",
                bestSolutionFix = "n/a",
                bestSolutionAgeMs = null,
                latDeg = null,
                lonDeg = null,
                ellipsoidalHeightM = null,
                mslAltitudeM = null,
                horizontalAccuracyM = null,
                verticalAccuracyM = null,
                satellitesUsed = null,
                satellitesInView = null,
            ),
            ubloxFrequency = previous.ubloxFrequency,
            formatLatLon = { lat, lon -> "%.1f, %.1f".format(java.util.Locale.US, lat, lon) },
            formatMeters = { "%.3f m".format(java.util.Locale.US, it) },
            formatSatellites = { used, inView ->
                when {
                    used == null && inView == null -> "n/a"
                    inView == null -> used.toString()
                    used == null -> "n/a / $inView"
                    else -> "$used / $inView"
                }
            },
        )

        assertEquals("n/a", updated.bestSolutionSource)
        assertEquals("n/a", updated.bestSolutionFix)
        assertNull(updated.bestSolutionAgeMs)
        assertNull(updated.latDeg)
        assertNull(updated.lonDeg)
        assertEquals("n/a", updated.latLon)
        assertEquals("n/a", updated.ellipsoidalHeight)
        assertEquals("n/a", updated.altitude)
        assertNull(updated.baseCandidateLatDeg)
        assertNull(updated.baseCandidateLonDeg)
        assertNull(updated.baseCandidateEllipsoidalHeightM)
        assertNull(updated.baseCandidateMslAltitudeM)
        assertEquals("n/a", updated.horizontalAccuracy)
        assertEquals("n/a", updated.verticalAccuracy)
        assertNull(updated.satellitesUsed)
        assertNull(updated.satellitesInView)
        assertEquals("n/a", updated.satellites)
    }

    @Test
    fun `best solution delta propagates utc time`() {
        val state = RecordingServiceState(mockLocationState = "NOT_PERMITTED", lastError = "USB unavailable")

        val updated = state.applyBestSolutionDisplayDelta(
            delta = BestSolutionStateDelta(
                bestSolutionSource = "UBX-NAV-PVT",
                bestSolutionFix = "DGPS",
                bestSolutionAgeMs = 10,
                latDeg = 50.0874512,
                lonDeg = 14.4212534,
                ellipsoidalHeightM = 287.423,
                mslAltitudeM = 243.812,
                horizontalAccuracyM = 0.8,
                verticalAccuracyM = 1.2,
                satellitesUsed = 14,
                satellitesInView = 18,
                utcTime = "2026-06-19T21:00:48Z",
            ),
            ubloxFrequency = "Frequency RAWX/SFRBX/TM2/NAV-PVT/NAV-SAT/NAV-DOP/GGA -/-/-/-/-/-/- Hz",
            formatLatLon = { lat, lon -> "$lat, $lon" },
            formatMeters = { "$it m" },
            formatSatellites = { used, view -> "$used/$view" },
        )

        assertEquals("2026-06-19T21:00:48Z", updated.utcTime)
        assertEquals(state.mockLocationState, updated.mockLocationState)
        assertEquals(state.lastError, updated.lastError)
    }

    @Test
    fun `selected solution updates summary without replacing richer direct telemetry`() {
        val previous = RecordingServiceState(
            latLon = "50.000000000, 14.000000000",
            horizontalAccuracy = "0.012 m",
            satellites = "19 / 32",
            satellitesUsed = 19,
            satellitesInView = 32,
        )
        val candidate = SolutionCandidate(
            sourceId = "UM980-BESTNAV",
            receiverFamily = "um980",
            engine = SolutionEngine.DEVICE_INTERNAL,
            fixClass = FixClass.RTK_FIXED,
            updatedAtMillis = 1_000L,
            latDeg = 50.1,
            lonDeg = 14.1,
            horizontalAccuracyM = null,
            satellitesUsed = null,
            satellitesInView = null,
        )

        val updated = previous.withSelectedSolution(candidate, nowMillis = 1_250L)

        assertEquals("UM980-BESTNAV", updated.bestSolutionSource)
        assertEquals("RTK_FIXED", updated.bestSolutionFix)
        assertEquals(250L, updated.bestSolutionAgeMs)
        assertEquals(50.1, updated.baseCandidateLatDeg)
        assertEquals(14.1, updated.baseCandidateLonDeg)
        assertNull(updated.baseCandidateEllipsoidalHeightM)
        assertNull(updated.baseCandidateMslAltitudeM)
        assertEquals("50.000000000, 14.000000000", updated.latLon)
        assertEquals("0.012 m", updated.horizontalAccuracy)
        assertEquals("19 / 32", updated.satellites)
    }
}
