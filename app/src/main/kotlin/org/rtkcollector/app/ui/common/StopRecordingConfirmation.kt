package org.rtkcollector.app.ui.common

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.widget.Toast
import org.rtkcollector.app.R
import org.rtkcollector.app.recording.RecordingForegroundService
import org.rtkcollector.app.recording.RecordingStopConfirmation
import org.rtkcollector.app.recording.StopConfirmationPhase
import org.rtkcollector.app.recording.StopConfirmationRefreshLoop
import org.rtkcollector.app.settings.StopConfirmationSettings

/** One native dialog also covers the legacy Activity and configuration-recovery UI. */
object StopRecordingConfirmation {
    private data class ActiveConfirmation(val dialog: AlertDialog, val cancel: () -> Unit)
    private var active: ActiveConfirmation? = null
    private var dispatchedRequestId: String? = null

    fun dismissForNavigation(context: Context) {
        var current = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        active?.takeIf { it.dialog.ownerActivity === current }?.cancel?.invoke()
    }

    fun show(context: Context, controlId: String, expectedOwnerId: String? = null) {
        var current = context
        while (current is ContextWrapper && current !is Activity) current = current.baseContext
        val activity = current as? Activity ?: return
        if (activity.isFinishing || activity.isDestroyed || active?.dialog?.isShowing == true) return
        val now = SystemClock.elapsedRealtime()
        RecordingStopConfirmation.pending()?.takeIf { it.requestId == dispatchedRequestId }?.let {
            if (it.window.phase(now) != StopConfirmationPhase.EXPIRED) return
            RecordingStopConfirmation.cancel(it.requestId, "expired")
        }
        dispatchedRequestId = null
        val request = RecordingStopConfirmation.open(controlId, now,
            StopConfirmationSettings(activity).timing, expectedOwnerId) ?: return
        val handler = Handler(Looper.getMainLooper())
        var outcome = "cancelled"
        var submitted = false
        val dialog = AlertDialog.Builder(activity, R.style.StopConfirmationDialogTheme).setTitle("Stop recording?")
            .setMessage("Recording continues until you confirm.")
            .setPositiveButton("Confirm", null).setNegativeButton("Cancel", null).create()
        dialog.setOwnerActivity(activity)
        fun cancelAndDismiss(reason: String) {
            if (outcome != "submitted") {
                outcome = reason
                RecordingStopConfirmation.cancel(request.requestId, outcome)
            }
            dialog.dismiss()
        }
        active = ActiveConfirmation(dialog) { cancelAndDismiss("cancelled") }
        val callbacks = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityPaused(a: Activity) {
                if (a === activity) {
                    cancelAndDismiss("backgrounded")
                }
            }
            override fun onActivityDestroyed(a: Activity) { if (a === activity) cancelAndDismiss("cancelled") }
            override fun onActivityCreated(a: Activity, state: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityResumed(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, state: Bundle) {}
        }
        val refresh = StopConfirmationRefreshLoop(
            window = request.window,
            elapsedMillis = SystemClock::elapsedRealtime,
            uptimeMillis = SystemClock::uptimeMillis,
            isCurrent = { dialog.isShowing && RecordingStopConfirmation.pending()?.requestId == request.requestId },
            render = { frame ->
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).apply {
                    isEnabled = frame.phase == StopConfirmationPhase.ACTIVE
                    val label = "Confirm (${frame.remainingSeconds}s)"
                    if (text.toString() != label) text = label
                }
            },
            dismiss = {
                if (dialog.isShowing) { outcome = "expired"; dialog.dismiss() }
            },
            postAtUptime = { callback, at -> handler.postAtTime(callback, at); Unit },
            remove = { callback -> handler.removeCallbacks(callback) },
        )
        dialog.setOnDismissListener {
            refresh.cancel()
            activity.application.unregisterActivityLifecycleCallbacks(callbacks)
            RecordingStopConfirmation.cancel(request.requestId, outcome)
            if (active?.dialog === dialog) active = null
        }
        fun initializeButtons() {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.isEnabled = false
            val maxSeconds = maxOf(request.window.timing.delaySeconds, request.window.timing.timeoutSeconds)
            val labelWidth = (1..maxSeconds).maxOf { seconds ->
                val label = "Confirm (${seconds}s)"
                positive.paint.measureText(positive.transformationMethod?.getTransformation(label, positive)?.toString() ?: label)
            }
            positive.minWidth = maxOf(positive.minWidth,
                kotlin.math.ceil(labelWidth).toInt() + positive.paddingLeft + positive.paddingRight)
            positive.setOnClickListener {
                if (!submitted && dialog.isShowing && dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled &&
                    RecordingStopConfirmation.pending()?.requestId == request.requestId &&
                    request.window.phase(SystemClock.elapsedRealtime()) == StopConfirmationPhase.ACTIVE) {
                    submitted = true
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                    runCatching {
                        checkNotNull(activity.startService(RecordingForegroundService.confirmedStopIntent(activity, request.requestId)))
                    }
                        .onSuccess { outcome = "submitted"; dispatchedRequestId = request.requestId }
                        .onFailure {
                            outcome = "dispatch-failed"
                            Toast.makeText(activity, "Could not request Stop. Recording continues.", Toast.LENGTH_LONG).show()
                        }
                    // Keep the one-use authorization until service acceptance or expiry.
                    if (outcome == "submitted") {
                        refresh.cancel()
                        dialog.setOnDismissListener {
                            activity.application.unregisterActivityLifecycleCallbacks(callbacks)
                            if (active?.dialog === dialog) active = null
                        }
                    }
                    dialog.dismiss()
                }
            }
            refresh.run()
        }
        activity.application.registerActivityLifecycleCallbacks(callbacks)
        try {
            dialog.show()
            dialog.window?.setGravity(Gravity.CENTER)
            initializeButtons()
        } catch (error: RuntimeException) {
            refresh.cancel()
            activity.application.unregisterActivityLifecycleCallbacks(callbacks)
            RecordingStopConfirmation.cancel(request.requestId, "unavailable")
            if (active?.dialog === dialog) active = null
            dialog.setOnDismissListener(null)
            runCatching { dialog.dismiss() }
            Toast.makeText(activity, "Could not open Stop confirmation. Recording continues.", Toast.LENGTH_LONG).show()
        }
    }
}
