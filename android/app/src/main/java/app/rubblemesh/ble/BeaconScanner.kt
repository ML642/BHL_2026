package app.rubblemesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.MalformedException
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.protocol.Protocol

/** Scan duty cycle; the controller does the cycling, we never time scans ourselves (SPEC §4.3). */
enum class ScanProfile(val androidMode: Int) {
    LOW_POWER(ScanSettings.SCAN_MODE_LOW_POWER),
    BALANCED(ScanSettings.SCAN_MODE_BALANCED),
    LOW_LATENCY(ScanSettings.SCAN_MODE_LOW_LATENCY),
}

/** What the scanner should be doing: profile plus an optional finder target. */
data class ScanPlan(val profile: ScanProfile, val target: NodeId? = null)

data class BeaconSighting(
    val beacon: Beacon,
    val rssi: Int,
    /** SystemClock.elapsedRealtime() ms when heard. */
    val elapsedMs: Long,
    /** Wall-clock ms when heard (for HQ observedAt). */
    val wallMs: Long,
)

/**
 * One continuous, always-filtered BLE scan for beacons (SPEC §4.3). Changing the plan restarts the scan, but never
 * more than 4 times in 30 s across all instances: Android silently blocks apps that start scans more often.
 * Call from the main thread.
 */
@SuppressLint("MissingPermission") // NodeService only runs after the readiness checks granted BLUETOOTH_SCAN
class BeaconScanner(
    context: Context,
    private val onSighting: (BeaconSighting) -> Unit,
    private val log: (String) -> Unit,
) {
    private val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter
    private val main = Handler(Looper.getMainLooper())
    private var running: ScanPlan? = null
    private var wanted: ScanPlan? = null
    private var restartPosted = false
    private var retryPosted = false

    fun apply(plan: ScanPlan?) {
        wanted = plan
        if (plan == running) return
        val now = SystemClock.elapsedRealtime()
        while (startTimes.isNotEmpty() && now - startTimes.first() > WINDOW_MS) startTimes.removeFirst()
        if (plan != null && startTimes.size >= MAX_STARTS_PER_WINDOW) {
            if (!restartPosted) {
                restartPosted = true
                main.postDelayed({ restartPosted = false; apply(wanted) }, WINDOW_MS - (now - startTimes.first()) + 100)
            }
            return
        }
        stopScan()
        if (plan != null) startScan(plan, now)
    }

    fun stop() = apply(null)

    /** Starts the wanted scan again, e.g. after Bluetooth came back on. No-op when it is already running. */
    fun retry() = apply(wanted)

    /** Bluetooth went off: the stack dropped our scan, so a later [retry] must start a new one. */
    fun onBluetoothOff() {
        running = null
    }

    private fun startScan(plan: ScanPlan, now: Long) {
        val scanner = bluetooth?.takeIf { it.isEnabled }?.bluetoothLeScanner
        if (scanner == null) {
            log("✗ scan: Bluetooth off")
            return
        }
        val settings = ScanSettings.Builder()
            .setScanMode(plan.profile.androidMode)
            .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
            .setReportDelay(0)
            .build()
        try {
            scanner.startScan(listOf(filter(plan.target)), settings, callback)
            running = plan
            startTimes.addLast(now)
            log("scan ${plan.profile.name.lowercase()}" + (plan.target?.let { " for ${it.shortId}" } ?: ""))
        } catch (e: RuntimeException) {
            log("✗ scan start: ${e.message}")
        }
    }

    private fun stopScan() {
        if (running == null) return
        runCatching { bluetooth?.bluetoothLeScanner?.stopScan(callback) }
        running = null
    }

    /** Unfiltered scans return nothing with the screen off, so there is always a filter. */
    private fun filter(target: NodeId?): ScanFilter {
        val prefix = if (target == null) Beacon.filterPrefix() else Beacon.filterPrefix(target)
        val mask = ByteArray(prefix.size) { 0xFF.toByte() }
        return ScanFilter.Builder().setManufacturerData(Protocol.COMPANY_ID, prefix, mask).build()
    }

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val data = result.scanRecord?.getManufacturerSpecificData(Protocol.COMPANY_ID) ?: return
            val beacon = try {
                Beacon.decode(data)
            } catch (e: MalformedException) {
                return
            } catch (e: IllegalArgumentException) {
                return
            }
            // Never use the BLE MAC: Android randomizes it. Identity is the nodeId inside the payload.
            val elapsed = result.timestampNanos / 1_000_000
            onSighting(BeaconSighting(beacon, result.rssi, elapsed, System.currentTimeMillis()))
        }

        override fun onScanFailed(errorCode: Int) {
            log("✗ scan failed: $errorCode")
            // ALREADY_STARTED does not prove our scan runs: after a Bluetooth restart the stack reported it with no
            // scan of ours registered, and the node stayed deaf (field logs). Stop it for sure and start again.
            if (errorCode == SCAN_FAILED_ALREADY_STARTED) runCatching { bluetooth?.bluetoothLeScanner?.stopScan(this) }
            running = null
            if (!retryPosted) {
                retryPosted = true
                main.postDelayed({ retryPosted = false; retry() }, RETRY_MS)
            }
        }
    }

    private companion object {
        /**
         * Scan starts in the last 30 s, for the whole process: Android counts per app, and NodeService makes a new
         * scanner each time it starts (SOS → I'm rescued → SOS), so a per-instance history would let it exceed the limit.
         */
        val startTimes = ArrayDeque<Long>()
        const val WINDOW_MS = 30_000L
        const val MAX_STARTS_PER_WINDOW = 4
        const val RETRY_MS = 10_000L
    }
}
