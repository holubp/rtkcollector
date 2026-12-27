package org.rtkcollector.app.recording

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.rtkcollector.app.mocklocation.FakeMockGpsPlatform
import org.rtkcollector.app.mocklocation.MockFixFeed
import org.rtkcollector.app.mocklocation.MockGpsController
import org.rtkcollector.app.mocklocation.MockGpsMarker
import org.rtkcollector.app.mocklocation.MockGpsPhase
import org.rtkcollector.app.mocklocation.MockGpsRequest
import org.rtkcollector.app.mocklocation.MockGpsScheduledTask
import org.rtkcollector.app.mocklocation.MockGpsScheduler
import org.rtkcollector.app.mocklocation.MockGpsStatus
import org.rtkcollector.app.mocklocation.MockRoverEpochsTest
import org.rtkcollector.core.rtklib.*
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.SolutionCandidate
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.workflow.ReceiverCapabilityFixtures
import org.rtkcollector.core.workflow.RtklibInputRouter
import org.rtkcollector.core.workflow.WorkflowExamples
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

class BestSolutionTickLogicTest {
    @Test fun emptyOrStaleCandidatesHaveNoSelection() {
        val stale = candidate("stale", FixClass.RTK_FIXED, 1_000L)
        for (candidates in listOf(emptyList(), listOf(stale))) {
            val delta = BestSolutionTickLogic.compute(candidates, 10_000L, SolutionSourcePolicy.AUTO_BEST)
            assertEquals("n/a", delta.bestSolutionSource)
            assertEquals("n/a", delta.bestSolutionFix)
            assertNull(delta.bestSolutionAgeMs)
            assertNull(delta.latDeg)
        }
    }

    @Test fun screenPolicyChoosesBetweenFreshDeviceAndRtklib() {
        val device = candidate("UM980-BESTNAV", FixClass.DGPS, 1_000L)
        val rtklib = candidate("RTKLIB", FixClass.RTK_FIXED, 1_200L, engine = SolutionEngine.RTKLIB_REALTIME)
        val sources = listOf(device, rtklib)
        assertEquals(device.sourceId,
            BestSolutionTickLogic.compute(sources, 1_500L, SolutionSourcePolicy.DEVICE_INTERNAL_ONLY).bestSolutionSource)
        val best = BestSolutionTickLogic.compute(sources, 1_500L, SolutionSourcePolicy.AUTO_BEST)
        assertEquals("RTKLIB", best.bestSolutionSource)
        assertEquals(300L, best.bestSolutionAgeMs)
        assertEquals("n/a",
            BestSolutionTickLogic.compute(listOf(device), 1_500L, SolutionSourcePolicy.RTKLIB_ONLY).bestSolutionSource)
    }

    @Test fun candidateDisplayCarriesPositionAndQualityForDirectMonitoring() {
        val fix = candidate("UBX-NAV-PVT", FixClass.SINGLE, 1_000L, 0.9, 14)
        val delta = BestSolutionTickLogic.stateDeltaForCandidate(fix, 1_250L)
        assertEquals("UBX-NAV-PVT", delta.bestSolutionSource)
        assertEquals("SINGLE", delta.bestSolutionFix)
        assertEquals(250L, delta.bestSolutionAgeMs)
        assertEquals(50.0, delta.latDeg)
        assertEquals(14.0, delta.lonDeg)
        assertEquals(300.0, delta.ellipsoidalHeightM)
        assertEquals(250.0, delta.mslAltitudeM)
        assertEquals(0.9, delta.horizontalAccuracyM)
        assertEquals(12, delta.satellitesUsed)
        assertEquals(14, delta.satellitesInView)
    }

