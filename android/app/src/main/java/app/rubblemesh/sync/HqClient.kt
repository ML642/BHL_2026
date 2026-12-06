package app.rubblemesh.sync

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.rubblemesh.data.CapturedPosition
import app.rubblemesh.protocol.Mode
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.rescuer.VictimItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** HQ answered, but not with 200: a reply from the right server, so no other network is tried. */
class HqRejected(message: String) : Exception(message)

sealed interface SyncStatus {
    data object Idle : SyncStatus
    data object Running : SyncStatus
    data class Done(val accepted: Int, val atMs: Long) : SyncStatus
    data class Failed(val reason: String) : SyncStatus
}

/**
 * Uploads derived victim fields to HQ (SPEC §13.1): score, tags, position, status, plus the RSSI neighbour graph
 * and a fresh GPS fix of this rescuer phone, taken for every sync (manual and automatic), for the dashboard map.
 * The profile only as the record's ciphertext, which HQ cannot open.
 * Runs on demand (Sync button), whenever a network becomes available, while on duty whenever the mesh brings
 * news (at most once per [MIN_INTERVAL_MS]), and while on duty with the app visible every [PERIOD_MS]
 * ([syncPeriodically]), so the rescuer's dot on the HQ map follows them.
 */
class HqSync(
    context: Context,
    private val rescuerId: NodeId,
    private val hqUrl: () -> String,
    private val apiKey: () -> String,
    private val victims: () -> List<VictimItem>,
    /** RSSI neighbour graph for the dashboard (SPEC §14). */
    private val links: () -> List<MeshLink>,
    /** Takes a fresh fix of this phone, or null when there is none; sent as `rescuer` so HQ can draw the team. */
    private val locate: suspend () -> CapturedPosition?,
    private val scope: CoroutineScope,
    /** Called after a successful upload with the uploaded victims HQ confirmed it stored (`stored`, SPEC §13.1). */
    private val onStored: (List<VictimItem>) -> Unit = {},
) {
    private val connectivity = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var onChange: Job? = null
    /** Main thread only, like [syncNow]. */
    private var rerun = false
    @Volatile
    private var onDuty = false

    fun syncNow() {
        if (_status.value == SyncStatus.Running) {
            rerun = true // data changed mid-upload: send the newest state once this upload ends
            return
        }
        if (hqUrl().isBlank()) {
            _status.value = SyncStatus.Failed("set HQ URL in ⚙ Settings")
            return
        }
        _status.value = SyncStatus.Running
        scope.launch {
            // First the fix: victim positions are decoded against it (SPEC §5.2). No fix: HQ keeps the last one.
            val here = locate()
            // SOS victims, plus retired (IDLE) records so HQ learns about a cancelled SOS or a rescued person.
            val items = victims().filter { it.isSos || it.mode == Mode.IDLE }
            val answer = try {
                post(buildBody(items, links(), here))
            } catch (e: Exception) { // IO, bad URL, bad JSON: all mean "not synced", shown to the rescuer
                _status.value = SyncStatus.Failed(e.message ?: e.javaClass.simpleName)
                null
            }
            if (answer != null) {
                _status.value = SyncStatus.Done(answer.accepted, System.currentTimeMillis())
                onStored(items.filter { it.nodeId.hex in answer.stored })
            }
            if (rerun) {
                rerun = false
                syncNow()
            }
        }
    }

    /**
     * Syncs automatically each time a network comes up, and each time [changes] emits `true` (the rescuer is on
     * duty and the victim data changed), throttled to one sync per [MIN_INTERVAL_MS].
     */
    fun registerAutoSync(context: Context, changes: Flow<Boolean>) {
        if (onChange == null) {
            onChange = scope.launch {
                changes.conflate().collect { active ->
                    onDuty = active
                    if (!active || hqUrl().isBlank()) return@collect
                    syncNow()
                    delay(MIN_INTERVAL_MS)
                }
            }
        }
        if (callback != null) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    if (onDuty && hqUrl().isNotBlank()) syncNow()
                }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { callback = cb }
    }

    /**
     * One sync every [PERIOD_MS] while [onDuty] is true (SPEC §13.1). Runs in the caller's coroutine: the UI ties it
     * to the visible lifecycle, so the timer stops when the app goes to the background. A tick is skipped while an
     * upload is still running. Main thread only, like [syncNow].
     */
    suspend fun syncPeriodically(onDuty: Flow<Boolean>) {
        onDuty.distinctUntilChanged().collectLatest { active ->
            while (active) {
                if (hqUrl().isNotBlank() && _status.value != SyncStatus.Running) syncNow()
                delay(PERIOD_MS)
            }
        }
    }

    fun unregisterAutoSync(context: Context) {
        onChange?.cancel()
        onChange = null
        val cb = callback ?: return
        context.getSystemService(ConnectivityManager::class.java)?.let { runCatching { it.unregisterNetworkCallback(cb) } }
        callback = null
    }

    private fun buildBody(items: List<VictimItem>, meshLinks: List<MeshLink>, here: CapturedPosition?): String {
        val victims = JSONArray()
        items.forEach { v ->
            victims.put(
                JSONObject()
                    .put("nodeId", v.nodeId.hex)
                    .put("recordVersion", v.recordVersion)
                    .put("createdAt", v.createdAt)
                    .put("lat", v.position?.lat ?: JSONObject.NULL)
                    .put("lon", v.position?.lon ?: JSONObject.NULL)
                    .put("accuracyM", v.accuracyM ?: JSONObject.NULL)
                    .put("floor", v.floor ?: JSONObject.NULL)
                    .put("dhDm", v.dhDm)
                    .put("battery", v.battery)
                    .put("mode", v.mode.name)
                    .put("tags", JSONArray(v.tags.map { it.name }))
                    .put("basePriority", v.basePriority)
                    .put("observedAt", v.observedAt)
                    .put("lastRssi", v.lastRssi ?: JSONObject.NULL)
                    // Ciphertext exactly as gossiped: HQ cannot open it (SPEC §13.1).
                    .put("profileCt", v.profileCt ?: JSONObject.NULL),
            )
        }
        val links = JSONArray()
        meshLinks.forEach { l ->
            links.put(
                JSONObject()
                    .put("from", l.from.hex)
                    .put("to", l.to.hex)
                    .put("rssi", l.rssi)
                    .put("observedAt", l.observedAt)
                    .put("fromMode", l.fromMode.name),
            )
        }
        val body = JSONObject()
            .put("rescuerId", rescuerId.hex)
            .put("sentAt", System.currentTimeMillis() / 1000)
            .put("victims", victims)
            .put("links", links)
        // A home-address fallback is not where the rescuer is: only a real fix goes on the map.
        here?.takeIf { !it.fromHome }?.let {
            body.put("rescuer", JSONObject().put("lat", it.lat).put("lon", it.lon).put("accuracyM", it.accuracyM))
        }
        return body.toString()
    }

    /** HQ's answer: how many victims it accepted, and which (node ids, hex; empty from an older HQ). */
    private class Answer(val accepted: Int, val stored: Set<String>)

    private suspend fun post(body: String): Answer = withContext(Dispatchers.IO) {
        val url = URL("${hqUrl().trimEnd('/')}/api/sync")
        val wifi = wifiNetwork()
        if (wifi != null) {
            try {
                return@withContext postOver(wifi.openConnection(url) as HttpURLConnection, body)
            } catch (_: IOException) {
                // HQ not reachable over Wi-Fi: fall back to the default route (e.g. mobile data to HQ). An HQ answer
                // such as 401 is HqRejected, not IOException, so the key is not sent over a second network for nothing.
            }
        }
        postOver(url.openConnection() as HttpURLConnection, body)
    }

    private fun postOver(connection: HttpURLConnection, body: String): Answer {
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("X-Api-Key", apiKey())
            connection.outputStream.use { it.write(body.toByteArray()) }
            val code = connection.responseCode
            if (code != 200) throw HqRejected("HQ answered $code")
            val response = connection.inputStream.use { String(it.readBytes()) }
            val json = JSONObject(response)
            val stored = json.optJSONArray("stored")
            return Answer(json.optInt("accepted", 0), (0 until (stored?.length() ?: 0)).map { stored!!.getString(it) }.toSet())
        } finally {
            connection.disconnect()
        }
    }

    /**
     * HQ is a laptop on the local Wi-Fi. When that Wi-Fi has no internet, Android sends traffic over mobile data,
     * where the laptop cannot be reached; so requests are bound to the Wi-Fi network when there is one.
     */
    @Suppress("DEPRECATION") // allNetworks: the callback-based replacement is overkill for one lookup per sync
    private fun wifiNetwork(): Network? = connectivity?.allNetworks?.firstOrNull {
        connectivity.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private companion object {
        const val TIMEOUT_MS = 5_000
        const val MIN_INTERVAL_MS = 10_000L
        const val PERIOD_MS = 10_000L
    }
}
