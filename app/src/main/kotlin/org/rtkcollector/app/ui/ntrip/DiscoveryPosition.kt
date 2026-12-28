package org.rtkcollector.app.ui.ntrip

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import org.rtkcollector.app.mocklocation.MockGpsPhase
import kotlin.math.round

internal data class RoverDiscoveryPosition(val sessionId: String, val coordinates: StationCoordinates, val receivedMs: Long)
internal data class PhoneDiscoveryPosition(
    val coordinates: StationCoordinates,
    val receivedMs: Long,
    val mocked: Boolean,
    val approximate: Boolean = true,
)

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
                ?.let { PositionSample(it.coordinates, elapsedMs - it.receivedMs, approximate = it.approximate, fromPhone = true) }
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

internal fun canReadPrecisePhonePosition(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun isPhoneLocationOn(context: Context): Boolean =
    runCatching { context.getSystemService(LocationManager::class.java)?.let(LocationManagerCompat::isLocationEnabled) }
        .getOrNull() == true

internal fun phoneDiscoveryCoordinates(latitude: Double, longitude: Double, precise: Boolean): StationCoordinates? =
    stationCoordinates(latitude, longitude)?.let {
        if (precise) it else stationCoordinates(round(latitude * 50) / 50, round(longitude * 50) / 50)
    }

internal fun phoneDiscoveryProviders(preciseRequested: Boolean, hasFinePermission: Boolean): List<String> = when {
    !hasFinePermission -> listOf("fused", LocationManager.NETWORK_PROVIDER)
    preciseRequested -> listOf(LocationManager.GPS_PROVIDER, "fused", LocationManager.NETWORK_PROVIDER)
    // Platform LocationManager cannot enforce coarse granularity under a Fine grant.
    else -> emptyList()
}

internal class AndroidPhonePositionSource(private val context: Context, private val preciseRequested: Boolean) : PhonePositionSource {
    @SuppressLint("MissingPermission")
    override fun listen(update: (String, PhoneDiscoveryPosition?) -> Unit): AutoCloseable? {
        if (!canReadCoarsePhonePosition(context)) return null
        val hasFinePermission = canReadPrecisePhonePosition(context)
        val providers = phoneDiscoveryProviders(preciseRequested, hasFinePermission)
        if (providers.isEmpty()) return null
        val manager = context.getSystemService(LocationManager::class.java) ?: return null
        if (!LocationManagerCompat.isLocationEnabled(manager)) return null
        val request = LocationRequestCompat.Builder(1_000L)
            .setQuality(if (preciseRequested && hasFinePermission)
                LocationRequestCompat.QUALITY_HIGH_ACCURACY else LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
            .build()
        val main = ContextCompat.getMainExecutor(context)
        val registered = mutableListOf<LocationListenerCompat>()
        for (provider in providers) {
            val listener = object : LocationListenerCompat {
                override fun onLocationChanged(location: Location) { update(provider, location.sample()) }
                override fun onProviderEnabled(provider: String) = Unit
                override fun onProviderDisabled(provider: String) { update(provider, null) }
            }
            runCatching {
                // Ask the providers for an active fix; Android still limits delivery to granted accuracy.
                LocationManagerCompat.requestLocationUpdates(manager, provider, request, main, listener)
                registered += listener
                if (manager.isProviderEnabled(provider)) {
                    manager.getLastKnownLocation(provider)?.sample()?.let { update(provider, it) }
                }
            }
        }
        if (registered.isEmpty()) return null
        return AutoCloseable { registered.forEach { runCatching { LocationManagerCompat.removeUpdates(manager, it) } } }
    }

    @Suppress("DEPRECATION")
    private fun Location.sample(): PhoneDiscoveryPosition? {
        val fineGranted = canReadPrecisePhonePosition(context)
        if (fineGranted && !preciseRequested) return null
        val precise = preciseRequested && fineGranted
        return phoneDiscoveryCoordinates(latitude, longitude, precise)?.let {
            PhoneDiscoveryPosition(it, elapsedRealtimeNanos / 1_000_000L,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) isMock else isFromMockProvider,
                approximate = !precise)
        }
    }
}