    @Test fun retiredOrDisconnectedStatusCannotCarryOldMetrics() {
        val request = MockGpsRequest("session", 1, true, 5)
        val status = MockGpsStatus("session", 1, MockGpsPhase.PUBLISHED, 1_000, 120, receiverGeneration = 3)
        val scoped = ScopedMockGpsStatus(request, 3, status)
        assertEquals(status, scoped.forScope(request, 3).status)
        val lost = scoped.forScope(request, 4)
        assertEquals(MockGpsPhase.WAITING_FOR_FIX, lost.phase)
        assertNull(lost.status?.ageMs)
        assertNull(lost.status?.intervalMs)
        assertEquals(MockGpsPhase.PENDING, scoped.forScope(request.copy(revision = 2), 3).phase)
        assertEquals(MockGpsPhase.OFF, scoped.forScope(null, null).phase)
    }

    @Test fun aReadCannotBorrowTheGenerationOfItsReplacement() {
        val feed = MockFixFeed(SolutionSourcePolicy.AUTO_BEST)
        val old = MockReceiverReadStamp(feed)
        assertEquals(0L, old.stamp())
        old.promote()
        val delayedRead = old.stamp()
        assertEquals(1L, delayedRead)
        feed.disconnect()
        val canceledTransition = MockReceiverReadStamp(feed)
        feed.disconnect()
        canceledTransition.promote()
        val restored = MockReceiverReadStamp(feed)
        assertEquals(0L, restored.stamp())
        restored.promote()
        assertEquals(0L, old.stamp())
        assertEquals(0L, canceledTransition.stamp())
        assertEquals(3L, restored.stamp())
        feed.offer(candidate("old", FixClass.RTK_FIXED, 1_000L, horizontalAccuracyM = 0.8), delayedRead, 1_000L)
        assertNull(feed.select(1_100L))
        feed.offer(candidate("restored", FixClass.SINGLE, 1_000L, horizontalAccuracyM = 0.8), restored.stamp(), 1_000L)
        assertEquals("restored", feed.select(1_100L)?.sourceId)
    }

