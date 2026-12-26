package org.rtkcollector.app.mocklocation

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test
import org.rtkcollector.core.rtklib.*
import org.rtkcollector.core.solution.FixClass
import org.rtkcollector.core.solution.SolutionEngine
import org.rtkcollector.core.solution.SolutionSourcePolicy
import org.rtkcollector.core.workflow.ReceiverCapabilityFixtures
import org.rtkcollector.core.workflow.RtklibInputRouter
import org.rtkcollector.core.workflow.WorkflowExamples

class MockGpsControllerTest {
    @Test fun rc18AddAddActuallyRejectsDuplicateOnStrictPlatform() {
        // RC18 invokes add on Start and again on live rate change; no controller involved.
        val gps = FakeMockGpsPlatform(rejectsDuplicate = true)
        gps.add()
        gps.enable()
        assertThrows(MockGpsPossibleConflict::class.java) { gps.add() }
        assertEquals(listOf("add:A", "enable:A", "add:A"), gps.calls)
        assertEquals("A", gps.owner)
        assertTrue(gps.enabled)
    }

    @Test fun oldBlockedAddThenStopAndRestart() {
        for (strict in listOf(true, false)) {
            val f = Fixture(strict)
            f.request()
            f.block("add") {
                f.controller.retire("A")
                f.request(session = "B")
                assertTrue(f.store.pending)
            }
            f.clock.runReady()
            assertEquals(listOf("add:A", "disable:A", "remove:A", "add:B", "enable:B"), f.gps.calls)
            assertEquals(1, f.gps.maxConcurrentCalls)
            assertFalse(f.statuses.any { it.sessionId == "A" && it.phase == MockGpsPhase.WAITING_FOR_FIX })
            f.controller.retire("A")
            f.clock.runReady()
            assertEquals("B", f.gps.owner)
        }
    }

    @Test fun rateChangesDuringAddAndWhileEnabledReuseProvider() {
        for (strict in listOf(true, false)) {
            val f = Fixture(strict)
            f.request()
            f.block("add") { f.request(revision = 2, rate = 5) }
            f.clock.runReady()
            f.request(revision = 3)
            f.request(revision = 3)
            assertFalse(f.controller.request(MockGpsRequest("A", 4, true, 3)))
            assertFalse(f.controller.request(MockGpsRequest("A", 2, true, 5)))
            assertFalse(f.controller.request(MockGpsRequest("A", 3, true, 2)))
            f.clock.runReady()
            assertEquals(listOf("add:A", "enable:A"), f.gps.calls)
            assertEquals(3L, f.status.revision)
        }
    }

    @Test fun rapidOffOnCannotCoalesceAwayRetirement() {
        val f = Fixture().start()
        f.request(revision = 2, enabled = false)
        for (revision in 3L..100L) f.request(revision = revision)
        assertEquals(1, f.clock.queued)
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A", "add:A", "enable:A"), f.gps.calls)
    }

    @Test fun unschedulableRequestDoesNotReplaceCurrentRevision() {
        val f = Fixture().start()
        f.clock.reject = true
        assertFalse(f.controller.request(MockGpsRequest("A", 2, false, 1)))
        assertEquals(1L, f.status.revision)
        assertTrue(f.gps.enabled)
    }

    @Test fun enableRetriesOnlyEnableThenCleansUpAfterExhaustion() {
        val f = Fixture()
        f.gps.fail("enable", IOException(), IOException())
        f.start()
        assertEquals(listOf("add:A", "enable:A"), f.gps.calls)
        assertTrue(f.store.pending)
        f.clock.advance(999)
        assertEquals(2, f.gps.calls.size)
        f.clock.advance(1)
        assertEquals(listOf("add:A", "enable:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)
        assertFalse(f.store.pending)
        assertEquals(MockGpsPhase.FAILED, f.status.phase)
        f.request(revision = 2, rate = 5)
        f.clock.advance(10000)
        assertEquals(5, f.gps.calls.size)
        f.request(revision = 3, enabled = false)
        f.request(revision = 4)
        f.clock.runReady()
        assertTrue(f.gps.enabled)
    }

    @Test fun stopDuringBlockedEnableAccountsForRegistration() {
        val f = Fixture()
        f.request()
        f.block("enable") { f.controller.retire("A") }
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)
        assertFalse(f.store.pending)
        assertEquals(MockGpsPhase.OFF, f.status.phase)
        assertFalse(f.statuses.any { it.phase == MockGpsPhase.WAITING_FOR_FIX })
    }

    @Test fun revokedDuringCleanupThenRetryWhileOff() {
        val f = Fixture().start()
        f.gps.beforeCall = { if (it == "remove") f.gps.allowed = false }
        f.request(revision = 2, enabled = false)
        f.clock.runReady()
        assertEquals(MockGpsPhase.CLEANUP_PENDING, f.status.phase)
        assertTrue(f.store.pending)
        val token = f.status.recoveryToken!!
        f.clock.advance(10000)
        assertEquals(4, f.gps.calls.size)
        f.gps.allowed = true
        f.gps.beforeCall = {}
        f.controller.recover(token, confirmedReset = false)
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A", "remove:A"), f.gps.calls)
        assertFalse(f.store.pending)
        assertEquals(MockGpsPhase.OFF, f.status.phase)
    }

    @Test fun failedDisableStillRemovesAndClearFailureDoesNotRemoveTwice() {
        val f = Fixture().start()
        f.gps.fail("disable", IOException())
        f.store.failClear = true
        f.controller.retire("A")
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)
        assertTrue(f.store.pending)
        f.store.failClear = false
        f.clock.advance(1000)
        assertFalse(f.store.pending)
        assertEquals(4, f.gps.calls.size)
    }

