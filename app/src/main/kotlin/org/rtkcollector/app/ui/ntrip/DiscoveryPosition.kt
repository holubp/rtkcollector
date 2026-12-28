package org.rtkcollector.app.ui.ntrip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat

internal data class RoverDiscoveryPosition(val sessionId: String, val coordinates: StationCoordinates, val receivedMs: Long)
internal data class PhoneDiscoveryPosition(val coordinates: StationCoordinates, val receivedMs: Long, val mocked: Boolean)

internal fun interface PhonePositionSource {
    fun listen(update: (PhoneDiscoveryPosition?) -> Unit): AutoCloseable?
}

/** UI-thread-only lifetime object. Never shares or retains the phone fix outside this screen. */
internal class DiscoveryPosition(private val phone: PhonePositionSource) : AutoCloseable {
    private var phoneLease: AutoCloseable? = null
    private var listening = false
    private var generation = 0L
    private var lastPhone: PhoneDiscoveryPosition? = null
    private var nextListenMs = 0L

    fun current(
        rover: RoverDiscoveryPosition?, activeSession: String?, elapsedMs: Long,
        visible: Boolean, fallback: Boolean, permissionGranted: Boolean,
        mockOutputActive: Boolean = false,
    ): PositionSample? {
        val roverSample = rover?.takeIf { activeSession != null && it.sessionId == activeSession &&
            validAge(elapsedMs, it.receivedMs, ROVER_MAX_AGE_MS) }
        if (!visible || !fallback || !permissionGranted || mockOutputActive || roverSample != null) {
            close()
        } else if (!listening && elapsedMs >= nextListenMs) {
            listening = true
            val leaseGeneration = ++generation
            phoneLease = runCatching { phone.listen { sample ->
                if (leaseGeneration == generation && sample == null) lastPhone = null
                else if (leaseGeneration == generation && sample != null && !sample.mocked &&
                    (lastPhone?.receivedMs ?: Long.MIN_VALUE) <= sample.receivedMs) lastPhone = sample
            } }.getOrNull()
            if (phoneLease == null) {
                close()
                nextListenMs = elapsedMs + 5_000L
            }
        }
        if (!visible) return null
        return roverSample?.let { PositionSample(it.coordinates, elapsedMs - it.receivedMs, false, false) }
            ?: lastPhone?.takeIf { validAge(elapsedMs, it.receivedMs, PHONE_MAX_AGE_MS) }
                ?.let { PositionSample(it.coordinates, elapsedMs - it.receivedMs, true, true) }
    }

    override fun close() {
        if (listening) generation++
        listening = false
        nextListenMs = 0L
        lastPhone = null
        phoneLease?.let { runCatching { it.close() } }
        phoneLease = null
    }

    private fun validAge(now: Long, received: Long, maxAge: Long) =
        received in 0..now && now - received <= maxAge

    private companion object {
        const val ROVER_MAX_AGE_MS = 5_000L
        const val PHONE_MAX_AGE_MS = 30_000L
    }
}

internal fun canReadCoarsePhonePosition(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal class AndroidPhonePositionSource(private val context: Context) : PhonePositionSource {
    @SuppressLint("MissingPermission")
    override fun listen(update: (PhoneDiscoveryPosition?) -> Unit): AutoCloseable? {
        if (!canReadCoarsePhonePosition(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) { location.sample()?.let(update) }
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) { update(null) }
            @Deprecated("Required for older Android versions")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        }
        // The system fused provider predates its public constant (API 31).
        val providers = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        var registered = false
        for (provider in providers) {
            runCatching {
                manager.requestLocationUpdates(provider, 1_000L, 0f, listener, Looper.getMainLooper())
                registered = true
                manager.getLastKnownLocation(provider)?.sample()?.let(update)
            }
        }
        if (!registered) return null
        return AutoCloseable { manager.removeUpdates(listener) }
    }

    @Suppress("DEPRECATION")
    private fun Location.sample(): PhoneDiscoveryPosition? =
        stationCoordinates(latitude, longitude)?.let {
            PhoneDiscoveryPosition(it, elapsedRealtimeNanos / 1_000_000L,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) isMock else isFromMockProvider)
        }
}
