package app.rubblemesh.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.content.Context
import app.rubblemesh.protocol.Beacon
import app.rubblemesh.protocol.Protocol

/** Advertising intervals from SPEC §2. */
enum class AdvInterval(val value: Int) {
    /** 1 s: SOS, RELAY, BEACON_ONLY. */
    SLOW(AdvertisingSetParameters.INTERVAL_HIGH),

    /** 250 ms: RESCUER. */
    MEDIUM(AdvertisingSetParameters.INTERVAL_MEDIUM),

    /** 100 ms: SOS, RELAY and BEACON_ONLY for 60 s after the last rescuer sighting (fast hot/cold finder). */
    FAST(AdvertisingSetParameters.INTERVAL_LOW),
}

/**
 * The unencrypted BLE beacon (SPEC §4.1): legacy, non-connectable, non-scannable AdvertisingSet whose only AD
 * field is 27 bytes of manufacturer data. Payload changes use setAdvertisingData; an interval change restarts the set.
 * Call from the main thread.
 */
@SuppressLint("MissingPermission") // NodeService only runs after the readiness checks granted BLUETOOTH_ADVERTISE
class BeaconAdvertiser(context: Context, private val log: (String) -> Unit) {
    private val bluetooth = context.getSystemService(BluetoothManager::class.java)?.adapter
    private var set: AdvertisingSet? = null
    private var starting = false
    private var interval: AdvInterval? = null
    private var payload: ByteArray? = null
    private var callback: AdvertisingSetCallback? = null

    fun advertise(beacon: Beacon, interval: AdvInterval) {
        val bytes = beacon.encode()
        val sameInterval = interval == this.interval && (set != null || starting)
        this.payload = bytes
        if (sameInterval) {
            set?.let { active ->
                runCatching { active.setAdvertisingData(data(bytes)) }
                    .onFailure { log("✗ beacon update failed: ${it.message}") }
            }
            return
        }
        stop()
        start(bytes, interval)
    }

    fun stop() {
        callback?.let { cb -> runCatching { bluetooth?.bluetoothLeAdvertiser?.stopAdvertisingSet(cb) } }
        callback = null
        set = null
        starting = false
        interval = null
    }

    private fun start(bytes: ByteArray, interval: AdvInterval) {
        val advertiser = bluetooth?.takeIf { it.isEnabled }?.bluetoothLeAdvertiser
        if (advertiser == null) {
            log("✗ beacon: Bluetooth off or no LE advertiser")
            return
        }
        val params = AdvertisingSetParameters.Builder()
            .setLegacyMode(true)
            .setConnectable(false)
            .setScannable(false)
            .setInterval(interval.value)
            .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
            .build()
        val cb = object : AdvertisingSetCallback() {
            override fun onAdvertisingSetStarted(advertisingSet: AdvertisingSet?, txPower: Int, status: Int) {
                if (callback !== this) return
                starting = false
                if (status != ADVERTISE_SUCCESS || advertisingSet == null) {
                    log("✗ beacon start failed: ${statusName(status)}")
                    callback = null
                    this@BeaconAdvertiser.interval = null
                    return
                }
                set = advertisingSet
                // The payload may have changed while the set was starting.
                payload?.takeIf { !it.contentEquals(bytes) }?.let { latest ->
                    runCatching { advertisingSet.setAdvertisingData(data(latest)) }
                        .onFailure { log("✗ beacon update failed: ${it.message}") }
                }
                log("beacon on, ${interval.name.lowercase()} interval")
            }
        }
        try {
            advertiser.startAdvertisingSet(params, data(bytes), null, null, null, cb)
            callback = cb
            starting = true
            this.interval = interval
        } catch (e: RuntimeException) {
            // SecurityException (missing BLUETOOTH_ADVERTISE) or IllegalArgumentException (payload too large).
            log("✗ beacon rejected: ${e.message}")
        }
    }

    private fun data(bytes: ByteArray) = AdvertiseData.Builder()
        .setIncludeDeviceName(false)
        .setIncludeTxPowerLevel(false)
        .addManufacturerData(Protocol.COMPANY_ID, bytes)
        .build()

    private fun statusName(status: Int) = when (status) {
        AdvertisingSetCallback.ADVERTISE_FAILED_DATA_TOO_LARGE -> "data too large (need 24-byte fallback, SPEC §4.1)"
        AdvertisingSetCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS -> "too many advertisers"
        AdvertisingSetCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED -> "unsupported"
        AdvertisingSetCallback.ADVERTISE_FAILED_ALREADY_STARTED -> "already started"
        else -> "status $status"
    }
}
