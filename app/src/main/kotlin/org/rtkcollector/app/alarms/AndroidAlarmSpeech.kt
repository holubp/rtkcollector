package org.rtkcollector.app.alarms

import android.content.Context
import android.icu.util.ULocale
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.system.ErrnoException
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/** Keep one renderer for the alarm effect owner; share it with preview instead of rebinding on failure. */
internal fun androidAlarmSpeechRenderer(context: Context): AlarmSpeechRenderer {
    val app = context.applicationContext
    val resources = context.resources
    // Keep the configuration context for app language (which can differ from the system locale).
    return AlarmSpeechRenderer(
        AndroidAlarmSpeechEngine(app),
        { File(app.cacheDir, "alarm-speech") },
        { resources.configuration.locales[0] },
        { ULocale.addLikelySubtags(ULocale.forLocale(it)).script },
    )
}

internal fun isInstalledOfflineAlarmVoice(voice: Voice): Boolean =
    !voice.isNetworkConnectionRequired &&
        voice.features?.let { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it } == true

private class AndroidAlarmSpeechEngine(private val app: Context) : AlarmSpeechEngine {
    override val supportsBoundedSynthesis: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !proxyUnavailable

    private class Rendering(
        val id: String,
        val proxy: BoundedAlarmSpeechProxy,
        val complete: (String, Boolean) -> Unit,
    ) {
        val finished = AtomicBoolean()
    }

    private data class Candidate(val metadata: SpeechEngineVoice, val platform: Voice)

