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
import org.rtkcollector.app.mocklocation.MockGpsPhase

internal data class RoverDiscoveryPosition(val sessionId: String, val coordinates: StationCoordinates, val receivedMs: Long)
internal data class PhoneDiscoveryPosition(val coordinates: StationCoordinates, val receivedMs: Long, val mocked: Boolean)

internal fun interface PhonePositionSource {
    fun listen(update: (provider: String, sample: PhoneDiscoveryPosition?) -> Unit): AutoCloseable?
}

internal fun blocksPhoneFallback(liveMockEnabled: Boolean, changePending: Boolean, processPhase: MockGpsPhase) =
    liveMockEnabled || changePending || processPhase != MockGpsPhase.OFF

internal fun RoverDiscoveryPosition?.freshFor(session: String?, elapsedMs: Long) =
    this?.takeIf { session != null && it.sessionId == session && it.receivedMs in 0..elapsedMs &&
        elapsedMs - it.receivedMs <= 5_000L }

/** UI-thread-only lifetime object. Never shares or retains the phone fix outside this screen. */
internal class DiscoveryPosition(private val phone: PhonePositionSource) : AutoCloseable {
    private var phoneLease: AutoCloseable? = null
    private var listening = false
    private var generation = 0L
    private val lastPhone = mutableMapOf<String, PhoneDiscoveryPosition>()
    private var nextListenMs = 0L

    fun current(
        rover: RoverDiscoveryPosition?, activeSession: String?, elapsedMs: Long,
        visible: Boolean, fallback: Boolean, permissionGranted: Boolean,
        mockOutputActive: Boolean = false,
    ): PositionSample? {
        val roverSample = rover.freshFor(activeSession, elapsedMs)
        if (!visible || !fallback || !permissionGranted || mockOutputActive || roverSample != null) {
            close()
        } else if (!listening && elapsedMs >= nextListenMs) {
            listening = true
            val leaseGeneration = ++generation
            phoneLease = runCatching { phone.listen { provider, sample ->
                if (leaseGeneration == generation) {
                    if (sample == null || sample.mocked) lastPhone.remove(provider)
                    else if ((lastPhone[provider]?.receivedMs ?: Long.MIN_VALUE) <= sample.receivedMs) {
                        lastPhone[provider] = sample
                    }
                }
            } }.getOrNull()
            if (phoneLease == null) {
                close()
                nextListenMs = elapsedMs + 5_000L
            }
        }
        if (!visible) return null
        return roverSample?.let { PositionSample(it.coordinates, elapsedMs - it.receivedMs, false, false) }
            ?: lastPhone.values.asSequence().filter { validAge(elapsedMs, it.receivedMs, PHONE_MAX_AGE_MS) }
                .maxByOrNull(PhoneDiscoveryPosition::receivedMs)
                ?.let { PositionSample(it.coordinates, elapsedMs - it.receivedMs, true, true) }
    }

    override fun close() {
        if (listening) generation++
        listening = false
        nextListenMs = 0L
        lastPhone.clear()
        phoneLease?.let { runCatching { it.close() } }
        phoneLease = null
    }

    private fun validAge(now: Long, received: Long, maxAge: Long) =
        received in 0..now && now - received <= maxAge

    private companion object {
        const val PHONE_MAX_AGE_MS = 30_000L
    }
}

internal fun canReadCoarsePhonePosition(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal class AndroidPhonePositionSource(private val context: Context) : PhonePositionSource {
    @SuppressLint("MissingPermission")
    override fun listen(update: (String, PhoneDiscoveryPosition?) -> Unit): AutoCloseable? {
        if (!canReadCoarsePhonePosition(context)) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        // The system fused provider predates its public constant (API 31).
        val providers = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)
        val registered = mutableListOf<LocationListener>()
        for (provider in providers) {
            val listener = object : LocationListener {
                override fun onLocationChanged(location: Location) { update(provider, location.sample()) }
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) { update(provider, null) }
                @Deprecated("Required for older Android versions")
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            }
            runCatching {
                manager.requestLocationUpdates(provider, 1_000L, 0f, listener, Looper.getMainLooper())
                registered += listener
                if (manager.isProviderEnabled(provider)) {
                    manager.getLastKnownLocation(provider)?.sample()?.let { update(provider, it) }
                }
            }
        }
        if (registered.isEmpty()) return null
        return AutoCloseable { registered.forEach { runCatching { manager.removeUpdates(it) } } }
    }

    @Suppress("DEPRECATION")
    private fun Location.sample(): PhoneDiscoveryPosition? =
        stationCoordinates(latitude, longitude)?.let {
            PhoneDiscoveryPosition(it, elapsedRealtimeNanos / 1_000_000L,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) isMock else isFromMockProvider)
        }
}
