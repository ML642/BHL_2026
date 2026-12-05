package app.rubblemesh.node

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.rubblemesh.RubbleMeshApp
import app.rubblemesh.data.AppSettings
import app.rubblemesh.data.OwnState
import app.rubblemesh.data.Role
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.MalformedException
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.Protocol
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.runningFold

/**
 * S1 auto-relay (SPEC §15.4). While a civilian phone is IDLE, one hardware-filtered BLE scan for SOS beacons stays
 * registered with the OS through a PendingIntent: no app process, no timer, no wake lock. The scan outlives the
 * process; on a match the OS wakes [AutoRelayReceiver], and the phone switches to RELAY by itself.
 *
 * After the owner leaves RELAY or SOS by hand, SOS beacons are ignored for [SNOOZE_MS], or an SOS phone next to
 * them would switch them straight back on.
 */
class AutoRelay(
    private val context: Context,
    private val settings: AppSettings,
    private val own: StateFlow<OwnState>,
    private val log: (String) -> Unit,
) {
    private var registered = false
    private var snoozeLoggedUntilMs = 0L
    private var suppressNextSnooze = false

    /** Prevents the next RELAY/SOS → IDLE transition from setting the manual-stop snooze (e.g. failed background start). */
    fun suppressSnoozeOnce() {
        suppressNextSnooze = true
    }

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_ON) {
                refresh()
            } else if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) == BluetoothAdapter.STATE_OFF) {
                registered = false
            }
        }
    }

    fun bind(scope: CoroutineScope) {
        ContextCompat.registerReceiver(
            context,
            bluetoothReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        combine(own.map { it.mode }, settings.role, settings.autoRelay) { mode, role, on ->
            on && role == Role.CIVILIAN && mode == Mode.IDLE
        }.distinctUntilChanged().onEach { wanted -> if (wanted) register() else unregister() }.launchIn(scope)

        // Snooze when the owner returns to IDLE from a civilian mode.
        own.map { it.mode }.distinctUntilChanged()
            .runningFold(Mode.IDLE to Mode.IDLE) { (_, previous), next -> previous to next }
            .onEach { (previous, next) ->
                if (next == Mode.IDLE && previous != Mode.IDLE && previous != Mode.RESCUER) {
                    if (suppressNextSnooze) {
                        suppressNextSnooze = false
                    } else {
                        settings.autoRelaySnoozedUntilMs = System.currentTimeMillis() + SNOOZE_MS
                    }
                }
            }
            .launchIn(scope)
    }

    /** Re-tries registration after permissions are granted or Bluetooth is turned on. */
    fun refresh() {
        val wanted = settings.autoRelay.value && settings.role.value == Role.CIVILIAN && own.value.mode == Mode.IDLE
        if (wanted && !registered) register() else if (!wanted && registered) unregister()
    }

    /** Called by [AutoRelayReceiver] for an SOS beacon from another phone. */
    fun onSosHeard(context: Context, from: NodeId) {
        val state = own.value
        if (state.mode != Mode.IDLE || settings.role.value != Role.CIVILIAN || !settings.autoRelay.value) return
        val now = System.currentTimeMillis()
        val snoozedUntil = settings.autoRelaySnoozedUntilMs
        if (now < snoozedUntil) {
            if (snoozeLoggedUntilMs != snoozedUntil) {
                snoozeLoggedUntilMs = snoozedUntil
                val mins = ((snoozedUntil - now) / 60_000L).coerceAtLeast(1L)
                log("auto-relay snoozed ($mins min left; toggle in Settings to clear)")
            }
            return
        }
        log("SOS from ${from.shortId} heard while idle → auto-relay")
        RubbleMeshApp.graph.actions.startAutoRelay(context)
    }

    /** Re-registers from scratch: after process death the OS may still hold the old registration. */
    @SuppressLint("MissingPermission") // checked in canScan()
    private fun register() {
        val scanner = scanner() ?: return
        runCatching { scanner.stopScan(pendingIntent()) }
        val filter = ScanFilter.Builder()
            .setManufacturerData(Protocol.COMPANY_ID, Beacon.modeFilterPrefix(Mode.SOS), Beacon.modeFilterMask())
            .build()
        val scanSettings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .build()
        val status = runCatching { scanner.startScan(listOf(filter), scanSettings, pendingIntent()) }.getOrDefault(-1)
        registered = status == 0
        log(if (registered) "auto-relay: listening for SOS while idle" else "✗ auto-relay scan refused ($status)")
    }

    @SuppressLint("MissingPermission")
    private fun unregister() {
        if (!registered) return
        scanner()?.let { runCatching { it.stopScan(pendingIntent()) } }
        registered = false
    }

    private fun scanner(): BluetoothLeScanner? {
        if (!canScan()) {
            log("✗ auto-relay: no Bluetooth scan permission")
            return null
        }
        return context.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.bluetoothLeScanner
    }

    private fun canScan(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Manifest.permission.BLUETOOTH_SCAN
        else Manifest.permission.ACCESS_FINE_LOCATION
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    /** Mutable: the Bluetooth stack adds the scan results as extras. Explicit, so nobody else can receive it. */
    private fun pendingIntent(): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(context, REQUEST_CODE, Intent(context, AutoRelayReceiver::class.java), flags)
    }

    companion object {
        const val SNOOZE_MS = 30 * 60 * 1000L
        private const val REQUEST_CODE = 42
    }
}

/** Woken by the OS when the IDLE scan matches an SOS beacon (SPEC §15.4 S1). */
class AutoRelayReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val error = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, 0)
        if (error != 0) {
            EventLog.add("✗ auto-relay scan error $error")
            return
        }
        val graph = RubbleMeshApp.graph
        val results = IntentCompat.getParcelableArrayListExtra(intent, BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        val sos = results.orEmpty().mapNotNull(::beaconOf).firstOrNull { it.mode == Mode.SOS && it.nodeId != graph.self }
        if (sos != null) graph.autoRelay.onSosHeard(context, sos.nodeId)
    }

    private fun beaconOf(result: ScanResult): Beacon? {
        val data = result.scanRecord?.getManufacturerSpecificData(Protocol.COMPANY_ID) ?: return null
        return try {
            Beacon.decode(data)
        } catch (e: MalformedException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }
}

/**
 * After a reboot: creating the app graph re-registers the auto-relay scan, the persisted mode restarts NodeService,
 * and Guard mode restarts if it was on. BOOT_COMPLETED may start foreground services.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        RubbleMeshApp.graph.actions.resumeIfNeeded(context)
    }
}
