package org.rtkcollector.app.mocklocation

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.location.LocationManager.GPS_PROVIDER
import android.location.provider.ProviderProperties
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal class AndroidMockGpsPlatform(private val app: Context) : MockGpsPlatform {
    private val manager get() = app.getSystemService(LocationManager::class.java)
    private val sink by lazy { AndroidMockLocationSink(requireManager()) }

    @Suppress("DEPRECATION")
    override fun authorized(): Boolean =
        app.getSystemService(AppOpsManager::class.java)
            ?.checkOpNoThrow(AppOpsManager.OPSTR_MOCK_LOCATION, Process.myUid(), app.packageName) ==
            AppOpsManager.MODE_ALLOWED

    @Suppress("DEPRECATION")
    override fun add() {
        val locationManager = manager ?: throw MockGpsAddNotRegistered()
        try {
            locationManager.addTestProvider(
                GPS_PROVIDER,
                /* requiresNetwork = */ false,
                /* requiresSatellite = */ false,
                /* requiresCell = */ false,
                /* hasMonetaryCost = */ false,
                /* supportsAltitude = */ true,
                /* supportsSpeed = */ true,
                /* supportsBearing = */ true,
                ProviderProperties.POWER_USAGE_LOW,
                ProviderProperties.ACCURACY_FINE,
            )
        } catch (error: IllegalArgumentException) {
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
                if (!authorized()) throw MockGpsNotApplied(SecurityException())
                throw MockGpsPossibleConflict()
            }
            throw error
        }
        checkMutationOutcome()
    }

    override fun enable() {
        requireManager().setTestProviderEnabled(GPS_PROVIDER, true)
        checkAuthorized()
    }

    override fun disable() {
        requireManager().setTestProviderEnabled(GPS_PROVIDER, false)
    }

    override fun remove() {
        val locationManager = manager ?: throw MockGpsNotApplied(IllegalStateException("Location service unavailable"))
        try {
            locationManager.removeTestProvider(GPS_PROVIDER)
        } catch (error: IllegalArgumentException) {
            // Legacy GPS removal rejects a real or absent provider; never remove a real provider.
            if (Build.VERSION.SDK_INT > Build.VERSION_CODES.Q) throw error
            checkMutationOutcome()
            return
        }
        checkMutationOutcome()
    }

    override fun publish(update: MockLocationUpdate) {
        sink.publish(update)
        checkMutationOutcome()
    }

    private fun requireManager() = checkNotNull(manager) { "Location service unavailable" }

    private fun checkAuthorized() {
        if (!authorized()) throw SecurityException()
    }

    // Both old and new Android implementations can silently ignore a denied operation.
    private fun checkMutationOutcome() {
        try {
            checkAuthorized()
        } catch (error: Exception) {
            throw MockGpsUncertainMutation(error)
        }
    }
}

/** One owner per application process, not per RecordingForegroundService instance. */
object ProcessMockGps {
    /** App-private signal. Read status() on receipt, including when no service is running. */
    const val ACTION_STATUS_CHANGED = "org.rtkcollector.app.mocklocation.STATUS_CHANGED"

    @Volatile private var owner: MockGpsController? = null

    fun controller(context: Context): MockGpsController = owner ?: synchronized(this) {
        owner ?: create(context.applicationContext).also { owner = it }
    }

    fun controllerOrNull(context: Context): MockGpsController? = runCatching { controller(context) }.getOrNull()
    fun existingController(): MockGpsController? = owner

    private fun create(app: Context): MockGpsController {
        val worker = ScheduledThreadPoolExecutor(1) { action ->
            Thread(action, "mock-gps-platform").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
        val signals = ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(1)) { action ->
            Thread(action, "mock-gps-status-signal").apply { isDaemon = true }
        }
        val signalPending = AtomicBoolean()
        var previous: MockGpsStatus? = null // Platform worker only.
        return MockGpsController(
            AndroidMockGpsPlatform(app),
            SystemClock::elapsedRealtime,
            MockGpsScheduler { delay, action ->
                val task = worker.schedule({ action() }, delay, TimeUnit.MILLISECONDS)
                MockGpsScheduledTask { task.cancel(false) }
            },
            MockGpsRecoveryStore { app.noBackupFilesDir },
            onStatus = { status ->
                val transition = status.copy(ageMs = null, intervalMs = status.intervalMs?.let { 0L })
                if (previous != transition) {
                    previous = transition
                    if (signalPending.compareAndSet(false, true)) {
                        signals.execute {
                            // At most this send and one pending signal; listeners pull
                            // the latest status rather than replaying outcomes.
                            signalPending.set(false)
                            runCatching { app.sendBroadcast(Intent(ACTION_STATUS_CHANGED).setPackage(app.packageName)) }
                        }
                    }
                }
            },
        )
    }
}
