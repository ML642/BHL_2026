package app.rubblemesh.data

import android.content.Context
import androidx.core.content.edit
import app.rubblemesh.protocol.Mode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Position captured once at the SOS trigger (SPEC §5.3). */
data class CapturedPosition(
    val lat: Double,
    val lon: Double,
    val accuracyM: Int,
    /** True when taken from the profile's home address instead of GPS. */
    val fromHome: Boolean,
)

/** This node's own mode and SOS session. */
data class OwnState(
    val mode: Mode = Mode.IDLE,
    /** Unix s of the SOS trigger; 0 when not in an SOS session. */
    val createdAt: Long = 0,
    val position: CapturedPosition? = null,
    /** RELAY switched on by itself after hearing an SOS (SPEC §15.4 S1); the owner may be unconscious. */
    val autoRelay: Boolean = false,
    /** Height change at the collapse in decimetres from Guard mode's barometer (SPEC §5.4); 0 = unknown. */
    val dhDm: Int = 0,
)

/** Persistence seam so mode rules can be unit-tested without Android. */
interface OwnStateStore {
    val state: StateFlow<OwnState>
    fun update(transform: (OwnState) -> OwnState)
}

class InMemoryOwnStateStore(initial: OwnState = OwnState()) : OwnStateStore {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<OwnState> = _state.asStateFlow()
    override fun update(transform: (OwnState) -> OwnState) = _state.update(transform)
}

/** Survives process death, so a restarted NodeService resumes the same SOS session. */
class PrefsOwnStateStore(context: Context) : OwnStateStore {
    private val prefs = context.getSharedPreferences("own_state", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    override val state: StateFlow<OwnState> = _state.asStateFlow()

    @Synchronized
    override fun update(transform: (OwnState) -> OwnState) {
        val next = transform(_state.value)
        write(next)
        _state.value = next
    }

    private fun read(): OwnState {
        val mode = runCatching { Mode.valueOf(prefs.getString(KEY_MODE, null) ?: "") }.getOrDefault(Mode.IDLE)
        val position = if (prefs.contains(KEY_LAT)) {
            CapturedPosition(
                Double.fromBits(prefs.getLong(KEY_LAT, 0)),
                Double.fromBits(prefs.getLong(KEY_LON, 0)),
                prefs.getInt(KEY_ACCURACY, 0),
                prefs.getBoolean(KEY_FROM_HOME, false),
            )
        } else {
            null
        }
        return OwnState(
            mode, prefs.getLong(KEY_CREATED_AT, 0), position, prefs.getBoolean(KEY_AUTO_RELAY, false), prefs.getInt(KEY_DH_DM, 0),
        )
    }

    private fun write(s: OwnState) = prefs.edit(commit = true) {
        putString(KEY_MODE, s.mode.name)
        putLong(KEY_CREATED_AT, s.createdAt)
        putBoolean(KEY_AUTO_RELAY, s.autoRelay)
        putInt(KEY_DH_DM, s.dhDm)
        val p = s.position
        if (p == null) {
            remove(KEY_LAT)
            remove(KEY_LON)
        } else {
            putLong(KEY_LAT, p.lat.toRawBits())
            putLong(KEY_LON, p.lon.toRawBits())
            putInt(KEY_ACCURACY, p.accuracyM)
            putBoolean(KEY_FROM_HOME, p.fromHome)
        }
    }

    private companion object {
        const val KEY_MODE = "mode"
        const val KEY_CREATED_AT = "created_at"
        const val KEY_LAT = "lat"
        const val KEY_LON = "lon"
        const val KEY_ACCURACY = "accuracy"
        const val KEY_FROM_HOME = "from_home"
        const val KEY_AUTO_RELAY = "auto_relay"
        const val KEY_DH_DM = "dh_dm"
    }
}
