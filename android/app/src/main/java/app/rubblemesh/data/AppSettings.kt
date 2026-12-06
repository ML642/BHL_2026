package app.rubblemesh.data

import android.content.Context
import androidx.core.content.edit
import app.rubblemesh.protocol.NodeId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class Role { CIVILIAN, RESCUER }

/**
 * User settings: role, HQ connection, auto-downloaded, the demo allow-list, auto-relay, Guard mode and mesh graph labels
 * (SPEC §12, §15.4, §16).
 */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _role = MutableStateFlow(prefs.getString(KEY_ROLE, null)?.let { runCatching { Role.valueOf(it) }.getOrNull() })
    val role: StateFlow<Role?> = _role.asStateFlow()

    private val _allowList = MutableStateFlow(readAllowList())
    /** Phones picked for the demo topology (SPEC §16). Used only while [demoTopology] is on. */
    val allowList: StateFlow<Set<NodeId>> = _allowList.asStateFlow()

    private val _demoTopology = MutableStateFlow(prefs.getBoolean(KEY_DEMO_TOPOLOGY, false))
    /** Off by default: the phone links with every phone nearby. On: only with the phones in [allowList]. */
    val demoTopology: StateFlow<Boolean> = _demoTopology.asStateFlow()

    private val _linkAllowList = MutableStateFlow(effectiveAllowList())
    /** What the mesh obeys: null (everyone) unless the demo topology is on; empty set blocks everyone. */
    val linkAllowList: StateFlow<Set<NodeId>?> = _linkAllowList.asStateFlow()

    private val _autoRelay = MutableStateFlow(prefs.getBoolean(KEY_AUTO_RELAY, true))
    /** S1: while IDLE, switch to RELAY by itself when an SOS beacon is heard nearby (SPEC §15.4). On by default. */
    val autoRelay: StateFlow<Boolean> = _autoRelay.asStateFlow()

    private val _guard = MutableStateFlow(prefs.getBoolean(KEY_GUARD, false))
    /** S2 Guard mode: opt-in barometer history and shaking trigger (SPEC §15.4). */
    val guard: StateFlow<Boolean> = _guard.asStateFlow()

    private val _graphNames = MutableStateFlow(prefs.getBoolean(KEY_GRAPH_NAMES, true))
    /** Rescuer mesh graph labels nodes with the decrypted name instead of the short id. */
    val graphNames: StateFlow<Boolean> = _graphNames.asStateFlow()

    private val _autoDownloaded = MutableStateFlow(prefs.getBoolean(KEY_AUTO_DOWNLOADED, false))
    /**
     * Rescuer: send DOWNLOADED by itself for every SOS victim HQ confirmed it stored (SPEC §12). Off by default, so
     * the demo shows the manual button.
     */
    val autoDownloaded: StateFlow<Boolean> = _autoDownloaded.asStateFlow()

    /** Wall-clock ms until which auto-relay ignores SOS beacons, after the owner stopped relaying by hand. */
    var autoRelaySnoozedUntilMs: Long
        get() = prefs.getLong(KEY_AUTO_RELAY_SNOOZE, 0)
        set(value) = prefs.edit { putLong(KEY_AUTO_RELAY_SNOOZE, value) }

    var hqUrl: String
        get() = prefs.getString(KEY_HQ_URL, DEFAULT_HQ_URL) ?: DEFAULT_HQ_URL
        set(value) = prefs.edit { putString(KEY_HQ_URL, normalizeUrl(value)) }

    var hqApiKey: String
        get() = prefs.getString(KEY_HQ_API_KEY, DEFAULT_API_KEY) ?: DEFAULT_API_KEY
        set(value) = prefs.edit { putString(KEY_HQ_API_KEY, value.trim()) }

    fun setRole(role: Role?) {
        prefs.edit { if (role == null) remove(KEY_ROLE) else putString(KEY_ROLE, role.name) }
        _role.value = role
    }

    fun setAutoRelay(on: Boolean) {
        prefs.edit {
            putBoolean(KEY_AUTO_RELAY, on)
            if (on) putLong(KEY_AUTO_RELAY_SNOOZE, 0)
        }
        _autoRelay.value = on
    }

    fun setGuard(on: Boolean) {
        prefs.edit { putBoolean(KEY_GUARD, on) }
        _guard.value = on
    }

    fun setAutoDownloaded(on: Boolean) {
        prefs.edit { putBoolean(KEY_AUTO_DOWNLOADED, on) }
        _autoDownloaded.value = on
    }

    fun setGraphNames(on: Boolean) {
        prefs.edit { putBoolean(KEY_GRAPH_NAMES, on) }
        _graphNames.value = on
    }

    fun setAllowed(node: NodeId, allowed: Boolean) {
        val next = if (allowed) _allowList.value + node else _allowList.value - node
        prefs.edit { putStringSet(KEY_ALLOW_LIST, next.map { it.hex }.toSet()) }
        _allowList.value = next
        _linkAllowList.value = effectiveAllowList()
    }

    fun setDemoTopology(on: Boolean) {
        prefs.edit { putBoolean(KEY_DEMO_TOPOLOGY, on) }
        _demoTopology.value = on
        _linkAllowList.value = effectiveAllowList()
    }

    fun clearAllowList() {
        prefs.edit { remove(KEY_ALLOW_LIST) }
        _allowList.value = emptySet()
        _linkAllowList.value = effectiveAllowList()
    }

    private fun effectiveAllowList(): Set<NodeId>? = if (_demoTopology.value) _allowList.value else null

    /** "172.20.10.4:8080" → "http://172.20.10.4:8080"; trailing slashes removed. */
    private fun normalizeUrl(value: String): String {
        val url = value.trim().trimEnd('/')
        return if (url.isEmpty() || url.startsWith("http://") || url.startsWith("https://")) url else "http://$url"
    }

    private fun readAllowList(): Set<NodeId> = prefs.getStringSet(KEY_ALLOW_LIST, emptySet()).orEmpty()
        .mapNotNull { runCatching { NodeId.fromHex(it) }.getOrNull() }
        .toSet()

    private companion object {
        const val KEY_ROLE = "role"
        const val KEY_HQ_URL = "hq_url"
        const val KEY_HQ_API_KEY = "hq_api_key"
        const val KEY_ALLOW_LIST = "allow_list"
        const val KEY_DEMO_TOPOLOGY = "demo_topology"
        const val KEY_AUTO_RELAY = "auto_relay"
        const val KEY_AUTO_RELAY_SNOOZE = "auto_relay_snooze"
        const val KEY_GUARD = "guard"
        const val KEY_GRAPH_NAMES = "graph_names"
        const val KEY_AUTO_DOWNLOADED = "auto_downloaded"
        const val DEFAULT_HQ_URL = ""
        const val DEFAULT_API_KEY = "rubblemesh-demo"
    }
}
