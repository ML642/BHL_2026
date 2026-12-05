package app.rubblemesh.spike.mesh

import android.content.Context
import androidx.core.content.edit

/**
 * Demo allow-list (SPEC §16): in one room every phone sees every other, so multi-hop is forced
 * by letting each phone connect only to the peers checked here. Disabled = everyone is allowed.
 */
class DemoAllowList(context: Context) {
    private val prefs = context.getSharedPreferences("demo_allow_list", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) = prefs.edit { putBoolean(KEY_ENABLED, value) }

    val ids: Set<NodeId>
        get() = prefs.getStringSet(KEY_IDS, emptySet()).orEmpty().map(::NodeId).toSet()

    fun allows(node: NodeId): Boolean = !enabled || node in ids

    fun set(node: NodeId, allowed: Boolean) {
        val next = ids.map { it.hex }.toMutableSet()
        if (allowed) next += node.hex else next -= node.hex
        prefs.edit { putStringSet(KEY_IDS, next) }
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_IDS = "ids"
    }
}
