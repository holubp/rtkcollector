package org.rtkcollector.app.alarms

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.io.Closeable

class AlarmSettingsStore(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("rtkcollector-alarms", Context.MODE_PRIVATE)
    fun read(): AlarmSettingsSnapshot = synchronized(lock) {
        if (!preferences.contains("snapshot")) return@synchronized AlarmSettingsSnapshot.defaults()
        val raw = preferences.getString("snapshot", null) ?: throw IllegalStateException("Alarm settings unavailable")
        val root = try { JSONObject(raw) } catch (_: Exception) { throw IllegalStateException("Alarm settings unavailable") }
        val version = (root.opt("version") as? Number)?.toDouble()
        if (root.hasFutureVersion()) throw IllegalStateException("Alarm settings unavailable")
        val legacy = version != 1.0
        val defaults = AlarmSettingsSnapshot.defaults()
        val legacyInterruption = root.optJSONObject(AlarmCategory.RECORDING_INTERRUPTED.name) ?: JSONObject()
        val inheritedVisual = legacyInterruption.boolean("visual", true)
        val inheritedAcoustic = legacyInterruption.boolean("acoustic", true)
        val categories = AlarmCategory.entries.associateWith { category ->
            val item = root.optJSONObject(category.name) ?: JSONObject()
            val default = defaults.categories.getValue(category)
            val split = category !in legacyCategories
            val visual = item.boolean("visual", if (legacy && split) inheritedVisual else default.visual)
            val acoustic = item.boolean("acoustic", if (legacy && split) inheritedAcoustic else default.acoustic)
            val speechDefault = default.speech && (!legacy || acoustic && (!split || inheritedAcoustic))
            val sound = (item.opt("uri") as? String)?.takeIf(::isAlarmSoundUri)?.let(AlarmSoundChoice::SystemNotification)
                ?: (item.opt("builtin") as? String)?.let { name ->
                    runCatching { AlarmSoundChoice.BuiltIn(BuiltInAlarmSound.valueOf(name)) }.getOrNull()
                } ?: default.sound
            default.copy(visual = visual, acoustic = acoustic, sound = sound,
                repeat = item.boolean("repeat", default.repeat),
                speech = item.boolean("speech", speechDefault),
                speakOnRecovery = item.boolean("speakOnRecovery", default.speakOnRecovery),
                warningText = item.phrase("warningText", default.warningText),
                recoveryText = item.phrase("recoveryText", default.recoveryText),
                communicationFailureText = if (category == AlarmCategory.CONNECTION_LOST) item.phrase("communicationFailureText", default.communicationFailureText) else default.communicationFailureText,
                waitingForPositionText = if (category == AlarmCategory.CONNECTION_LOST) item.phrase("waitingForPositionText", default.waitingForPositionText) else default.waitingForPositionText,
                delaySeconds = default.delaySeconds?.let { item.integer("delaySeconds", 1..120) ?: it })
        }
        val rate = (root.opt("voiceRate") as? Number)?.toFloat()?.takeIf(::isValidAlarmVoiceRate) ?: 1f
        val result = defaults.copy(categories = categories,
            positionLossDelayMillis = (root.integer("delay", 1_000..60_000) ?: 5_000).toLong(),
            preferBluetoothAudio = root.boolean("preferBluetoothAudio", false), voiceRate = rate,
            ntripRecoverySeconds = root.integer("ntripRecoverySeconds", 1..120) ?: 10,
            disableTtsInBaseMode = root.boolean("disableTtsInBaseMode", true),
            disableBeepingInBaseMode = root.boolean("disableBeepingInBaseMode", false),
            voiceId = (root.opt("voiceId") as? String)?.takeIf { it.isNotBlank() && it.length <= 512 })
        if (legacy) writeLocked(result)
        result
    }

    fun write(snapshot: AlarmSettingsSnapshot) = synchronized(lock) {
        if (preferences.contains("snapshot")) {
            val raw = preferences.getString("snapshot", null) ?: throw IllegalStateException("Alarm settings unavailable")
            val existing = try { JSONObject(raw) } catch (_: Exception) { throw IllegalStateException("Alarm settings unavailable") }
            if (existing.hasFutureVersion()) throw IllegalStateException("Alarm settings unavailable")
        }
        writeLocked(snapshot)
    }

    internal fun update(transform: (AlarmSettingsSnapshot) -> AlarmSettingsSnapshot) = synchronized(lock) {
        write(transform(read()))
    }

    private fun writeLocked(snapshot: AlarmSettingsSnapshot) {
        val root = JSONObject().put("delay", snapshot.positionLossDelayMillis)
            .put("preferBluetoothAudio", snapshot.preferBluetoothAudio)
            .put("version", 1).put("voiceRate", snapshot.voiceRate.toDouble())
            .put("ntripRecoverySeconds", snapshot.ntripRecoverySeconds)
            .put("disableTtsInBaseMode", snapshot.disableTtsInBaseMode)
            .put("disableBeepingInBaseMode", snapshot.disableBeepingInBaseMode)
        snapshot.voiceId?.let { require(it.isNotBlank() && it.length <= 512); root.put("voiceId", it) }
        snapshot.categories.forEach { (category, value) ->
            val item = JSONObject().put("visual", value.visual).put("acoustic", value.acoustic)
                .put("repeat", value.repeat).put("speech", value.speech).put("speakOnRecovery", value.speakOnRecovery)
                .put("warningText", value.warningText).put("recoveryText", value.recoveryText)
            require(value.warningText.length <= 180 && value.recoveryText.length <= 180)
            if (category == AlarmCategory.CONNECTION_LOST) {
                require(value.communicationFailureText.length <= 180 && value.waitingForPositionText.length <= 180)
                item.put("communicationFailureText", value.communicationFailureText)
                    .put("waitingForPositionText", value.waitingForPositionText)
            }
            val expectsDelay = AlarmDefaults.category(category).delaySeconds != null
            require(if (expectsDelay) value.delaySeconds?.let { it in 1..120 } == true else value.delaySeconds == null)
            value.delaySeconds?.let { item.put("delaySeconds", it) }
            when (val sound = value.sound) {
                is AlarmSoundChoice.BuiltIn -> item.put("builtin", sound.pattern.name)
                is AlarmSoundChoice.SystemNotification -> { require(isAlarmSoundUri(sound.uri)); item.put("uri", sound.uri) }
            }
            root.put(category.name, item)
        }
        val edit = preferences.edit().putString("snapshot", root.toString())
        // Android may dispatch the preference listener later on main. Fence service effects
        // at the write boundary instead; a reload cannot pass the store lock until apply returns.
        writeObservers.forEach { if (it.app === app) runCatching(it.listener) }
        edit.apply()
    }
    companion object {
        private val lock = Any()
        private class WriteObserver(val app: Context, val listener: () -> Unit)
        private val writeObservers = java.util.concurrent.CopyOnWriteArrayList<WriteObserver>()
        private val legacyCategories = setOf(AlarmCategory.CONNECTION_LOST, AlarmCategory.POSITION_LOST, AlarmCategory.RECORDING_INTERRUPTED)
    }
    internal fun observeWrites(listener: () -> Unit): Closeable {
        val observer = WriteObserver(app, listener)
        writeObservers.add(observer)
        return Closeable { writeObservers.remove(observer) }
    }
    fun observeChanges(listener: () -> Unit): Closeable {
        val observer = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> listener() }
        preferences.registerOnSharedPreferenceChangeListener(observer)
        return Closeable { preferences.unregisterOnSharedPreferenceChangeListener(observer) }
    }
}

private fun JSONObject.boolean(key: String, default: Boolean): Boolean = (opt(key) as? Boolean) ?: default
private fun JSONObject.hasFutureVersion(): Boolean {
    val value = when (val marker = opt("version")) {
        is Number -> marker.toDouble()
        is String -> marker.toDoubleOrNull()
        else -> null
    }
    return value != null && value.isFinite() && value > 1 && value % 1.0 == 0.0
}
private fun JSONObject.integer(key: String, range: IntRange): Int? {
    val number = opt(key) as? Number ?: return null
    val value = number.toDouble()
    return if (value.isFinite() && value >= range.first && value <= range.last && value % 1.0 == 0.0) value.toInt() else null
}
private fun JSONObject.phrase(key: String, default: String): String =
    (opt(key) as? String)?.takeIf { it.isNotBlank() && it.length <= 180 } ?: default

fun isAlarmSoundUri(value: String): Boolean = runCatching {
    val uri = java.net.URI(value)
    uri.scheme in setOf("content", "android.resource") && !uri.authority.isNullOrBlank() && value.length <= 2048
}.getOrDefault(false)
