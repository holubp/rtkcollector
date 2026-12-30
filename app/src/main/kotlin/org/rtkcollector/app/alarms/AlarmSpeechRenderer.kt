package org.rtkcollector.app.alarms

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class OfflineVoice(val id: String, val localeTag: String, val label: String)
internal data class SpeechEngineVoice(val voice: OfflineVoice, val installedOffline: Boolean)

internal enum class SpeechFailure { INVALID_REQUEST, TIMEOUT, ENGINE, INVALID_AUDIO, UNSUPPORTED_PLATFORM }

/** Readiness cutoff on the monotonic nano clock, independent of renderer callbacks. */
internal class SpeechDeadline private constructor(private val expiresAtNanos: Long, private val nanos: () -> Long) {
    fun remainingNanos(): Long = (expiresAtNanos - nanos()).coerceAtLeast(0)
    fun isExpired(): Boolean = remainingNanos() == 0L
    fun after(millis: Long): SpeechDeadline = SpeechDeadline(nanos() + TimeUnit.MILLISECONDS.toNanos(millis), nanos)

    companion object {
        fun start(nanos: () -> Long = System::nanoTime): SpeechDeadline =
            SpeechDeadline(nanos() + TimeUnit.MILLISECONDS.toNanos(AlarmSpeechRenderer.READY_MS), nanos)
    }
}

/** Managed speech can be ready during a finite opening/other clip without starting its playback deadline. */
internal class QueuedAlarmSpeech(
    val synthesisDeadline: SpeechDeadline,
    val readyUntil: SpeechDeadline = synthesisDeadline,
) : AutoCloseable {
    private val receipt = AlarmSpeechReceipt(readyUntil)

    fun deliver(result: SpeechResult) = receipt.deliver(result)
    fun poll(): SpeechResult? {
        receipt.poll()?.let { return it }
        if (!synthesisDeadline.isExpired()) return null
        // A timely result can be queued even when the playback worker did not poll by the cutoff.
        return receipt.poll() ?: SpeechResult.Failed(SpeechFailure.TIMEOUT)
    }

    override fun close() = receipt.close()

    companion object {
        // Includes a full finite clip and a handoff, but still caps a WAV's time behind other cues.
        private const val QUEUE_LEASE_MS = 60_000L
        fun managed(deadline: SpeechDeadline = SpeechDeadline.start()) =
            QueuedAlarmSpeech(deadline, deadline.after(QUEUE_LEASE_MS))
    }
}

internal sealed interface SpeechResult {
    class Ready(
        val clip: PrivateSpeechClip,
        val voice: OfflineVoice,
        val savedVoiceMissing: Boolean,
        val deadline: SpeechDeadline,
    ) : SpeechResult
    data class Unavailable(val savedVoiceMissing: Boolean) : SpeechResult
    data class Failed(val reason: SpeechFailure) : SpeechResult
}

internal class PrivateSpeechClip internal constructor(val file: File, lease: SpeechDeadline) : AutoCloseable {
    private val revoked = AtomicBoolean()
    private val until = AtomicReference(lease)
    fun isRevoked(): Boolean = revoked.get()
    fun isExpired(): Boolean = until.get().isExpired()
    fun beginPlayback(): SpeechDeadline = until.updateAndGet { queued ->
        val playback = queued.after(AlarmSpeechRenderer.READY_MS)
        if (playback.remainingNanos() < queued.remainingNanos()) playback else queued
    }
    override fun close() { revoked.set(true) }
}

/** One replaceable process inventory. No renderer request holds a screen or its callback. */
internal class AlarmOfflineVoiceInventory {
    private val lock = Any()
    private var renderer: AlarmSpeechRenderer? = null
    private var revision = 0L
    private val catalog = MutableStateFlow<List<OfflineVoice>?>(null)
    val voices = catalog.asStateFlow()

    fun refresh(create: () -> AlarmSpeechRenderer) = synchronized(lock) {
        val source = renderer ?: create().also { renderer = it }
        val request = ++revision
        source.voices { result ->
            synchronized(lock) { if (revision == request) catalog.value = result }
        }
    }
}

internal interface AlarmSpeechEngine : AutoCloseable {
    val supportsBoundedSynthesis: Boolean get() = true
    fun voices(): List<SpeechEngineVoice>
    /** Set rate and voice, then return fresh metadata for the actual selected voice. */
    fun select(id: String, rate: Float): SpeechEngineVoice?
    /** Claim admission immediately before the text-bearing platform call. */
    fun synthesize(
        text: String, file: File, id: String, admission: SpeechAdmission, complete: (String, Boolean) -> Unit,
    ): SpeechSubmission
    /** Write completed bounded output on the engine worker, never on a descriptor callback. */
    fun materialize(file: File): Boolean
    fun stop(): Boolean
}

