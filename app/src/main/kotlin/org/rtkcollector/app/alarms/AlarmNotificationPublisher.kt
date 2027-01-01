package org.rtkcollector.app.alarms

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.rtkcollector.app.diagnostics.DiagnosticCause
import org.rtkcollector.app.diagnostics.DiagnosticCode
import org.rtkcollector.app.diagnostics.DiagnosticSeverity
import org.rtkcollector.app.diagnostics.NotificationDiagnostics
import org.rtkcollector.app.ui.MainActivity
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicLong

object AlarmActions {
    const val ACK = "org.rtkcollector.app.recording.ACK_ALARM"
    const val GENERATION = "alarmGeneration"
    const val EPISODES = "alarmEpisodes"
    const val CATEGORY = "alarmCategory"
    const val TOKEN = "alarmToken"
    fun token(id: AlarmEpisodeId): String = "${id.cause.category.name}|${id.revision}"
}

internal data class AlarmNotificationAck(val generation: Long, val category: AlarmCategory, val revision: Long) {
    val tag get() = "alarm-$generation-$revision"

    companion object {
        fun from(intent: Intent): AlarmNotificationAck? {
            val name = intent.getStringExtra(AlarmActions.CATEGORY) ?: return null
            val category = AlarmCategory.entries.firstOrNull { it.name == name } ?: return null
            val token = intent.getStringExtra(AlarmActions.TOKEN) ?: return null
            val revision = token.substringAfter('|').toLongOrNull()?.takeIf { it > 0 } ?: return null
            if (token != "${category.name}|$revision") return null
            val generation = intent.getLongExtra(AlarmActions.GENERATION, -1)
            return if (generation >= 0) AlarmNotificationAck(generation, category, revision) else null
        }
    }
}

