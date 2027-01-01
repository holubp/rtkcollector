package org.rtkcollector.app.recording

import com.sun.management.OperatingSystemMXBean
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.LockSupport

/** Owned by the measured receiver reader; snapshots are taken after its future completes. */
internal class CaptureBoundaryTiming {
    val appendNs = ArrayList<Long>(440)
    val interReadNs = ArrayList<Long>(439)
    private var lastRead: Long? = null

    fun readCompleted() {
        val now = System.nanoTime()
        lastRead?.let { interReadNs += now - it }
        lastRead = now
    }

    fun appendCompleted(entered: Long) {
        appendNs += System.nanoTime() - entered
    }
}

/** Hosted HotSpot worker only. Unsupported counters fail instead of reporting zero. */
internal class HostResourceMeter {
    private val threads = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        ?: error("Hosted JVM does not expose allocation counters")
    private val os = ManagementFactory.getOperatingSystemMXBean() as? OperatingSystemMXBean
        ?: error("Hosted JVM does not expose process CPU counters")

    init {
        check(threads.isThreadAllocatedMemorySupported)
        if (!threads.isThreadAllocatedMemoryEnabled) threads.isThreadAllocatedMemoryEnabled = true
    }

    data class Sample(val wallNs: Long, val cpuNs: Long, val allocatedBytes: Long) {
        fun since(before: Sample) = Sample(
            (wallNs - before.wallNs).also { check(it > 0) },
            (cpuNs - before.cpuNs).also { check(it >= 0) },
            (allocatedBytes - before.allocatedBytes).also { check(it >= 0) },
        )
    }

    fun sample(): Sample = Sample(System.nanoTime(),
        os.processCpuTime.also { check(it >= 0) },
        // Total includes workers created or retired within the measured window.
        threads.totalThreadAllocatedBytes.also { check(it >= 0) })
}

internal fun waitForCaptureSchedule(targetNs: Long) {
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException("Timed capture task interrupted")
        val remaining = targetNs - System.nanoTime()
        if (remaining <= 0L) return
        LockSupport.parkNanos(remaining.coerceAtMost(TimeUnit.SECONDS.toNanos(1)))
    }
}
