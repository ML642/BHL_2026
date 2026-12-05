package app.rubblemesh.spike.mesh

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** In-memory event log shown on screen (newest first) and mirrored to logcat under tag "MeshSpike". */
object MeshLog {
    private const val TAG = "MeshSpike"
    private const val MAX_LINES = 300
    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Synchronized
    fun add(event: String) {
        Log.i(TAG, event)
        val line = "${timeFormat.format(Date())}  $event"
        _lines.value = (listOf(line) + _lines.value).take(MAX_LINES)
    }
}