class AlarmNotificationPublisher internal constructor(
    context: Context,
    private val diagnostics: NotificationDiagnostics,
) : AlarmEffect {
    constructor(context: Context) : this(context, NotificationDiagnostics.forApp(context))

    private val context = context.applicationContext
    private val newestGeneration = synchronized(generations) { generations.getOrPut(this.context) { AtomicLong(-1) } }
    private val manager = diagnostics.deliver(SLOT_SERVICE, 0, DiagnosticCode.ALARM_NOTIFICATION_DELIVERY_FAILED) {
        checkNotNull(this.context.getSystemService(NotificationManager::class.java))
    }
    // At most one key per category, including posts not yet returned by Android's active list.
    private val posted = mutableMapOf<AlarmCategory, AlarmNotificationAck>()
    override fun apply(state: AlarmDesiredState, isCurrent: () -> Boolean) = diagnostics.deliver(
        SLOT_APPLY, state.generation, DiagnosticCode.ALARM_NOTIFICATION_DELIVERY_FAILED,
    ) { applyCurrent(state, isCurrent) }

    private fun applyCurrent(state: AlarmDesiredState, isCurrent: () -> Boolean) {
        if (!isCurrent()) return
        if (state.isCancelOnly) {
            cancelRetired(state.generation)
            return
        }
        if (!isCurrent() || state.generation < newestGeneration.updateAndGet { maxOf(it, state.generation) }) return
        cancelRetired(state.generation - 1)
        AlarmCategory.entries.forEach { category ->
            if (!isCurrent() || state.generation < newestGeneration.get()) return
            manager.createNotificationChannel(NotificationChannel(channelId(category), category.title, NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null); enableVibration(true); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
            val episodes = state.visibleEpisodes.filter { it.id.cause.category == category && !it.acknowledged }
            if (episodes.isEmpty()) {
                posted[category]?.takeIf { it.generation == state.generation }?.let(::cancelPosted)
                diagnostics.recovered(SLOT_POLICY_BASE + category.ordinal)
            }
            else {
                val slot = SLOT_POLICY_BASE + category.ordinal
                if (!manager.areNotificationsEnabled() ||
                    manager.getNotificationChannel(channelId(category))?.importance == NotificationManager.IMPORTANCE_NONE) {
                    diagnostics.failed(slot, state.generation, DiagnosticCode.ALARM_NOTIFICATIONS_BLOCKED,
                        DiagnosticCause.PERMISSION, DiagnosticSeverity.WARNING)
                } else diagnostics.recovered(slot)
                val episode = episodes.first()
                val revision = episode.id.revision
                val key = AlarmNotificationAck(state.generation, category, revision)
                val intent = Intent().setClassName(context, "org.rtkcollector.app.recording.RecordingForegroundService")
                    .setAction(AlarmActions.ACK)
                    .setData(Uri.parse("rtkcollector://alarm/${state.generation}/${category.name}/$revision"))
                    .putExtra(AlarmActions.GENERATION, state.generation)
                    .putExtra(AlarmActions.CATEGORY, category.name)
                    .putExtra(AlarmActions.TOKEN, AlarmActions.token(episode.id))
                val ack = PendingIntent.getService(context, notificationId(category), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
                val components = episodes.map { episode -> when (episode.id.cause.component) {
                    "corrections" -> "Correction intake"
                    "upload" -> "Caster upload"
                    "processing" -> "RTKLIB processing"
                    "storage" -> "Raw storage"
                    else -> "Recording"
                } }.distinct().joinToString(", ")
                val text = when (category) {
                    AlarmCategory.CONNECTION_LOST -> episode.receiverFault?.safeDetail ?: "Receiver data unavailable. Reconnecting."
                    AlarmCategory.POSITION_LOST -> "No fresh valid position. Receiver data may still be recording."
                    AlarmCategory.RECORDING_INTERRUPTED -> when {
                        episodes.any { it.terminal } -> "$components: recording stopped unexpectedly. Open app for details."
                        episodes.any { it.id.cause == RecordingAlarmEvidence.SOLUTION_SAVING } ->
                            org.rtkcollector.app.recording.NO_POSITIONS_SAVING_MESSAGE
                        else -> "$components interrupted. Open app for details."
                    }
                    else -> "Alarm condition active. Open app for details."
                }
                val icon = when (category) {
                    AlarmCategory.CONNECTION_LOST -> android.R.drawable.ic_menu_close_clear_cancel
                    AlarmCategory.POSITION_LOST -> android.R.drawable.ic_menu_mylocation
                    AlarmCategory.RECORDING_INTERRUPTED -> android.R.drawable.stat_notify_error
                    else -> android.R.drawable.stat_notify_error
                }
                val notification = Notification.Builder(context, channelId(category)).setSmallIcon(icon)
                    .setContentTitle(category.title).setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
                    .setVisibility(Notification.VISIBILITY_PUBLIC).setContentIntent(open).setOnlyAlertOnce(true)
                    .setCategory(Notification.CATEGORY_ERROR).addAction(Notification.Action.Builder(null, "Acknowledge", ack).build())
                    .setExtras(android.os.Bundle().apply { putLong(AlarmActions.GENERATION, state.generation); putLong("alarmRevision", revision) })
                    .build()
                if (isCurrent() && state.generation >= newestGeneration.get()) {
                    posted[category]?.takeIf { it != key }?.let(::cancelPosted)
                    if (!isCurrent() || state.generation < newestGeneration.get()) return
                    posted[category] = key
                    manager.notify(key.tag, notificationId(category), notification)
                    if (!isCurrent() || state.generation < newestGeneration.get())
                        cancelPosted(key)
                }
            }
        }
    }
    internal fun cancelRetiredThrough(generation: Long) = diagnostics.deliver(
        SLOT_RETIRED, generation, DiagnosticCode.ALARM_NOTIFICATION_DELIVERY_FAILED,
    ) { cancelRetired(generation) }

    private fun cancelRetired(generation: Long) {
        if (generation < 0) return
        posted.values.filter { it.generation <= generation }.forEach(::cancelPosted)
        val alarmIds = AlarmCategory.entries.map(::notificationId)
        manager.activeNotifications.forEach {
            val owner = it.notification.extras.getLong(AlarmActions.GENERATION, -1)
            val revision = it.notification.extras.getLong("alarmRevision", -1)
            if (owner in 0..generation && it.id in alarmIds &&
                (it.tag == "alarm-$owner" || revision > 0 && it.tag == "alarm-$owner-$revision")) manager.cancel(it.tag, it.id)
        }
    }
    private fun cancelPosted(key: AlarmNotificationAck) {
        manager.cancel(key.tag, notificationId(key.category))
        if (posted[key.category] == key) posted.remove(key.category)
    }

    internal fun cancelAcknowledged(ack: AlarmNotificationAck) = diagnostics.deliver(
        SLOT_ACK, ack.generation, DiagnosticCode.ALARM_NOTIFICATION_DELIVERY_FAILED,
    ) { cancelAcknowledgedNotification(ack) }

    private fun cancelAcknowledgedNotification(ack: AlarmNotificationAck) {
        val (generation, category, revision) = ack
        // A successor never reuses this tag, even if Android has not applied the
        // successor's queued notify yet. Generation-only tags remain read/cleanup-only.
        cancelPosted(ack)
        manager.activeNotifications.firstOrNull { it.id == notificationId(category) && it.tag == "alarm-$generation" &&
            it.notification.extras.getLong(AlarmActions.GENERATION, -1) == generation &&
            it.notification.extras.getLong("alarmRevision", -1) == revision }?.let { manager.cancel(it.tag, it.id) }
    }
    companion object {
        private const val SLOT_SERVICE = 0
        private const val SLOT_APPLY = 1
        private const val SLOT_RETIRED = 2
        private const val SLOT_ACK = 3
        private const val SLOT_POLICY_BASE = 10
        private val generations = WeakHashMap<Context, AtomicLong>()
        fun channelId(category: AlarmCategory) = "recording-alarm-${category.name.lowercase()}"
        fun notificationId(category: AlarmCategory) = 8200 + category.ordinal
    }
}
