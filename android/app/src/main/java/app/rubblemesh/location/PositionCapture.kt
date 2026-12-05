package app.rubblemesh.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.os.SystemClock
import androidx.core.content.ContextCompat
import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.protocol.ProfileV1
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * One-shot position capture (SPEC §5.3): last known fix if under 30 min old, otherwise one balanced-power fix with
 * a 10-s timeout, otherwise the profile's home position. No continuous GPS, no background location.
 * The rescuer phone additionally takes a fresh high-accuracy fix for every HQ sync ([freshFix], SPEC §13.1).
 */
class PositionCapture(context: Context) {
    private val app = context.applicationContext
    private val client = LocationServices.getFusedLocationProviderClient(app)

    suspend fun capture(profile: ProfileV1?): CapturedPosition? =
        gpsFix()?.let { captured(it) }
            ?: homePosition(profile)

    /** Rescuer only: a fix at most [FRESH_MAX_AGE_MS] old, or one new high-accuracy fix; null if none in 10 s. */
    suspend fun freshFix(): CapturedPosition? =
        gpsFix(FRESH_MAX_AGE_MS, Priority.PRIORITY_HIGH_ACCURACY)?.let { captured(it) }

    private fun captured(it: Location) =
        CapturedPosition(it.latitude, it.longitude, it.accuracy.roundToInt().coerceIn(1, 255), false)

    @SuppressLint("MissingPermission")
    private suspend fun gpsFix(
        maxAgeMs: Long = MAX_AGE_MS,
        priority: Int = Priority.PRIORITY_BALANCED_POWER_ACCURACY,
    ): Location? {
        // "Approximate location" (Android 12+) grants only COARSE; a balanced-power fix works with it too.
        val granted = listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) return null
        val last = client.lastLocation.awaitOrNull()
        if (last != null && ageMs(last) < maxAgeMs) return last
        val cancel = CancellationTokenSource()
        return withTimeoutOrNull(FIX_TIMEOUT_MS) {
            client.getCurrentLocation(priority, cancel.token).awaitOrNull()
        }.also { if (it == null) cancel.cancel() }
    }

    private fun ageMs(location: Location) =
        (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000

    private fun homePosition(profile: ProfileV1?): CapturedPosition? =
        profile?.takeIf { it.hasHome() }?.let { CapturedPosition(it.homeLatE6 / 1e6, it.homeLonE6 / 1e6, 0, true) }

    private companion object {
        const val MAX_AGE_MS = 30 * 60 * 1000L
        /** Auto-sync runs at most every 10 s, so an older fix would show a walking rescuer in the wrong place. */
        const val FRESH_MAX_AGE_MS = 10_000L
        const val FIX_TIMEOUT_MS = 10_000L
    }
}

/** Geocodes the home address when the profile is saved; never at trigger time (it needs network). */
object HomeGeocoder {
    @Suppress("DEPRECATION") // the listener variant is API 33+; this runs on an IO thread
    suspend fun geocode(context: Context, address: String): Pair<Double, Double>? = withContext(Dispatchers.IO) {
        if (address.isBlank() || !Geocoder.isPresent()) return@withContext null
        runCatching { Geocoder(context).getFromLocationName(address, 1)?.firstOrNull() }
            .getOrNull()
            ?.let { it.latitude to it.longitude }
    }
}

suspend fun <T> Task<T>.awaitOrNull(): T? = suspendCancellableCoroutine { cont ->
    addOnSuccessListener { cont.resume(it) }
    addOnFailureListener { cont.resume(null) }
    addOnCanceledListener { cont.resume(null) }
}
