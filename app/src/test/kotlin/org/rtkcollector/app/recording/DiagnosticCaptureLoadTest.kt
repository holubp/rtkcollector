package org.rtkcollector.app.recording

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.rtkcollector.app.diagnostics.DiagnosticBatch
import org.rtkcollector.app.diagnostics.DiagnosticCaptureLoadTestObserver
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticLevel
import org.rtkcollector.app.diagnostics.DiagnosticLoadFixture
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.DiagnosticsStore
import org.rtkcollector.app.diagnostics.LoadFingerprint
import org.rtkcollector.app.diagnostics.LoadInput
import org.rtkcollector.app.diagnostics.LoadInputKind
import org.rtkcollector.app.diagnostics.OperatorDiagnostic
import org.rtkcollector.app.diagnostics.RuntimeDiagnostics
import org.rtkcollector.core.capture.CaptureEventSink
import org.rtkcollector.core.capture.CaptureEvent
import org.rtkcollector.core.capture.CaptureRuntime
import org.rtkcollector.core.capture.RawRecorder
import org.rtkcollector.core.session.SessionWriters
import org.rtkcollector.core.transport.SerialTransport
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DiagnosticCaptureLoadTest {
    @Test
    fun receiverCaptureCompletesWhileJournalStorageIsHeld(@TempDir root: Path) {
        val schedule = DiagnosticLoadFixture.schedule()
        for (level in DiagnosticLevel.entries) {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val heldBytes = AtomicLong()
            val store = DiagnosticsStore(root.resolve(level.name).toFile())
            val observer = DiagnosticCaptureLoadTestObserver {
                entered.countDown()
                check(release.await(15, TimeUnit.SECONDS)) { "The capture isolation probe did not release storage" }
            }
            store.observeJournal = observer
            val diagnostics = RuntimeDiagnostics(store, level = { level }) { level != DiagnosticLevel.MINIMAL }
            val directory = root.resolve("${level.name}-capture")
            val executor = Executors.newFixedThreadPool(2)
            val first = schedule.first { it.kind == LoadInputKind.INCIDENT }
            val seen = hashSetOf(first.incident)
            var distinctOverflow = 0L
            var repeatsOverflow = 0L
            try {
                assertTrue(report(diagnostics, first, level))
                assertTrue(entered.await(5, TimeUnit.SECONDS), "The sink never started")
                val offered = executor.submit<Unit> {
                    schedule.asSequence().filter { it.kind == LoadInputKind.INCIDENT && it !== first }.forEach { input ->
                        val distinct = seen.add(input.incident)
                        if (!report(diagnostics, input, level)) {
                            if (distinct) distinctOverflow++ else repeatsOverflow++
                        }
                    }
                }
                val complete = executor.submit<Unit> {
                    CaptureProbe(directory) { size -> if (release.count > 0) heldBytes.addAndGet(size.toLong()) }.use { capture ->
                        schedule.filter { it.kind != LoadInputKind.INCIDENT }.forEach(capture::accept)
                    }
                }
                complete.get(5, TimeUnit.SECONDS)
                offered.get(5, TimeUnit.SECONDS)
                assertTrue(heldBytes.get() > 0, "No RX append was observed during the held write")
                assertEquals(DiagnosticLoadFixture.expectedStreams(schedule), streams(directory))
            } finally {
                release.countDown()
                executor.shutdownNow()
                assertTrue(diagnostics.flushForSnapshot())
                store.observeJournal = null
            }
            assertTrue(distinctOverflow > 0, "The held sink did not saturate diagnostic admission")
            assertTrue(observer.highWater.get() in 1..observer.capacity.get())
            assertEquals(DiagnosticLoadFixture.DISTINCT.toLong(), observer.distinctObserved.get() + distinctOverflow)
            assertEquals(DiagnosticLoadFixture.REPEATS.toLong(), observer.repeatsObserved.get() + repeatsOverflow)
            assertEquals(0L, observer.distinctWriteLost.get() + observer.repeatsWriteLost.get())
        }
    }

    @Test
    fun failedJournalWriteIsCountedWithoutStoppingCapture(@TempDir root: Path) {
        val schedule = DiagnosticLoadFixture.schedule()
        val store = DiagnosticsStore(root.resolve("application").toFile())
        val observer = DiagnosticCaptureLoadTestObserver { throw IOException("Injected diagnostic storage failure") }
        store.observeJournal = observer
        val level = DiagnosticLevel.VERBOSE
        val diagnostics = RuntimeDiagnostics(store, level = { level }) { true }
        val directory = root.resolve("capture")
        val measured = schedule.first { it.kind == LoadInputKind.INCIDENT }
        assertTrue(report(diagnostics, measured, level))
        CaptureProbe(directory).use { capture ->
            schedule.filter { it.kind != LoadInputKind.INCIDENT }.forEach(capture::accept)
        }
        // A flush's return can differ depending on whether the first write had
        // already failed before the barrier. A recorded failure is definitive.
        diagnostics.flushForSnapshot()
        assertTrue(observer.writeLost.await(5, TimeUnit.SECONDS))
        assertEquals(1L, observer.distinctWriteLost.get())
        assertFalse(store.status(true, false).droppedRecords > 0)
        assertEquals(DiagnosticLoadFixture.expectedStreams(schedule), streams(directory))
    }

    private fun report(diagnostics: RuntimeDiagnostics, input: LoadInput, level: DiagnosticLevel): Boolean =
        diagnostics.report(OperatorDiagnostic(
            DiagnosticCode.SWITCH_REFRESH_CASTER_FAILED, 1, input.incident, DiagnosticSeverity.ERROR,
            DiagnosticCause.TRANSPORT, 1_800_000_000_000L + input.relativeNs / 1_000_000L,
            input.relativeNs / 1_000_000L,
        ), level)

    private fun streams(directory: Path): Map<String, LoadFingerprint> = mapOf(
        "rx" to "receiver-rx.raw", "tx" to "tx-to-receiver.raw", "correction" to "correction-input.raw",
    ).mapValues { (_, name) ->
        val bytes = Files.readAllBytes(directory.resolve(name))
        LoadFingerprint(bytes.size.toLong(), DiagnosticLoadFixture.hex(MessageDigest.getInstance("SHA-256").digest(bytes)))
    }

    private class CaptureProbe(
        path: Path,
        private val timing: CaptureBoundaryTiming? = null,
        onAppend: (Int) -> Unit = {},
    ) : AutoCloseable {
        private val writers = SessionWriters.open(path)
        private val events = mutableListOf<CaptureEvent>()
        private var next = byteArrayOf()
        private val transport = object : SerialTransport {
            override var isOpen = false
                private set
            override fun open() { isOpen = true }
            override fun close() { isOpen = false }
            override fun readAvailable(maxBytes: Int) = next.also {
                check(it.size <= maxBytes)
                if (it.isNotEmpty()) timing?.readCompleted()
            }
            override fun write(bytes: ByteArray) = Unit
        }
        private val recorder = object : RawRecorder {
            override fun appendReceiverBytes(bytes: ByteArray) {
                val entered = if (timing != null) System.nanoTime() else 0L
                writers.appendReceiverRx(bytes)
                timing?.appendCompleted(entered)
                onAppend(bytes.size)
            }
            override fun appendTransmittedBytes(bytes: ByteArray) = writers.appendTxToReceiver(bytes)
            override fun appendCorrectionInputBytes(bytes: ByteArray) = writers.appendCorrectionInput(bytes)
            override fun close() = writers.close()
        }
        private val capture = CaptureRuntime(transport, recorder, object : CaptureEventSink {
            override fun recordEvent(event: CaptureEvent) { events += event }
        }).also { it.open() }

        fun accept(event: LoadInput) {
            when (event.kind) {
                LoadInputKind.RX -> {
                    next = event.bytes
                    assertEquals(next.size, capture.readOnce(16_384))
                }
                LoadInputKind.TX -> capture.sendToReceiver(event.bytes)
                LoadInputKind.CORRECTION -> capture.injectCorrectionBytes(event.bytes)
                LoadInputKind.INCIDENT -> error("Diagnostics are not owned by the raw capture producer")
            }
        }

        override fun close() {
            capture.close()
            assertTrue(events.isEmpty(), "Unexpected capture errors: ${events.map(CaptureEvent::type)}")
        }
    }
}