internal enum class SpeechSubmission { ACCEPTED, REJECTED, REVOKED, VOICE_CHANGED, UNSUPPORTED_PLATFORM }

internal interface SpeechAdmission {
    fun isLive(): Boolean
    fun trySubmit(): Boolean
}

/**
 * One instance per alarm effect owner. No caller performs engine or file work. Callbacks run
 * off-caller and must only post a result to the owning coordinator. Delivery is bounded:
 * if recipients fill both delivery workers and their queue, further deliveries are dropped.
 * Pending work is replaceable. Ready grants use of the path, not ownership of the file:
 * the renderer reclaims it on revocation or deadline, even after result delivery or media
 * handoff. An already-open reader can drain after unlink; the cue owner still gates playback.
 */
internal class AlarmSpeechRenderer(
    private val engine: AlarmSpeechEngine,
    private val directory: () -> File,
    private val appLocale: () -> Locale,
    private val likelyScript: (Locale) -> String = { it.script },
    private val discard: (File) -> Unit = ::discardSpeechFile,
) : AutoCloseable {
    private class Slot(val clip: PrivateSpeechClip) {
        val file get() = clip.file
        val discarded = CountDownLatch(1)
        var discardScheduled = false
    }

    private sealed class Work(val deadline: SpeechDeadline, val timeout: () -> Unit) {
        val wake = CountDownLatch(1)
        var timer: ScheduledFuture<*>? = null
        var ended = false
        var slot: Slot? = null
    }

    private class Request(
        val attempt: Long, val text: String, val voiceId: String?, val rate: Float,
        deadline: SpeechDeadline, val readyUntil: SpeechDeadline, val current: () -> Boolean, val revoked: () -> Boolean,
        val done: (SpeechResult) -> Unit,
    ) : Work(deadline, { done(SpeechResult.Failed(SpeechFailure.TIMEOUT)) })

    private class Inventory(val deliver: (List<OfflineVoice>) -> Unit) : Work(SpeechDeadline.start(), { deliver(emptyList()) })

    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "alarm-tts-engine").apply { isDaemon = true } }
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "alarm-tts-deadline").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    // Admission caps the number of slots, including those queued for a blocked cleanup.
    private val cleanup = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(MAX_SLOTS),
        ThreadFactory { Thread(it, "alarm-tts-cleanup").apply { isDaemon = true } },
    )
    private val deliveries = ThreadPoolExecutor(
        2, 2, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(2),
        ThreadFactory { Thread(it, "alarm-tts-result").apply { isDaemon = true } },
    )
    private var active: Work? = null
    private var pending: Request? = null
    private var inventory: Inventory? = null
    // At most the jobs accepted by the bounded delivery executor, until callback entry.
    private val awaitingDelivery = mutableSetOf<Work>()
    private val ready = mutableMapOf<Request, Slot>()
    private var readyWatch: ScheduledFuture<*>? = null
    private var ownedSlots = 0
    private var latestDisposal: Slot? = null
    private var running = false
    private var closed = false
    // Engine and cache state are worker-confined, even after a timeout.
    private var engineFailed = false
    private var cache: File? = null

    fun voices(deliver: (List<OfflineVoice>) -> Unit) = synchronized(lock) {
        if (closed) return@synchronized
        inventory?.let(::revokeLocked)
        inventory = Inventory(deliver).also(::scheduleLocked)
        wakeWorkerLocked()
    }

    fun prepare(attempt: Long, text: String, voiceId: String?, rate: Float, done: (SpeechResult) -> Unit): SpeechDeadline =
        prepare(attempt, text, voiceId, rate, SpeechDeadline.start(), done)

    fun prepare(
        attempt: Long, text: String, voiceId: String?, rate: Float, deadline: SpeechDeadline,
        done: (SpeechResult) -> Unit,
    ): SpeechDeadline = prepare(attempt, text, voiceId, rate, deadline, { true }, done)

    fun prepare(
        attempt: Long, text: String, voiceId: String?, rate: Float, deadline: SpeechDeadline,
        current: () -> Boolean, done: (SpeechResult) -> Unit,
    ): SpeechDeadline = prepare(attempt, text, voiceId, rate, deadline, current, { false }, done = done)

    /** [revoked] is a memory-only fence: no platform calls or service locks on the deadline lane. */
    fun prepare(
        attempt: Long, text: String, voiceId: String?, rate: Float, deadline: SpeechDeadline,
        current: () -> Boolean, revoked: () -> Boolean, readyUntil: SpeechDeadline = deadline,
        done: (SpeechResult) -> Unit,
    ): SpeechDeadline =
        synchronized(lock) {
            if (!closed) {
                val request = Request(attempt, text, voiceId, rate, deadline, readyUntil, current, revoked, done)
                if (deadline.isExpired()) {
                    endLocked(request)
                    publishLocked(request, request.timeout)
                } else {
                    pending?.let(::revokeLocked)
                    pending = request.also(::scheduleLocked)
                    wakeWorkerLocked()
                }
            }
            deadline
        }

    fun cancel(attempt: Long) {
        synchronized(lock) {
            pending?.takeIf { it.attempt == attempt }?.let(::revokeLocked)
            (active as? Request)?.takeIf { it.attempt == attempt }?.let(::revokeLocked)
            val waiting = awaitingDelivery.filterIsInstance<Request>().filter { it.attempt == attempt }
            waiting.forEach(::retireDeliveryLocked)
            ready.keys.filter { it.attempt == attempt }.forEach(::retireReadyLocked)
        }
    }

    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        pending?.let(::revokeLocked)
        inventory?.let(::revokeLocked)
        active?.let(::revokeLocked)
        awaitingDelivery.forEach { it.timer?.cancel(false) }
        awaitingDelivery.clear()
        ready.keys.toList().forEach(::retireReadyLocked)
        readyWatch?.cancel(false)
        worker.execute {
            cleanup.shutdown()
            runCatching { engine.close() }
        }
        worker.shutdown()
        deadlines.shutdown()
        deliveries.shutdown()
    }

    private fun scheduleLocked(work: Work) {
        work.timer = deadlines.schedule({
            synchronized(lock) {
                if (endLocked(work)) {
                    publishLocked(work, work.timeout)
                    work.slot?.let(::discardLocked)
                } else {
                    (work as? Request)?.let(::retireReadyLocked)
                }
            }
        }, work.deadline.remainingNanos(), TimeUnit.NANOSECONDS)
    }

    private fun revokeLocked(work: Work) {
        if (endLocked(work)) work.slot?.let(::discardLocked)
    }

    private fun retireDeliveryLocked(work: Work) {
        work.timer?.cancel(false)
        awaitingDelivery.remove(work)
        (work as? Request)?.let(::retireReadyLocked)
    }

    private fun retireReadyLocked(request: Request) {
        val slot = ready.remove(request) ?: return
        request.timer?.cancel(false)
        discardLocked(slot)
    }

    private fun watchReadyLocked() {
        if (readyWatch != null || ready.isEmpty()) return
        // Only while a file is leased. Stop/preview replace atomics; no producer posts cleanup tasks.
        readyWatch = deadlines.schedule({
            synchronized(lock) {
                readyWatch = null
                reapReadyLocked()
                watchReadyLocked()
            }
        }, 25, TimeUnit.MILLISECONDS)
    }

    private fun reapReadyLocked() {
        ready.toList().forEach { (request, slot) ->
            if (slot.clip.isExpired()) retireReadyLocked(request)
            else if (slot.clip.isRevoked() || request.revoked()) retireDeliveryLocked(request)
        }
    }

    private fun discardLocked(slot: Slot) {
        if (slot.discardScheduled) return
        slot.discardScheduled = true
        slot.clip.close()
        latestDisposal = slot
        cleanup.execute {
            try {
                runCatching { discard(slot.file) }
            } finally {
                synchronized(lock) { ownedSlots-- }
                slot.discarded.countDown()
            }
        }
    }

    private fun publishLocked(work: Work, deliver: () -> Unit): Boolean {
        if (closed) return false
        awaitingDelivery.add(work)
        return try {
            deliveries.execute {
                val callback = synchronized(lock) {
                    if (!awaitingDelivery.remove(work)) return@execute
                    if (work.deadline.isExpired()) {
                        (work as? Request)?.let(::retireReadyLocked)
                        work.timeout
                    } else if (work is Request && work.revoked()) {
                        retireReadyLocked(work)
                        return@execute
                    } else deliver
                }
                if (runCatching(callback).isFailure && callback === deliver && work is Request) {
                    synchronized(lock) { retireReadyLocked(work) }
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            retireDeliveryLocked(work)
            false
        }
    }

    private fun endLocked(work: Work, keepTimer: Boolean = false): Boolean {
        if (work.ended) return false
        work.ended = true
        if (inventory === work) inventory = null
        if (pending === work) pending = null
        if (!keepTimer) work.timer?.cancel(false)
        work.wake.countDown()
        return true
    }

    private fun wakeWorkerLocked() {
        if (running) return
        running = true
        worker.execute {
            while (true) {
                val work = synchronized(lock) {
                    val next: Work? = pending ?: inventory
                    if (next == null || closed) {
                        running = false
                        return@execute
                    }
                    active = next
                    if (next === pending) pending = null else inventory = null
                    next
                }
                try {
                    when (work) {
                        is Request -> render(work)
                        is Inventory -> {
                            val voices = if (live(work)) runCatching { localVoices() }.getOrDefault(emptyList())
                                else emptyList()
                            synchronized(lock) {
                                if (withinDeadline(work) && endLocked(work)) publishLocked(work, { work.deliver(voices) })
                            }
                        }
                    }
                } finally {
                    synchronized(lock) { active = null }
                }
            }
        }
    }

    private fun withinDeadline(work: Work): Boolean = !work.deadline.isExpired()

    private fun liveLocked(work: Work): Boolean =
        !work.ended && withinDeadline(work) && (work as? Request)?.revoked?.invoke() != true

    private fun live(work: Work): Boolean =
        synchronized(lock) { liveLocked(work) } && (work as? Request)?.current?.invoke() != false

    private fun localVoices(): List<OfflineVoice> =
        if (engineFailed || !engine.supportsBoundedSynthesis) emptyList()
        else engine.voices().filter { it.installedOffline }.map { it.voice }

    private fun render(request: Request) {
        var slot: Slot? = null
        var submitted = false
        val completed = AtomicReference<Boolean>()
        val admission = object : SpeechAdmission {
            override fun isLive() = live(request)
            override fun trySubmit(): Boolean {
                // Service cue checks must not hold the renderer's deadline/cleanup lock.
                if (!live(request)) return false
                return synchronized(lock) {
                    if (submitted || !liveLocked(request)) false
                    else {
                        submitted = true
                        true
                    }
                }
            }
        }
        val result = runCatching {
            if (!live(request)) return
            val rate = request.rate
            if (request.text.isBlank() || request.text.length > 180 || !rate.isFinite() ||
                rate !in 0.5f..2f || abs(rate * 10 - (rate * 10).roundToInt()) > 0.0001f
            ) return@runCatching SpeechResult.Failed(SpeechFailure.INVALID_REQUEST)

            if (!engine.supportsBoundedSynthesis) return@runCatching SpeechResult.Failed(SpeechFailure.UNSUPPORTED_PLATFORM)
            val locale = appLocale()
            var failedVoice: String? = null
            var missing = false
            // A re-enumerated, compatible local fallback is allowed once, before text submission.
            repeat(2) {
                if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                val voices = localVoices().filter { it.id != failedVoice }
                val saved = voices.firstOrNull { it.id == request.voiceId }
                missing = request.voiceId != null && saved == null
                val selected = saved ?: voices.filter { compatible(locale, Locale.forLanguageTag(it.localeTag)) }
                    .minWithOrNull(compareBy({ it.localeTag != locale.toLanguageTag() }, { it.id }))
                    ?: return@runCatching SpeechResult.Unavailable(missing)

                if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                val actual = engine.select(selected.id, rate)
                if (actual?.installedOffline != true || actual.voice.id != selected.id ||
                    actual.voice.localeTag != selected.localeTag
                ) {
                    failedVoice = selected.id
                    missing = missing || saved != null
                    return@repeat
                }
                if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                // A stuck cleanup lane cannot accumulate staging files or stop independent deadlines.
                synchronized(lock) {
                    reapReadyLocked()
                    latestDisposal
                }?.discarded?.await()
                if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                val output = slot?.file ?: run {
                    if (synchronized(lock) { ownedSlots >= MAX_SLOTS })
                        return@runCatching SpeechResult.Failed(SpeechFailure.ENGINE)
                    val created = Slot(PrivateSpeechClip(createFile(), request.readyUntil))
                    slot = created
                    synchronized(lock) {
                        ownedSlots++
                        request.slot = created
                    }
                    if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                    created.file
                }
                val id = UUID.randomUUID().toString()
                val submission = engine.synthesize(request.text, output, id, admission) { callbackId, ok ->
                    if (callbackId == id && completed.compareAndSet(null, ok)) request.wake.countDown()
                }
                when (submission) {
                    SpeechSubmission.UNSUPPORTED_PLATFORM -> return@runCatching SpeechResult.Failed(SpeechFailure.UNSUPPORTED_PLATFORM)
                    SpeechSubmission.REVOKED -> return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                    SpeechSubmission.REJECTED -> return@runCatching SpeechResult.Failed(SpeechFailure.ENGINE)
                    SpeechSubmission.VOICE_CHANGED -> {
                        if (submitted) return@runCatching SpeechResult.Failed(SpeechFailure.ENGINE)
                        failedVoice = selected.id
                        missing = missing || saved != null
                        return@repeat
                    }
                    SpeechSubmission.ACCEPTED -> if (!submitted) return@runCatching SpeechResult.Failed(SpeechFailure.ENGINE)
                }
                request.wake.await()
                if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
                return@runCatching when {
                    completed.get() != true -> SpeechResult.Failed(SpeechFailure.ENGINE)
                    !engine.materialize(output) || !validSpeechFile(output) -> SpeechResult.Failed(SpeechFailure.INVALID_AUDIO)
                    else -> SpeechResult.Ready(checkNotNull(slot).clip, actual.voice, missing, request.readyUntil)
                }
            }
            SpeechResult.Unavailable(missing)
        }.getOrElse { SpeechResult.Failed(SpeechFailure.ENGINE) }

        val dispose = synchronized(lock) {
            val readySlot = slot.takeIf { result is SpeechResult.Ready }
            val delivered = liveLocked(request) &&
                endLocked(request, keepTimer = readySlot != null && request.readyUntil === request.deadline) && run {
                if (readySlot != null) ready[request] = readySlot
                publishLocked(request) { request.done(result) }.also { watchReadyLocked() }
            }
            if (delivered && result is SpeechResult.Ready) null else slot?.also(::discardLocked)
        }
        if (submitted && (completed.get() != true || result !is SpeechResult.Ready) &&
            !runCatching { engine.stop() }.getOrDefault(false)
        ) engineFailed = true
        dispose?.discarded?.await()
    }

    private fun createFile(): File {
        val root = cache ?: directory().also { dir ->
            check(dir.isDirectory || dir.mkdirs())
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            dir.listFiles()?.filter { it.isDirectory && it.name.startsWith(CLIP_PREFIX) && it.lastModified() < cutoff }
                ?.forEach { discardSpeechFile(File(it, CLIP_NAME)) }
            cache = dir
        }
        val slot = Files.createTempDirectory(root.toPath(), CLIP_PREFIX).toFile()
        return File(slot, CLIP_NAME).also {
            try {
                check(it.createNewFile())
            } catch (e: Exception) {
                discardSpeechFile(it)
                throw e
            }
        }
    }

    private fun compatible(preferred: Locale, candidate: Locale): Boolean {
        if (preferred.language.isEmpty() || preferred.language != candidate.language) return false
        val left = likelyScript(preferred)
        val right = likelyScript(candidate)
        return left.isEmpty() || right.isEmpty() || left == right
    }

    companion object {
        internal const val READY_MS = 3_000L
        internal const val MAX_BYTES = 4L * 1024 * 1024
        private const val MAX_SLOTS = 3
        private const val CLIP_PREFIX = "clip-"
        private const val CLIP_NAME = "speech.wav"
    }
}

private fun discardSpeechFile(file: File) {
    runCatching { file.delete(); file.parentFile?.delete() }
}

private fun validSpeechFile(file: File): Boolean {
    if (!file.isFile || file.length() !in 44..AlarmSpeechRenderer.MAX_BYTES) return false
    return RandomAccessFile(file, "r").use { input ->
        fun u32() = Integer.reverseBytes(input.readInt()).toLong() and 0xffffffffL
        if (input.readInt() != 0x52494646 || u32() + 8 != input.length() || input.readInt() != 0x57415645) {
            return@use false
        }
        var alignment = 0
        while (input.filePointer + 8 <= input.length()) {
            val tag = input.readInt()
            val size = u32()
            val end = input.filePointer + size
            if (end > input.length()) return@use false
            when (tag) {
                0x666d7420 -> { // fmt
                    if (size < 16) return@use false
                    fun u16() = java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
                    val format = u16()
                    val channels = u16()
                    val sampleRate = u32()
                    val byteRate = u32()
                    alignment = u16()
                    val bits = u16()
                    if (format !in setOf(1, 3) || channels !in 1..2 || sampleRate == 0L ||
                        bits !in setOf(8, 16, 24, 32) || (format == 3 && bits != 32) ||
                        alignment != channels * bits / 8 || byteRate != sampleRate * alignment
                    ) return@use false
                }
                0x64617461 -> return@use alignment > 0 && size > 0 && size % alignment == 0L
            }
            input.seek(end + (size and 1L))
        }
        false
    }
}
