package org.rtkcollector.app.alarms

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class OfflineVoice(val id: String, val localeTag: String, val label: String)
internal data class SpeechEngineVoice(val voice: OfflineVoice, val installedOffline: Boolean)

internal enum class SpeechFailure { INVALID_REQUEST, TIMEOUT, ENGINE, INVALID_AUDIO }
internal sealed interface SpeechResult {
    class Ready(val clip: PrivateSpeechClip, val voice: OfflineVoice, val savedVoiceMissing: Boolean) : SpeechResult
    data class Unavailable(val savedVoiceMissing: Boolean) : SpeechResult
    data class Failed(val reason: SpeechFailure) : SpeechResult
}

internal class PrivateSpeechClip internal constructor(val file: File) : AutoCloseable {
    /** Dispose on the audio effect/cleanup lane, never on a capture or service-control loop. */
    override fun close() = discardSpeechFile(file)
}

internal interface AlarmSpeechEngine : AutoCloseable {
    fun voices(): List<SpeechEngineVoice>
    /** Set rate and voice, then return fresh metadata for the actual selected voice. */
    fun select(id: String, rate: Float): SpeechEngineVoice?
    /** Callback is asynchronous and may arrive on any thread, including after stop. */
    fun synthesize(text: String, file: File, id: String, complete: (String, Boolean) -> Unit): Boolean
    fun stop(): Boolean
}

/**
 * One instance per alarm effect owner. No caller performs engine or file work. Callbacks run
 * off-caller and must only post a result to the owning coordinator; they must never block.
 * Pending work is replaceable; replaced, cancelled and closed work do not deliver. An already
 * handed-off clip belongs to its recipient, including when its captured cue identity is stale.
 * Use unique attempts and recheck cue identity in the recipient before admitting playback.
 */