    @Test fun retirementDuringBlockedMarkerWritePreventsAdd() {
        val f = Fixture()
        f.request()
        f.barrier({ hook -> f.store.beforeWrite = hook }) { f.controller.retire("A") }
        f.clock.runReady()
        assertTrue(f.gps.calls.isEmpty())
        assertFalse(f.store.pending)
        assertEquals(MockGpsPhase.OFF, f.status.phase)
    }

    @Test fun blockedStatusCallbackDoesNotHoldAdmissionLock() {
        val f = Fixture()
        f.request()
        f.barrier({ hook -> f.onStatus = hook }) { f.controller.retire("A") }
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)
        assertEquals(MockGpsPhase.OFF, f.status.phase)
    }

    @Test fun cleanupRetriesOnceAndDefersNewRegistrationUntilResolved() {
        val f = Fixture().start()
        f.gps.fail("remove", MockGpsNotApplied(IOException()), MockGpsNotApplied(IOException()))
        f.controller.retire("A")
        f.clock.runReady()
        f.clock.advance(999)
        assertEquals(1, f.gps.calls.count { it == "remove:A" })
        f.clock.advance(1)
        f.clock.advance(10000)
        assertEquals(2, f.gps.calls.count { it == "remove:A" })
        assertEquals(MockGpsPhase.CLEANUP_PENDING, f.status.phase)
        f.gps.nextOwner = "B"
        f.request(session = "B")
        f.clock.runReady()
        assertEquals(listOf("remove:A", "add:B", "enable:B"), f.gps.calls.takeLast(3))
    }

    @Test fun explicitCleanupDoesNotEnableEvenWhenNewSessionWantsMockGps() {
        val f = Fixture().start()
        f.gps.allowed = false
        f.request(session = "B")
        f.clock.runReady()
        f.gps.allowed = true
        f.controller.recover(f.status.recoveryToken!!, confirmedReset = false)
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)
        assertEquals(MockGpsIssue.ACTIVATION_REQUIRED, f.status.issue)
        assertFalse(f.store.pending)
    }

    @Test fun blockedRemovalOrdersRestartWithoutParallelPlatformCalls() {
        val f = Fixture().start()
        f.controller.retire("A")
        f.block("remove") { f.request(session = "B") }
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A", "add:B", "enable:B"), f.gps.calls)
        assertEquals(1, f.gps.maxConcurrentCalls)
    }

    @Test fun blockedPublishDoesNotReportLateSuccessOrPublishQueuedOldRequest() {
        val f = Fixture().start()
        f.offer()
        f.block("publish") {
            f.offer()
            f.controller.retire("A")
            f.request(session = "B")
            assertFalse(f.offer())
        }
        f.clock.runReady()
        assertEquals(listOf("publish:A", "disable:A", "remove:A", "add:B", "enable:B"), f.gps.calls.drop(2))
        assertFalse(f.statuses.any { it.phase == MockGpsPhase.PUBLISHED })
    }

    @Test fun permissionLossWhilePublishingBlocksOutputWithoutOfferingReset() {
        val f = Fixture().start()
        f.gps.allowed = false
        f.offer()
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A"), f.gps.calls)
        assertEquals(MockGpsPhase.CLEANUP_PENDING, f.status.phase)
        assertEquals(MockGpsRecoveryAction.RETRY_CLEANUP, f.status.recoveryAction)
        f.gps.allowed = true
        f.controller.recover(f.status.recoveryToken!!, confirmedReset = false)
        f.clock.runReady()
        assertEquals(listOf("disable:A", "remove:A"), f.gps.calls.takeLast(2))
        assertEquals(MockGpsPhase.NOT_PERMITTED, f.status.phase)
    }

    @Test fun transientPublishRetriesOnceWithoutReaddingAndClearsMetrics() {
        val f = Fixture().start()
        f.offer()
        f.clock.runReady()
        f.clock.advance(1000)
        f.offer()
        f.clock.runReady()
        assertEquals(1000L, f.status.intervalMs)
        f.clock.advance(1000)
        f.gps.fail("publish", MockGpsNotApplied(IOException()), MockGpsNotApplied(IOException()))
        f.offer()
        f.clock.runReady()
        assertNull(f.status.intervalMs)
        assertNull(f.status.ageMs)
        f.clock.advance(999)
        assertEquals(3, f.gps.calls.count { it == "publish:A" })
        f.clock.advance(1)
        f.offer()
        f.clock.advance(5000)
        assertEquals(4, f.gps.calls.count { it == "publish:A" })
        assertEquals("A", f.gps.owner)
        assertEquals(MockGpsPhase.FAILED, f.status.phase)
    }

    @Test fun repeatedOffersCoalesceAndObsoleteOrStaleWorkDoesNotPublish() {
        val f = Fixture().start()
        repeat(30) { f.offer() }
        assertEquals(1, f.clock.queued)
        f.clock.runReady()
        assertEquals(1, f.gps.calls.count { it == "publish:A" })
        f.offer()
        f.clock.runReady()
        repeat(30) { f.offer() }
        assertEquals("Pending cadence timer absorbs new offers", 1, f.clock.queued)
        f.request(revision = 2, rate = 5)
        f.clock.advance(1000)
        assertFalse(f.offer())
        f.offer(revision = 2, receivedMs = f.clock.now - 5001)
        f.clock.runReady()
        assertEquals(1, f.gps.calls.count { it == "publish:A" })
    }

    @Test fun slowInputAtFiveHz() {
        val f = Fixture()
        f.request(rate = 5)
        val successfulTimes = mutableListOf<Long>()
        f.gps.afterCall = { if (it == "publish") successfulTimes += f.clock.now }
        repeat(15) { step ->
            if (step % 5 == 0) f.offer()
            f.clock.runReady()
            f.clock.advance(200)
        }
        assertEquals(listOf(0L, 1000L, 2000L), successfulTimes)
        assertEquals(1000L, f.status.intervalMs)
        f.clock.advance(4001)
        assertEquals(MockGpsPhase.WAITING_FOR_FIX, f.status.phase)
        assertNull(f.status.intervalMs)
        assertNull(f.status.ageMs)
    }

    @Test fun successfulOldRequestCannotReplayInNewCadence() {
        val f = Fixture().start()
        f.offer(observationId = 7)
        f.block("publish") {
            f.request(revision = 2, rate = 5)
            f.offer(revision = 2, observationId = 7)
        }
        f.clock.advance(1000)
        assertEquals(listOf(FIX), f.gps.injected)
        assertFalse(f.statuses.any { it.phase == MockGpsPhase.PUBLISHED })
    }

    @Test fun retryCannotPublishAfterObservationExpires() {
        val f = Fixture().start()
        f.clock.advance(4500)
        f.gps.fail("publish", MockGpsNotApplied(IOException()))
        f.offer(receivedMs = 0)
        f.clock.runReady()
        assertEquals(1, f.gps.calls.count { it == "publish:A" })
        f.clock.advance(1000)
        assertEquals(1, f.gps.calls.count { it == "publish:A" })
        assertTrue(f.gps.injected.isEmpty())
    }

    @Test fun supportedRatesSpaceAfterStallWithoutCatchUp() {
        for (rate in listOf(1, 2, 5, 10)) {
            val f = Fixture()
            val times = mutableListOf<Long>()
            f.gps.afterCall = { if (it == "publish") times += f.clock.now }
            f.request(rate = rate)
            f.offer()
            f.clock.runReady()
            f.offer(observationId = 1)
            f.clock.runReady()
            f.clock.advance(3000)
            f.offer(observationId = 2)
            f.clock.runReady()
            val interval = 1000L / rate
            f.clock.advance(interval - 1)
            assertEquals(listOf(0L, 3000L), times)
            f.clock.advance(1)
            assertEquals(listOf(0L, 3000L, 3000L + interval), times)
        }
    }

    @Test fun duplicateAfterSelectionRevokesRoverReceiptDuringAuthorization() {
        val f = Fixture().start()
        val feed = MockFixFeed(SolutionSourcePolicy.RTKLIB_ONLY)
        val epochs = MockRoverEpochs { f.clock.now }
        val generation = feed.generation()
        val frame = MockRoverEpochsTest.rawx(2300, 1.0)
        val epoch = MockRoverEpochsTest.gpst(2300, 1000)
        epochs.record(frame, generation, 0)
        epochs.offerNative(feed, MockRoverEpochsTest.rtk, RtklibMockProvenance(generation, epoch, epoch - 18_000))
        assertTrue(f.controller.offerFeed("A", 1, feed))
        f.barrier({ hook -> f.gps.beforeAuthorization = hook }) {
            epochs.record(frame, generation, 0)
        }
        assertTrue(f.gps.injected.isEmpty())
        assertNull(feed.select(0))
    }

    @Test fun autoWaitsForConsumedWinnerToExpireWithoutAnotherOfferAfterRateChange() {
        val f = Fixture().start()
        val feed = MockFixFeed(SolutionSourcePolicy.AUTO_BEST)
        val generation = feed.generation()
        val best = MockRoverEpochsTest.rtk.copy(updatedAtMillis = 123)
        feed.offer(best, generation, 0, 1)
        assertTrue(f.controller.offerFeed("A", 1, feed))
        f.clock.runReady()
        f.clock.advance(1)
        feed.offer(best.copy(
            sourceId = "receiver", engine = SolutionEngine.DEVICE_INTERNAL,
            fixClass = FixClass.SINGLE, updatedAtMillis = 456,
        ), generation, 1, 1)
        assertTrue(f.controller.offerFeed("A", 1, feed))
        f.request(revision = 2, rate = 5)
        f.clock.advance(4999)
        assertEquals(listOf(123L), f.gps.injected.map { it.timeMillis })
        f.clock.advance(1)
        assertEquals(listOf(123L, 456L), f.gps.injected.map { it.timeMillis })
    }

    @Test fun polledRtkResultReplacesMockFeedResultWithoutAnotherInputOrReceiverFix() {
        val f = Fixture().start()
        val feed = MockFixFeed(SolutionSourcePolicy.RTKLIB_ONLY)
        val epochs = MockRoverEpochs { f.clock.now }
        val generation = feed.generation()
        val epochA = MockRoverEpochsTest.gpst(2300, 1000)
        val epochB = MockRoverEpochsTest.gpst(2300, 2000)
        val a = RtklibSolutionSnapshot(
            RtklibFixClass.RTK_FIXED, epochA - 1, latDeg = 50.0, lonDeg = 14.0, horizontalAccuracyM = 0.15,
            mockProvenance = RtklibMockProvenance(generation, epochA, epochA - 18_001),
        )
        val b = a.copy(
            timestampMillis = epochB - 1, latDeg = 51.0,
            mockProvenance = RtklibMockProvenance(generation, epochB, epochB - 18_001),
        )
        val nativeClock = java.util.concurrent.atomic.AtomicLong()
        val polled = java.util.concurrent.atomic.AtomicReference<RtklibSolutionSnapshot?>()
        val updates = java.util.concurrent.LinkedBlockingQueue<RtklibEngineSnapshot>()
        val feedCalls = java.util.concurrent.atomic.AtomicInteger()
        val posWritten = CountDownLatch(1)
        val backend = object : RtklibBackend {
            override fun start(config: RtklibConfig) = RtklibStartResult.started()
            override fun stop() = Unit
            override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING, latestSolution = polled.get())
            override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
                feedCalls.incrementAndGet()
                return RtklibNativeOutputBatch(posLines = listOf("rover pos"), solution = a)
            }
        }
        val worker = RtklibWorker(
            object : RtklibBackendFactory { override fun create() = backend },
            RtklibOutputWriters.fromCallbacks(null) { posWritten.countDown() }, nativeClock::get,
            statusSink = { updates.add(it) },
        )
        fun forward(solution: RtklibSolutionSnapshot) {
            val rtk = MockRoverEpochsTest.rtk.copy(latDeg = checkNotNull(solution.latDeg))
            epochs.offerNative(feed, rtk, solution.mockProvenance)
            assertTrue(f.controller.offerFeed("A", 1, feed))
            f.clock.runReady()
        }
        try {
            val workflow = WorkflowExamples.roverWithRtklibRealtime(ReceiverCapabilityFixtures.ubloxM8p0())
            assertTrue(worker.startAsync(RtklibConfig(
                RtklibInputRouter().plan(workflow), RtklibPreset.ROVER_KINEMATIC_RTK, "receiver", "caster",
            )).started)
            assertNotNull(updates.poll(2, TimeUnit.SECONDS))
            val frameA = MockRoverEpochsTest.rawx(2300, 1.0)
            epochs.record(frameA, generation, 0)
            assertTrue(worker.offerRoverBytes(frameA, 0, null, mockGeneration = generation).accepted)
            assertTrue(posWritten.await(2, TimeUnit.SECONDS))
            forward(checkNotNull(worker.snapshot().latestMockSolution))

            f.clock.advance(1000)
            epochs.record(MockRoverEpochsTest.rawx(2300, 2.0), generation, 1000)
            polled.set(b)
            nativeClock.set(1000)
            val updated = checkNotNull(updates.poll(2, TimeUnit.SECONDS))
            assertEquals(a, updated.latestSolution)
            assertEquals(b, updated.latestMockSolution)
            forward(checkNotNull(updated.latestMockSolution))
            assertEquals(listOf(50.0, 51.0), f.gps.injected.map { it.latDeg })

            polled.set(b.copy(mockProvenance = null))
            nativeClock.set(2000)
            val invalidated = checkNotNull(updates.poll(2, TimeUnit.SECONDS))
            assertEquals(a, invalidated.latestSolution)
            assertNull(invalidated.latestMockSolution)
            assertEquals(1, feedCalls.get())
        } finally {
            assertTrue(worker.shutdown(2000))
        }
    }

    @Test fun blockedAndFailedMockPublishDoesNotHoldRtkWorkerOrItsSinks() {
        val f = Fixture().start()
        val feed = MockFixFeed(SolutionSourcePolicy.RTKLIB_ONLY)
        val epochs = MockRoverEpochs { f.clock.now }
        val generation = feed.generation()
        val rtk = MockRoverEpochsTest.rtk
        val epoch1 = MockRoverEpochsTest.gpst(2300, 1000)
        val epoch2 = MockRoverEpochsTest.gpst(2300, 2000)
        epochs.record(MockRoverEpochsTest.rawx(2300, 1.0), generation, 0)
        epochs.offerNative(feed, rtk, RtklibMockProvenance(generation, epoch1, epoch1 - 18_000))
        assertTrue(f.controller.offerFeed("A", 1, feed))
        val roverPos = CountDownLatch(1)
        val correctionNmea = CountDownLatch(1)
        val backend = object : RtklibBackend {
            override fun start(config: RtklibConfig) = RtklibStartResult.started()
            override fun stop() = Unit
            override fun snapshot() = RtklibEngineSnapshot(state = RtklibEngineState.RUNNING)
            override fun feed(chunk: RtklibInputChunk): RtklibNativeOutputBatch {
                val tag = chunk.mockGeneration
                return if (chunk.streamKind == RtklibInputStreamKind.ROVER && tag != null) {
                    epochs.offerNative(feed, rtk, RtklibMockProvenance(tag, epoch2, epoch2 - 18_000))
                    check(f.controller.offerFeed("A", 1, feed))
                    RtklibNativeOutputBatch(posLines = listOf("rover pos"))
                } else RtklibNativeOutputBatch(nmeaLines = listOf("correction nmea"))
            }
        }
        val worker = RtklibWorker(
            object : RtklibBackendFactory { override fun create() = backend },
            RtklibOutputWriters.fromCallbacks({ correctionNmea.countDown() }, { roverPos.countDown() }),
        )
        try {
            val workflow = WorkflowExamples.roverWithRtklibRealtime(ReceiverCapabilityFixtures.ubloxM8p0())
            assertTrue(worker.startAsync(RtklibConfig(
                RtklibInputRouter().plan(workflow), RtklibPreset.ROVER_KINEMATIC_RTK, "receiver", "caster",
            )).started)
            f.barrier({ hook ->
                f.gps.afterCall = { if (it == "publish") { hook(); throw MockGpsUncertainMutation(IOException()) } }
            }) {
                feed.disconnect()
                val restored = feed.generation()
                val frame = MockRoverEpochsTest.rawx(2300, 2.0)
                epochs.record(frame, restored, 0)
                assertTrue(worker.offerRoverBytes(frame, 0, null, mockGeneration = restored).accepted)
                assertTrue(worker.offerCorrectionBytes(byteArrayOf(1), 0).accepted)
                assertTrue("rover position sink completed before Binder returned", roverPos.await(2, TimeUnit.SECONDS))
                assertTrue("correction sink completed before Binder returned", correctionNmea.await(2, TimeUnit.SECONDS))
            }
            f.gps.afterCall = {}
            f.clock.advance(1000)
            assertEquals(listOf(epoch1 - 18_000, epoch2 - 18_000), f.gps.injected.map { it.timeMillis })
            assertNull(f.status.intervalMs)
            assertFalse(f.statuses.any { it.phase == MockGpsPhase.FAILED })
        } finally {
            assertTrue(worker.shutdown(2000))
        }
    }

    @Test fun markerWriteFailureAndOrdinaryDenialNeverAddOrOfferReset() {
        val f = Fixture()
        f.store.failWrite = true
        f.start()
        f.clock.advance(1000)
        assertEquals(MockGpsPhase.FAILED, f.status.phase)
        assertNull(f.status.recoveryToken)
        assertTrue(f.gps.calls.isEmpty())
        val denied = Fixture()
        denied.gps.allowed = false
        denied.start()
        assertEquals(MockGpsPhase.NOT_PERMITTED, denied.status.phase)
        assertNull(denied.status.recoveryToken)
        assertTrue(denied.gps.calls.isEmpty())
        assertFalse(denied.store.pending)
    }

    @Test fun definiteAddRejectionClearsMarkerAndSafeTransientAddCanRetry() {
        val denied = Fixture()
        denied.gps.fail("add", MockGpsNotApplied(SecurityException()))
        denied.start()
        assertFalse(denied.store.pending)
        assertEquals(MockGpsPhase.NOT_PERMITTED, denied.status.phase)
        assertNull(denied.status.recoveryToken)

        val transient = Fixture()
        transient.gps.fail("add", MockGpsAddNotRegistered())
        transient.start()
        assertFalse(transient.store.pending)
        transient.clock.advance(999)
        assertEquals(listOf("add:A"), transient.gps.calls)
        transient.clock.advance(1)
        assertEquals(listOf("add:A", "add:A", "enable:A"), transient.gps.calls)
        assertTrue(transient.store.pending)
    }

    @Test fun silentRemovalDenialCanBeConfirmedWhenPermissionReturnsWhileOff() {
        val f = Fixture().start()
        f.gps.silentlyIgnoreDenied = "remove"
        f.gps.beforeCall = { if (it == "remove") f.gps.allowed = false }
        f.gps.afterCall = { if (it == "remove" && !f.gps.allowed) throw MockGpsUncertainMutation(SecurityException()) }
        f.request(revision = 2, enabled = false)
        f.clock.runReady()
        assertEquals("A", f.gps.owner)
        assertTrue(f.store.pending)
        assertEquals(MockGpsRecoveryAction.RESET, f.status.recoveryAction)
        f.controller.recover(f.status.recoveryToken!!, confirmedReset = true)
        f.clock.runReady()
        f.clock.advance(10000)
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)

        f.gps.allowed = true
        f.gps.beforeCall = {}
        val cancelled = f.status.recoveryToken!!
        f.controller.recover(cancelled, confirmedReset = false)
        f.clock.runReady()
        f.controller.recover(cancelled, confirmedReset = true)
        f.clock.runReady()
        assertEquals("A", f.gps.owner)
        assertTrue(f.store.pending)
        f.controller.recover(f.status.recoveryToken!!, confirmedReset = true)
        f.clock.runReady()
        assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A", "remove:A"), f.gps.calls)
        assertNull(f.gps.owner)
        assertFalse(f.store.pending)
        assertEquals(MockGpsPhase.OFF, f.status.phase)
    }

    @Test fun removeThenThrowDoesNotAutomaticallyTouchExternalReplacement() {
        for (error in listOf(IOException(), SecurityException())) {
            val f = Fixture().start()
            f.gps.afterCall = {
                if (it == "remove") {
                    assertNull(f.gps.owner)
                    f.gps.owner = "external"
                    f.gps.enabled = true
                    throw error
                }
            }
            f.controller.retire("A")
            f.clock.runReady()
            f.gps.afterCall = {}
            f.clock.advance(10000)
            f.request(session = "B")
            f.clock.runReady()
            assertEquals(listOf("add:A", "enable:A", "disable:A", "remove:A"), f.gps.calls)
            assertEquals("external", f.gps.owner)
            assertTrue(f.gps.enabled)
            assertTrue(f.store.pending)
            assertEquals(MockGpsRecoveryAction.RESET, f.status.recoveryAction)
        }
    }

    @Test fun publishThenThrowDoesNotResendAcrossCadenceAndSourceChanges() {
        val f = Fixture().start()
        f.gps.afterCall = { if (it == "publish") throw MockGpsUncertainMutation(IOException()) }
        f.offer(observationId = 42)
        f.clock.runReady()
        assertEquals(listOf(FIX), f.gps.injected)
        assertEquals(MockGpsPhase.FAILED, f.status.phase)
        assertNull(f.status.intervalMs)
        assertNull(f.status.ageMs)

        f.gps.afterCall = {}
        f.clock.advance(1000)
        assertEquals(listOf(FIX), f.gps.injected)
        f.request(revision = 2, rate = 5)
        val otherSource = FIX.copy(lonDeg = 15.0, timeMillis = 456L)
        f.offer(revision = 2, update = otherSource, observationId = 43)
        f.clock.runReady()
        assertEquals(listOf(FIX, otherSource), f.gps.injected)
        assertNull("Only one confirmed success", f.status.intervalMs)

        f.request(revision = 3)
        f.offer(revision = 3, receivedMs = 0, update = FIX.copy(altitudeM = 301.0), observationId = 42)
        f.clock.runReady()
        assertEquals(listOf(FIX, otherSource), f.gps.injected)
    }

    @Test fun lateUncertainPublishConsumesObservationAlreadyQueuedAtNewCadence() {
        val f = Fixture().start()
        f.offer()
        f.barrier({ hook ->
            f.gps.afterCall = {
                if (it == "publish") {
                    hook()
                    throw IOException()
                }
            }
        }) {
            f.request(revision = 2, rate = 10)
            f.offer(revision = 2)
        }
        f.gps.afterCall = {}
        f.clock.advance(1000)
        assertEquals(listOf(FIX), f.gps.injected)
        assertFalse(f.statuses.any { it.phase == MockGpsPhase.PUBLISHED })
    }

    @Test fun fullUncertainHistoryCannotEvictAnObservationThatCouldStillBeReplayed() {
        val f = Fixture().start()
        f.gps.afterCall = { if (it == "publish") throw IOException() }
        for (observation in 0L..64L) {
            if (observation > 0) {
                f.request(revision = 2 * observation, enabled = false)
                f.request(revision = 2 * observation + 1)
            }
            f.offer(revision = 2 * observation + 1, observationId = observation)
            f.clock.runReady()
        }
        assertEquals(64, f.gps.injected.size)

        f.gps.afterCall = {}
        f.offer(revision = 129, observationId = 0)
        f.clock.runReady()
        assertEquals(64, f.gps.injected.size)
        f.clock.advance(5001)
        f.offer(revision = 129, observationId = 65)
        f.clock.runReady()
        assertEquals(65, f.gps.injected.size)
    }

    @Test fun publishThenSecurityExceptionDoesNotResendAfterReactivation() {
        val f = Fixture().start()
        f.gps.afterCall = { if (it == "publish") throw SecurityException() }
        f.offer()
        f.clock.runReady()
        assertEquals(listOf(FIX), f.gps.injected)
        assertEquals(MockGpsPhase.NOT_PERMITTED, f.status.phase)
        assertNull(f.status.ageMs)
        f.gps.afterCall = {}
        f.request(revision = 2, enabled = false)
        f.request(revision = 3, rate = 10)
        f.offer(revision = 3, receivedMs = 0)
        f.clock.runReady()
        assertEquals(listOf(FIX), f.gps.injected)
    }

    @Test fun addThenSecurityExceptionDoesNotForgetPossibleRegistration() {
        val f = Fixture()
        f.gps.afterCall = { if (it == "add") throw SecurityException() }
        f.start()
        assertEquals("A", f.gps.owner)
        assertTrue(f.store.pending)
        assertEquals(listOf("add:A"), f.gps.calls)
        assertEquals(MockGpsRecoveryAction.RESET, f.status.recoveryAction)
    }

    @Test fun rateRevisionInvalidatesFailedPublishEvenIfCadenceIsUnchanged() {
        val f = Fixture().start()
        f.gps.fail("publish", MockGpsNotApplied(IOException()))
        f.offer()
        f.clock.runReady()
        f.request(revision = 2)
        f.clock.advance(1000)
        assertEquals(1, f.gps.calls.count { it == "publish:A" })
        f.offer(revision = 2)
        f.clock.runReady()
        assertEquals(2, f.gps.calls.count { it == "publish:A" })
    }

    @Test fun confirmedOrphanResetWhileOffDoesNotAcquireAndTokenIsSingleUse() {
        val f = Fixture(marker = true)
        f.gps.owner = "orphan"
        f.clock.runReady()
        assertEquals(MockGpsRecoveryAction.RESET, f.status.recoveryAction)
        assertTrue(f.gps.calls.isEmpty())
        val token = f.status.recoveryToken!!
        f.controller.recover(token, confirmedReset = true)
        f.controller.recover(token, confirmedReset = true)
        f.clock.runReady()
        assertEquals(listOf("remove:orphan"), f.gps.calls)
        assertFalse(f.store.pending)
        assertEquals(MockGpsPhase.OFF, f.status.phase)
    }

    @Test fun priorProcessMarkerDoesNotAutoReplaceEvenOnModernPlatform() {
        val f = Fixture(strict = false, marker = true).start()
        assertTrue(f.gps.calls.isEmpty())
        val cancelled = f.status.recoveryToken!!
        f.controller.recover(cancelled, confirmedReset = false)
        f.controller.recover(cancelled, confirmedReset = true)
        f.clock.runReady()
        assertTrue(f.gps.calls.isEmpty())
        val stale = f.status.recoveryToken!!
        assertNotEquals(cancelled, stale)
        f.controller.recover(stale, confirmedReset = true)
        f.request(revision = 2, rate = 5)
        f.clock.runReady()
        assertTrue(f.gps.calls.isEmpty())
        assertTrue(f.store.pending)
    }

    @Test fun duplicateWithoutMarkerRequiresConfirmationAndReacquiresOnce() {
        val f = Fixture()
        f.gps.owner = "orphan"
        f.start()
        assertEquals(listOf("add:A"), f.gps.calls)
        assertEquals(MockGpsRecoveryAction.RESET, f.status.recoveryAction)
        f.controller.recover(f.status.recoveryToken!!, confirmedReset = true)
        f.clock.runReady()
        assertEquals(listOf("add:A", "remove:orphan", "add:A", "enable:A"), f.gps.calls)
        assertTrue(f.store.pending)
    }

    @Test fun ambiguousAddKeepsMarkerWithoutAutomaticallyRemovingOrRetrying() {
        val f = Fixture()
        f.gps.fail("add", IOException())
        f.start()
        f.clock.advance(10000)
        f.request(revision = 2, enabled = false)
        f.request(revision = 3)
        f.clock.runReady()
        assertEquals(listOf("add:A"), f.gps.calls)
        assertTrue(f.store.pending)
        assertEquals(MockGpsRecoveryAction.RESET, f.status.recoveryAction)
    }

    @Test fun confirmationRechecksPermissionAndRevisionAfterBlockedAuthorization() {
        val f = Fixture(marker = true).start()
        f.gps.allowed = false
        f.controller.recover(f.status.recoveryToken!!, confirmedReset = true)
        f.clock.runReady()
        assertTrue(f.gps.calls.isEmpty())
        assertTrue(f.store.pending)
        f.gps.allowed = true
        val token = f.status.recoveryToken!!
        f.controller.recover(token, confirmedReset = true)
        f.barrier({ hook -> f.gps.beforeAuthorization = hook }) {
            f.request(revision = 2, enabled = false)
        }
        f.clock.runReady()
        assertTrue(f.gps.calls.isEmpty())
        assertTrue(f.store.pending)
    }

    @Test fun failedResetDoesNotAutomaticallyRepeat() {
        val f = Fixture(marker = true).start()
        f.gps.fail("remove", IOException())
        val token = f.status.recoveryToken!!
        f.controller.recover(token, confirmedReset = true)
        f.clock.runReady()
        f.controller.recover(token, confirmedReset = true)
        f.clock.advance(10000)
        assertEquals(listOf("remove:null"), f.gps.calls)
        assertTrue(f.store.pending)
        assertNull(f.status.recoveryToken)
    }

    private class Fixture(strict: Boolean = true, marker: Boolean = false) {
        val clock = ManualScheduler()
        val gps = FakeMockGpsPlatform(strict)
        val store = MemoryMarker(marker)
        val statuses = mutableListOf<MockGpsStatus>()
        var onStatus: () -> Unit = {}
        val controller = MockGpsController(gps, { clock.now }, clock, store) {
            statuses += it
            onStatus()
        }
        val status get() = controller.status()

        fun start() = apply { request(); clock.runReady() }

        fun request(session: String = "A", revision: Long = 1, enabled: Boolean = true, rate: Int = 1) {
            assertTrue(controller.request(MockGpsRequest(session, revision, enabled, rate)))
        }

        fun offer(
            revision: Long = 1,
            receivedMs: Long = clock.now,
            update: MockLocationUpdate = FIX,
            observationId: Long = receivedMs,
        ) = controller.offer("A", revision, receivedMs, update, observationId)

        fun block(operation: String, whileBlocked: () -> Unit) {
            barrier({ hook -> gps.beforeCall = { op -> if (op == operation) hook() } }, whileBlocked)
            if (controller.status().sessionId == "B") gps.nextOwner = "B"
        }

        fun barrier(install: (() -> Unit) -> Unit, whileBlocked: () -> Unit) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            var failure: Throwable? = null
            install {
                entered.countDown()
                assertTrue("admission returned while worker was blocked", release.await(5, TimeUnit.SECONDS))
            }
            // Execute only the in-flight pump; admittances can queue another one.
            val worker = thread {
                try { clock.runOne() } catch (error: Throwable) { failure = error }
            }
            try {
                assertTrue("worker reached barrier", entered.await(5, TimeUnit.SECONDS))
                whileBlocked()
            } finally {
                release.countDown()
                worker.join(5000)
                install {}
                check(!worker.isAlive)
            }
            failure?.let { throw AssertionError(it) }
        }
    }

    private class MemoryMarker(var pending: Boolean) : MockGpsMarker {
        var failWrite = false
        var failClear = false
        var beforeWrite: () -> Unit = {}
        override fun isPending() = pending
        override fun markPending() {
            beforeWrite()
            if (failWrite) throw IOException()
            pending = true
        }
        override fun clearPending() { if (failClear) throw IOException(); pending = false }
    }

    private class ManualScheduler : MockGpsScheduler {
        private class Job(val time: Long, val action: () -> Unit)
        private val jobs = mutableListOf<Job>()
        var now = 0L
            private set
        var reject = false
        val queued get() = synchronized(jobs) { jobs.size }

        override fun schedule(delayMs: Long, action: () -> Unit): MockGpsScheduledTask {
            if (reject) throw RejectedExecutionException()
            val job = Job(now + delayMs, action)
            synchronized(jobs) { jobs.add(job) }
            return MockGpsScheduledTask { synchronized(jobs) { jobs.remove(job) } }
        }

        fun runOne(): Boolean {
            val job = synchronized(jobs) {
                jobs.filter { it.time <= now }.minByOrNull { it.time }?.also { jobs.remove(it) }
            } ?: return false
            job.action()
            return true
        }

        fun runReady() { repeat(100) { if (!runOne()) return }; error("Unbounded pump") }
        fun advance(ms: Long) { now += ms; runReady() }
    }

    private companion object {
        val FIX = MockLocationUpdate(50.0, 14.0, 300.0, null, 1.0f, null, 123L, null, null)
    }
}
