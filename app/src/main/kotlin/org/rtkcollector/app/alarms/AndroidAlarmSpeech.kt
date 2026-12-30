package org.rtkcollector.app.alarms

import android.content.Context
import android.icu.util.ULocale
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Construction does not resolve an engine, bind, enumerate voices, or touch the cache. */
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
    private class Rendering(val id: String, val complete: (String, Boolean) -> Unit) {
        val audioBytes = AtomicLong()
    }

    private var tts: TextToSpeech? = null
    private var listenerReady = false
    private var verified: Voice? = null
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

        override fun onAudioAvailable(utteranceId: String, audio: ByteArray) {
            val current = rendering.get()?.takeIf { it.id == utteranceId } ?: return
            // Count PCM while it arrives; the renderer also checks the final file including headers.
            if (current.audioBytes.addAndGet(audio.size.toLong()) > AlarmSpeechRenderer.MAX_BYTES - 44) {
                finish(utteranceId, false)
            }
        }
    }

    private fun finish(id: String, ok: Boolean) {
        val current = rendering.get()?.takeIf { it.id == id } ?: return
        if (rendering.compareAndSet(current, null)) current.complete(id, ok)
    }

    private fun ready(): TextToSpeech? {
        val client = tts ?: TextToSpeech(app, { status ->
            initStatus = status
            initialized.countDown()
        }).also { tts = it }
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
        val engine = client.defaultEngine ?: return emptyList()
        return client.voices.orEmpty().map { describe(engine, it) }
    }

    override fun select(id: String, rate: Float): SpeechEngineVoice? {
        verified = null
        val client = ready() ?: return null
        val engine = client.defaultEngine ?: return null
        // Never call setLanguage or setVoice on missing voice data; engines may attempt installs.
        val candidate = client.voices.orEmpty().firstOrNull {
            isInstalledOfflineAlarmVoice(it) && describe(engine, it).voice.id == id
        } ?: return null
        if (client.setSpeechRate(rate) != TextToSpeech.SUCCESS ||
            client.setVoice(candidate) != TextToSpeech.SUCCESS
        ) return null
        val selected = client.voice ?: return null
        if (!isInstalledOfflineAlarmVoice(selected) ||
            selected.name != candidate.name || selected.locale != candidate.locale
        ) return null
        verified = selected
        return describe(engine, selected)
    }

    override fun synthesize(
        text: String, file: File, id: String, complete: (String, Boolean) -> Unit,
    ): Boolean {
        val client = tts ?: return false
        val expected = verified ?: return false
        verified = null
        val currentVoice = client.voice ?: return false
        if (!isInstalledOfflineAlarmVoice(currentVoice) ||
            currentVoice.name != expected.name || currentVoice.locale != expected.locale
        ) return false
        val current = Rendering(id, complete)
        if (!rendering.compareAndSet(null, current)) return false
        if (client.synthesizeToFile(text, Bundle(), file, id) == TextToSpeech.SUCCESS) return true
        rendering.compareAndSet(current, null)
        return false
    }

    override fun stop(): Boolean {
        rendering.set(null)
        return tts?.stop() == TextToSpeech.SUCCESS
    }

    override fun close() {
        rendering.set(null)
        tts?.shutdown()
        tts = null
    }

    private fun describe(engine: String, voice: Voice): SpeechEngineVoice {
        // The public API identifies the default engine route, not a framework-selected
        // replacement package. Regardless of routing, only the verified offline voice gets text.
        val id = "$engine:${voice.name}"
        val label = "${voice.locale.getDisplayName(voice.locale)} (${voice.name})"
        return SpeechEngineVoice(OfflineVoice(id, voice.locale.toLanguageTag(), label), isInstalledOfflineAlarmVoice(voice))
    }
}