internal class AlarmSpeechRenderer(
    private val engine: AlarmSpeechEngine,
    private val directory: () -> File,
    private val appLocale: () -> Locale,
    private val likelyScript: (Locale) -> String = { it.script },
) : AutoCloseable {
    private sealed class Work(val timeout: () -> Unit) {
        val expiresAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READY_MS)
        val wake = CountDownLatch(1)
        var timer: ScheduledFuture<*>? = null
        var ended = false
        var file: File? = null
    }

    private class Request(
        val attempt: Long, val text: String, val voiceId: String?, val rate: Float,
        val done: (SpeechResult) -> Unit,
    ) : Work({ done(SpeechResult.Failed(SpeechFailure.TIMEOUT)) })

    private class Inventory(val deliver: (List<OfflineVoice>) -> Unit) : Work({ deliver(emptyList()) })

    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "alarm-tts-engine").apply { isDaemon = true } }
    private val deadlines = ScheduledThreadPoolExecutor(1) { Thread(it, "alarm-tts-deadline").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }
    private var active: Work? = null
    private var pending: Request? = null
    private var inventory: Inventory? = null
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

    fun prepare(attempt: Long, text: String, voiceId: String?, rate: Float, done: (SpeechResult) -> Unit) =
        synchronized(lock) {
            if (closed) return@synchronized
            pending?.let(::revokeLocked)
            pending = Request(attempt, text, voiceId, rate, done).also(::scheduleLocked)
            wakeWorkerLocked()
        }

    fun cancel(attempt: Long) {
        synchronized(lock) {
            pending?.takeIf { it.attempt == attempt }?.let(::revokeLocked)
            (active as? Request)?.takeIf { it.attempt == attempt }?.let(::revokeLocked)
        }
    }

    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        pending?.let(::revokeLocked)
        inventory?.let(::revokeLocked)
        active?.let(::revokeLocked)
        worker.execute { runCatching { engine.close() } }
        worker.shutdown()
        deadlines.shutdown()
    }

    private fun scheduleLocked(work: Work) {
        work.timer = deadlines.schedule({
            val file = synchronized(lock) {
                if (!endLocked(work)) return@schedule
                work.file
            }
            file?.let(::discardSpeechFile)
            if (synchronized(lock) { !closed }) runCatching(work.timeout)
        }, work.expiresAt - System.nanoTime(), TimeUnit.NANOSECONDS)
    }

    private fun revokeLocked(work: Work) {
        if (endLocked(work)) work.file?.let { file -> deadlines.execute { discardSpeechFile(file) } }
    }

    private fun endLocked(work: Work): Boolean {
        if (work.ended) return false
        work.ended = true
        if (inventory === work) inventory = null
        if (pending === work) pending = null
        work.timer?.cancel(false)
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
                            if (finishInTime(work)) runCatching { work.deliver(voices) }
                        }
                    }
                } finally {
                    synchronized(lock) { active = null }
                }
            }
        }
    }

    private fun withinDeadline(work: Work): Boolean = System.nanoTime() - work.expiresAt < 0

    private fun live(work: Work): Boolean = synchronized(lock) { !work.ended && withinDeadline(work) }

    private fun finishInTime(work: Work): Boolean = synchronized(lock) {
        withinDeadline(work) && endLocked(work)
    }

    private fun localVoices(): List<OfflineVoice> =
        if (engineFailed) emptyList() else engine.voices().filter { it.installedOffline }.map { it.voice }

    private fun render(request: Request) {
        var file: File? = null
        var stop = false
        val completed = AtomicReference<Boolean>()
        val result = runCatching {
            if (!live(request)) return
            val rate = request.rate
            if (request.text.isBlank() || request.text.length > 180 || !rate.isFinite() ||
                rate !in 0.5f..2f || abs(rate * 10 - (rate * 10).roundToInt()) > 0.0001f
            ) return@runCatching SpeechResult.Failed(SpeechFailure.INVALID_REQUEST)

            val voices = localVoices()
            val saved = voices.firstOrNull { it.id == request.voiceId }
            val missing = request.voiceId != null && saved == null
            val locale = appLocale()
            val selected = saved ?: voices.filter { compatible(locale, Locale.forLanguageTag(it.localeTag)) }
                .minWithOrNull(compareBy({ it.localeTag != locale.toLanguageTag() }, { it.id }))
                ?: return@runCatching SpeechResult.Unavailable(missing)
            if (!live(request)) return
            val actual = engine.select(selected.id, rate)
            if (actual?.installedOffline != true || actual.voice.id != selected.id ||
                !compatible(Locale.forLanguageTag(selected.localeTag), Locale.forLanguageTag(actual.voice.localeTag))
            ) return@runCatching SpeechResult.Unavailable(missing)

            if (!live(request)) return
            val output = createFile()
            file = output
            val admitted = synchronized(lock) {
                if (request.ended || !withinDeadline(request)) false else {
                    request.file = output
                    true
                }
            }
            if (!admitted) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
            val id = UUID.randomUUID().toString()
            if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
            stop = true
            if (!engine.synthesize(request.text, output, id) { callbackId, ok ->
                    if (callbackId == id && completed.compareAndSet(null, ok)) request.wake.countDown()
                }
            ) return@runCatching SpeechResult.Failed(SpeechFailure.ENGINE)
            request.wake.await()
            if (!live(request)) return@runCatching SpeechResult.Failed(SpeechFailure.TIMEOUT)
            val ok = completed.get()
            if (ok == true) stop = false
            when {
                ok != true -> SpeechResult.Failed(SpeechFailure.ENGINE)
                !validSpeechFile(output) -> SpeechResult.Failed(SpeechFailure.INVALID_AUDIO)
                else -> SpeechResult.Ready(PrivateSpeechClip(output), actual.voice, missing)
            }
        }.getOrElse { SpeechResult.Failed(SpeechFailure.ENGINE) }

        val deliver = finishInTime(request)
        if (!deliver || result !is SpeechResult.Ready) file?.let(::discardSpeechFile)
        if (deliver) {
            val accepted = runCatching { request.done(result) }.isSuccess
            if (!accepted && result is SpeechResult.Ready) result.clip.close()
        }
        if (stop && !runCatching { engine.stop() }.getOrDefault(false)) engineFailed = true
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
