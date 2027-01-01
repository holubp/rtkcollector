package org.rtkcollector.app.ui.alarms

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.rtkcollector.app.alarms.AlarmSettingsStore
import org.rtkcollector.app.alarms.AlarmSettingsSnapshot
import org.rtkcollector.app.alarms.AlarmAudioEnvironment
import org.rtkcollector.app.alarms.alarmAudibilityWarning

private val alarmEnvironmentQueries = Dispatchers.IO.limitedParallelism(1)
internal val alarmSettingsUiQueries = Dispatchers.IO.limitedParallelism(1)

/** Callbacks only signal a refresh; platform access is isolated and only the active composition receives results. */
@Composable
internal fun rememberAlarmSettings(context: Context, refreshKey: Any?): State<Result<AlarmSettingsSnapshot>?> =
    produceState<Result<AlarmSettingsSnapshot>?>(null, context, refreshKey) {
        val changes = Channel<Unit>(Channel.CONFLATED)
        var subscription: java.io.Closeable? = null
        try {
            value = null
            val storeResult = withContext(alarmSettingsUiQueries) {
                runCatching {
                    AlarmSettingsStore(context).also { subscription = it.observeChanges { changes.trySend(Unit) } }
                }
            }
            val store = storeResult.getOrElse {
                value = Result.failure(it)
                return@produceState
            }
            changes.trySend(Unit)
            while (changes.receiveCatching().isSuccess) {
                value = withContext(alarmSettingsUiQueries) { runCatching { store.read() } }
            }
        } finally {
            changes.close()
            withContext(NonCancellable + alarmSettingsUiQueries) { runCatching { subscription?.close() } }
        }
    }

/** Each failed platform read stays unknown without discarding the other evidence. */
internal fun readAlarmAudioEnvironment(context: Context): AlarmAudioEnvironment {
    val app = context.applicationContext
    val filter = runCatching { app.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter }.getOrNull()
    val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
    return AlarmAudioEnvironment(
        alarmVolume = runCatching { audio?.getStreamVolume(AudioManager.STREAM_ALARM) }.getOrNull(),
        alarmMuted = runCatching { audio?.isStreamMute(AudioManager.STREAM_ALARM) }.getOrNull(),
        interruptionFilter = filter,
    )
}

data class AlarmAudibilityAdvisory(val message: String, val muted: Boolean)

/** Home-only advisory, independent of service error/episode state and capture. */
@Composable
fun rememberAlarmAudibilityWarning(recording: Boolean, audibleEnabled: Boolean): AlarmAudibilityAdvisory? {
    val context = LocalContext.current
    val lifecycle = (context as? LifecycleOwner)?.lifecycle
    var visible by remember(lifecycle) { mutableStateOf(lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false) }
    var environment by remember { mutableStateOf(AlarmAudioEnvironment()) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> visible = lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(recording, audibleEnabled, visible, context) {
        environment = AlarmAudioEnvironment()
        if (recording && audibleEnabled && visible) while (isActive) {
            environment = withContext(alarmEnvironmentQueries) { readAlarmAudioEnvironment(context) }
            delay(1_000)
        }
    }
    return alarmAudibilityWarning(recording, audibleEnabled, environment)?.let { message ->
        val muted = environment.interruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE &&
            (environment.alarmVolume == 0 || environment.alarmMuted == true)
        AlarmAudibilityAdvisory(message, muted)
    }
}