    private var tts: TextToSpeech? = null
    private var initializationStarted = false
    private var listenerReady = false
    private var verified: Candidate? = null
    private var proxyUnavailable = false
    private var proxyThread: HandlerThread? = null
    private var lastRelease: CountDownLatch? = null
    private val initialized = CountDownLatch(1)
    private var initStatus = TextToSpeech.ERROR
    private val rendering = AtomicReference<Rendering>()
    private val listener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String) = Unit
        override fun onDone(utteranceId: String) = finish(utteranceId, true)
        @Deprecated("Required by Android's UtteranceProgressListener")
        override fun onError(utteranceId: String) = finish(utteranceId, false)
        override fun onError(utteranceId: String, errorCode: Int) = finish(utteranceId, false)
        override fun onStop(utteranceId: String, interrupted: Boolean) = finish(utteranceId, false)
    }

    private fun finish(id: String, ok: Boolean) {
        val current = rendering.get()?.takeIf { it.id == id } ?: return
        if (current.finished.compareAndSet(false, true)) {
            current.proxy.seal(ok)
            current.complete(id, ok)
        }
    }

    private fun ready(): TextToSpeech? {
        val client = tts ?: run {
            if (initializationStarted) return null
            initializationStarted = true
            TextToSpeech(app, { status ->
                initStatus = status
                initialized.countDown()
            }).also { tts = it }
        }
        if (!initialized.await(AlarmSpeechRenderer.READY_MS, TimeUnit.MILLISECONDS) ||
            initStatus != TextToSpeech.SUCCESS
        ) return null
        if (!listenerReady) {
            listenerReady = client.setOnUtteranceProgressListener(listener) == TextToSpeech.SUCCESS
        }
        return client.takeIf { listenerReady }
    }

    override fun voices(): List<SpeechEngineVoice> {
        val client = ready() ?: return emptyList()
        return catalog(client).map { it.metadata }
    }

    override fun select(id: String, rate: Float): SpeechEngineVoice? {
        verified = null
        val client = ready() ?: return null
        // Never call setLanguage or setVoice on missing voice data; engines may attempt installs.
        val candidate = catalog(client).singleOrNull { it.metadata.voice.id == id } ?: return null
        if (client.setSpeechRate(rate) != TextToSpeech.SUCCESS ||
            client.setVoice(candidate.platform) != TextToSpeech.SUCCESS
        ) return null
        val selected = client.voice ?: return null
        if (!isInstalledOfflineAlarmVoice(selected) || selected != candidate.platform) return null
        verified = candidate
        return candidate.metadata
    }

    override fun synthesize(
        text: String, file: File, id: String, admission: SpeechAdmission, complete: (String, Boolean) -> Unit,
    ): SpeechSubmission {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || proxyUnavailable) return SpeechSubmission.UNSUPPORTED_PLATFORM
        return submitBounded(text, id, admission, complete)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun submitBounded(
        text: String, id: String, admission: SpeechAdmission, complete: (String, Boolean) -> Unit,
    ): SpeechSubmission {
        val client = tts ?: return SpeechSubmission.REJECTED
        val expected = verified ?: return SpeechSubmission.VOICE_CHANGED
        verified = null
        // Never accumulate proxy registrations if an engine retains a remote descriptor.
        if (lastRelease?.await(AlarmSpeechRenderer.READY_MS, TimeUnit.MILLISECONDS) == false ||
            !admission.isLive()
        ) return SpeechSubmission.REVOKED

        val released = CountDownLatch(1)
        val proxy = BoundedAlarmSpeechProxy(admission::isLive, released::countDown)
        val current = Rendering(id, proxy, complete)
        val descriptor = try {
            val storage = checkNotNull(app.getSystemService(StorageManager::class.java))
            val thread = proxyThread ?: HandlerThread("alarm-tts-proxy").also {
                proxyThread = it
                it.start()
            }
            storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_WRITE_ONLY, proxy, Handler(thread.looper))
        } catch (_: Exception) {
            proxyUnavailable = true
            proxyThread?.quitSafely()
            proxyThread = null
            return SpeechSubmission.UNSUPPORTED_PLATFORM
        }
        lastRelease = released
        var accepted = false
        try {
            return descriptor.use {
                if (!admission.isLive()) return@use SpeechSubmission.REVOKED
                val catalogMatch = catalog(client).singleOrNull { it.metadata.voice.id == expected.metadata.voice.id }
                if (catalogMatch?.platform != expected.platform) return@use SpeechSubmission.VOICE_CHANGED
                val currentVoice = client.voice ?: return@use SpeechSubmission.VOICE_CHANGED
                if (!isInstalledOfflineAlarmVoice(currentVoice) || currentVoice != expected.platform
                ) return@use SpeechSubmission.VOICE_CHANGED
                if (!rendering.compareAndSet(null, current)) return@use SpeechSubmission.REJECTED
                val params = Bundle()
                // This is the last operation before the text-bearing call; never hold the renderer lock across Binder.
                if (!admission.trySubmit()) return@use SpeechSubmission.REVOKED
                accepted = client.synthesizeToFile(text, params, descriptor, id) == TextToSpeech.SUCCESS
                if (accepted) SpeechSubmission.ACCEPTED else SpeechSubmission.REJECTED
            }
        } finally {
            if (!accepted) {
                rendering.compareAndSet(current, null)
                proxy.seal(false)
            }
        }
    }

    override fun materialize(file: File): Boolean = rendering.getAndSet(null)?.proxy?.writeTo(file) == true

    override fun stop(): Boolean {
        rendering.getAndSet(null)?.proxy?.seal(false)
        return tts?.stop() == TextToSpeech.SUCCESS
    }

    override fun close() {
        rendering.getAndSet(null)?.proxy?.seal(false)
        proxyThread?.quitSafely()
        tts?.shutdown()
        tts = null
    }

    private fun catalog(client: TextToSpeech): List<Candidate> =
        offlineAlarmVoiceCatalog(client.defaultEngine, client.engines.map { it.name }, client.voices.orEmpty())
            .map { (voice, metadata) -> Candidate(SpeechEngineVoice(metadata, true), voice) }
}