    @Test fun rtklibOnlyFixAndOutputSinksDoNotDependOnDevicePositionOrMockBinder() {
        for (policy in listOf(SolutionSourcePolicy.AUTO_BEST, SolutionSourcePolicy.RTKLIB_ONLY)) {
            val platform = FakeMockGpsPlatform()
            val platformEntered = CountDownLatch(1)
            val platformRelease = CountDownLatch(1)
            val scheduler = ScheduledThreadPoolExecutor(1)
            val startedAt = System.nanoTime()
            val now = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt) }
            val controller = MockGpsController(platform, now, MockGpsScheduler { delay, task ->
                val future = scheduler.schedule(task, delay, TimeUnit.MILLISECONDS)
                MockGpsScheduledTask { future.cancel(false) }
            }, object : MockGpsMarker {
                override fun isPending() = false
                override fun markPending() = Unit
                override fun clearPending() = Unit
            })
            platform.afterCall = { operation ->
                if (operation == "publish") {
                    platformEntered.countDown()
                    check(platformRelease.await(10, TimeUnit.SECONDS))
                    throw IllegalStateException("Platform failed after entering publish")
                }
            }
            val request = MockGpsRequest("session", 0, true, 10)
            val session = RecordingMockSession(request, policy, true, controller, now)
            val runtime = session.newReadStamp().also { it.promote() }
            val generation = runtime.stamp()
            val first = MockRoverEpochsTest.rawx(2300, 1.0)
            val next = MockRoverEpochsTest.rawx(2300, 2.0)
            val epoch = MockRoverEpochsTest.gpst(2300, 1_000)
            val firstPos = CountDownLatch(1)
            val secondPos = CountDownLatch(1)
            val correctionNmea = CountDownLatch(1)
            val backend = object : RtklibBackend {
                @Volatile private var latest: RtklibSolutionSnapshot? = null
                override fun start(config: RtklibConfig) = RtklibStartResult.started()
                override fun stop() = Unit
                override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, latestSolution = latest)
                override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
                    if (chunk.streamKind == RtklibInputStreamKind.CORRECTION) {
                        latest = null
                        return RtklibNativeOutputBatch(nmeaLines = listOf("correction"))
                    }
                    assertEquals(generation, chunk.mockGeneration)
                    val roverEpoch = if (chunk.bytes.contentEquals(first)) epoch else epoch + 1_000
                    latest = RtklibSolutionSnapshot(RtklibFixClass.RTK_FIXED, roverEpoch, 50.0, 14.0, 300.0,
                        horizontalAccuracyM = 0.15,
                        mockProvenance = RtklibMockProvenance(generation, roverEpoch, roverEpoch - 18_000))
                    return RtklibNativeOutputBatch(posLines = listOf("rover $roverEpoch"), solution = latest)
                }
            }
            val worker = RtklibWorker(
                object : RtklibBackendFactory { override fun create() = backend },
                RtklibOutputWriters.fromCallbacks({ if (it.trimEnd() == "correction") correctionNmea.countDown() }) {
                    if (it.trimEnd() == "rover $epoch") firstPos.countDown()
                    else if (it.trimEnd() == "rover ${epoch + 1_000}") secondPos.countDown()
                },
            )
            try {
                val plan = RtklibInputRouter().plan(WorkflowExamples.roverWithRtklibRealtime(ReceiverCapabilityFixtures.ubloxM8p0()))
                assertTrue(worker.start(RtklibConfig(plan, RtklibPreset.ROVER_KINEMATIC_RTK, "receiver", "caster")).started)
                assertTrue(session.admit(request))
                assertTrue(worker.offerRoverBytes(first, 0, null, mockGeneration = generation).accepted)
                assertTrue(firstPos.await(2, TimeUnit.SECONDS), "Rover POS sink did not run: ${worker.snapshot()}")
                session.refreshNative("ublox") { worker }
                assertNull(session.feed.select(now()), "The native result arrived before a matching parsed frame")
                session.recordRover(first, generation, now())
                session.refreshNative("ublox") { worker }
                assertEquals(epoch - 18_000, session.feed.select(now())?.updatedAtMillis)
                session.notifyFeed()
                assertTrue(platformEntered.await(2, TimeUnit.SECONDS), "RTKLIB alone must publish under $policy")

                session.recordRover(next, generation, now())
                assertTrue(worker.offerRoverBytes(next, 0, null, mockGeneration = generation).accepted)
                assertTrue(secondPos.await(2, TimeUnit.SECONDS))
                session.refreshNative("ublox") { worker }
                assertEquals(epoch - 17_000, session.feed.select(now())?.updatedAtMillis)
                assertTrue(worker.offerCorrectionBytes(byteArrayOf(1), 0).accepted)
                assertTrue(correctionNmea.await(2, TimeUnit.SECONDS))
                assertEquals(1L, platformRelease.count, "Both RTKLIB sinks ran while the provider was blocked")
                assertEquals(epoch + 1_000, worker.snapshot().latestSolution?.timestampMillis)
                assertNull(worker.latestMockSolution())
                session.refreshNative("ublox") { worker }
                assertNull(session.feed.select(now()), "Explicit null must invalidate, not reuse the dashboard result")
                session.disconnect()
                controller.retire(request.sessionId)
                assertTrue(worker.shutdown(2_000), "RTKLIB finalization must precede provider release")
            } finally {
                platformRelease.countDown()
                controller.retire(request.sessionId)
                assertTrue(worker.shutdown(2_000))
                scheduler.shutdown()
                assertTrue(scheduler.awaitTermination(2, TimeUnit.SECONDS))
            }
        }
    }
    private fun candidate(
        sourceId: String,
        fixClass: FixClass,
        updatedAtMillis: Long,
        horizontalAccuracyM: Double? = null,
        satellitesInView: Int? = null,
        engine: SolutionEngine = SolutionEngine.DEVICE_INTERNAL,
    ): SolutionCandidate = SolutionCandidate(
        sourceId = sourceId,
        receiverFamily = "test",
        engine = engine,
        fixClass = fixClass,
        updatedAtMillis = updatedAtMillis,
        latDeg = 50.0,
        lonDeg = 14.0,
        ellipsoidalHeightM = 300.0,
        mslAltitudeM = 250.0,
        horizontalAccuracyM = horizontalAccuracyM,
        verticalAccuracyM = null,
        satellitesUsed = 12,
        satellitesInView = satellitesInView,
    )
}
