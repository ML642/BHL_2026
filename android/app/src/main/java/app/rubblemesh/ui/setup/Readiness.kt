package app.rubblemesh.ui.setup

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

enum class CheckKind { PLAY_SERVICES, PERMISSIONS, BLUETOOTH, LOCATION, BATTERY, KEYS }

data class Check(val kind: CheckKind, val label: String, val ok: Boolean)

/** Readiness checks (SPEC §15.1), carried over from the spike where they proved necessary on real phones. */
object Readiness {

    fun requiredPermissions(): Array<String> = buildList {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
        add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
            add(Manifest.permission.BLUETOOTH_CONNECT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            add(Manifest.permission.NEARBY_WIFI_DEVICES)
            add(Manifest.permission.POST_NOTIFICATIONS)
        }
    }.toTypedArray()

    fun permissionsGranted(context: Context): Boolean = requiredPermissions().all {
        ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
    }

    fun checks(context: Context, keysPresent: Boolean): List<Check> = listOf(
        Check(CheckKind.PERMISSIONS, "Permissions granted", permissionsGranted(context)),
        Check(CheckKind.BLUETOOTH, "Bluetooth on", bluetoothOn(context)),
        // On some Android versions Nearby discovery silently fails with location off.
        Check(CheckKind.LOCATION, "Location on", locationOn(context)),
        Check(CheckKind.BATTERY, "Battery optimisation off", batteryUnrestricted(context)),
        Check(CheckKind.PLAY_SERVICES, "Google Play services", playServicesOk(context)),
        Check(CheckKind.KEYS, "Keys present", keysPresent),
    )

    fun allOk(context: Context, keysPresent: Boolean) = checks(context, keysPresent).all { it.ok }

    /** System settings screen that fixes [kind], or null when the fix is not a settings screen. */
    fun settingsIntent(kind: CheckKind): Intent? = when (kind) {
        CheckKind.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
        CheckKind.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        CheckKind.BATTERY -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        CheckKind.PLAY_SERVICES, CheckKind.PERMISSIONS, CheckKind.KEYS -> null
    }

    private fun playServicesOk(context: Context) =
        GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    private fun bluetoothOn(context: Context) =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun locationOn(context: Context) =
        context.getSystemService(LocationManager::class.java)?.let(LocationManagerCompat::isLocationEnabled) == true

    private fun batteryUnrestricted(context: Context) =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true
}