/**
 * An opaque catalog token, not a bound package ID. The public API exposes the reported default,
 * visible engine packages and the connected service's reported voices. The package-taking TTS
 * constructor requests an engine but can fall back; init success does not report which bound.
 * A separate package-specific data check or explicit service connection identifies only that
 * check or connection, not this TTS session. The platform synthesis Binder interface is hidden.
 *
 * A changed reported default, visible package set or eligible voice catalog invalidates the
 * token. Engines with identical observations are indistinguishable; a matching token attests
 * to neither package provenance nor truthful offline behavior by a third-party engine.
 * The picker can present reported voices without naming a bound package. A strict provenance
 * mode would need to disable this path or use a separately controlled offline backend.
 */
internal fun offlineAlarmVoiceCatalog(
    enginePreference: String?, visibleEngines: List<String>, voices: Set<Voice>,
): Map<Voice, OfflineVoice> {
    val nameCounts = voices.groupingBy { it.name }.eachCount()
    val eligible = voices.filter {
        it.name.isNotBlank() && it.locale.language.isNotBlank() && nameCounts[it.name] == 1 &&
            isInstalledOfflineAlarmVoice(it)
    }.sortedBy { it.name }
    val catalogDigest = fingerprint {
        writeUTF(enginePreference.orEmpty())
        val engines = visibleEngines.distinct().sorted()
        writeInt(engines.size)
        engines.forEach { writeUTF(it) }
        writeInt(eligible.size)
        eligible.forEach { voice ->
            writeUTF(voice.name)
            writeUTF(voice.locale.toLanguageTag())
            writeInt(voice.quality)
            writeInt(voice.latency)
            val features = voice.features.orEmpty().sorted()
            writeInt(features.size)
            features.forEach { writeUTF(it) }
        }
    }
    return eligible.associateWith { voice ->
        val id = "tts-v2:" + fingerprint { writeUTF(catalogDigest); writeUTF(voice.name) }
        OfflineVoice(id, voice.locale.toLanguageTag(), "${voice.locale.getDisplayName(voice.locale)} (${voice.name})")
    }
}

private fun fingerprint(write: DataOutputStream.() -> Unit): String {
    val bytes = ByteArrayOutputStream()
    DataOutputStream(bytes).use { write(it) }
    return MessageDigest.getInstance("SHA-256").digest(bytes.toByteArray()).joinToString("") { "%02x".format(it) }
}

/** Seekable private RAM staging. The engine is never given a descriptor for the cache file. */
internal class BoundedAlarmSpeechProxy(
    private val live: () -> Boolean,
    private val released: () -> Unit,
) : ProxyFileDescriptorCallback() {
    private var bytes: ByteArray? = null
    private var extent = 0
    private var written = 0L
    private var sealed = false
    private var overflow = false

    @Synchronized override fun onGetSize(): Long {
        if (!live()) throw ErrnoException("alarm speech size", OsConstants.ECANCELED)
        return extent.toLong()
    }

    @Synchronized override fun onWrite(offset: Long, size: Int, data: ByteArray): Int {
        if (sealed || !live()) throw ErrnoException("alarm speech write", OsConstants.ECANCELED)
        if (offset < 0 || size < 0 || size > data.size) throw ErrnoException("alarm speech write", OsConstants.EINVAL)
        val cap = AlarmSpeechRenderer.MAX_BYTES
        if (overflow || offset > cap - size || written > cap - size) {
            overflow = true
            bytes = null
            throw ErrnoException("alarm speech write", OsConstants.EFBIG)
        }
        if (size == 0) return 0
        val target = bytes ?: ByteArray(cap.toInt()).also { bytes = it }
        data.copyInto(target, offset.toInt(), 0, size)
        extent = maxOf(extent, offset.toInt() + size)
        written += size
        return size
    }

    override fun onRelease() = released()

    @Synchronized fun seal(success: Boolean) {
        sealed = true
        if (!success || overflow) bytes = null
    }

    fun writeTo(file: File): Boolean {
        val (audio, size) = synchronized(this) {
            if (!sealed || !live()) return false
            val audio = bytes ?: return false
            bytes = null
            audio to extent
        }
        // Never recreate a slot which the cancellation lane has already removed.
        Files.newOutputStream(file.toPath(), StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
            .use { it.write(audio, 0, size) }
        return true
    }
}
