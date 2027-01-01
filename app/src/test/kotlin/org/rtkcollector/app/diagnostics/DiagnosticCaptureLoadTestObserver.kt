package org.rtkcollector.app.diagnostics

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal class DiagnosticCaptureLoadTestObserver(
    private val captureOwner: AtomicLong = AtomicLong(),
    private val diagnosticOwner: AtomicLong = AtomicLong(),
    private val beforeWrite: () -> Unit,
) : DiagnosticJournalObserver {
    val capacity = AtomicInteger()
    val highWater = AtomicInteger()
    val rotations = AtomicInteger()
    val distinctObserved = AtomicLong()
    val repeatsObserved = AtomicLong()
    val distinctWriteLost = AtomicLong()
    val repeatsWriteLost = AtomicLong()
    val writeLost = CountDownLatch(1)
    val diagnosticWaits = AtomicInteger()
    val captureSinkEntries = AtomicInteger()

    override fun admitted(occupancy: Int, capacity: Int) {
        this.capacity.set(capacity)
        highWater.accumulateAndGet(occupancy, ::maxOf)
    }

    override fun beforeAppend() {
        checkProducerThread()
        beforeWrite()
    }

    override fun waitingForSnapshot() = checkProducerThread()

    private fun checkProducerThread() {
        val caller = Thread.currentThread().id
        if (caller == diagnosticOwner.get()) diagnosticWaits.incrementAndGet()
        if (caller == captureOwner.get()) captureSinkEntries.incrementAndGet()
    }

    override fun rotated() { rotations.incrementAndGet() }

    override fun written(batch: DiagnosticBatch, persisted: Boolean) {
        if (batch.additional == 0L) {
            (if (persisted) distinctObserved else distinctWriteLost).incrementAndGet()
        } else {
            (if (persisted) repeatsObserved else repeatsWriteLost).addAndGet(batch.additional)
        }
        if (!persisted) writeLost.countDown()
    }
}
