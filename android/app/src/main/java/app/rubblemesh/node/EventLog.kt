package app.rubblemesh.node

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-memory event log for the debug screen (newest first), mirrored to logcat under tag "RubbleMesh".
 * Mesh and radio events only: never pass profile fields here.
 */
object EventLog {
    private const val TAG = "RubbleMesh"
    private const val MAX_LINES = 300
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _lines = MutableStateFlow<List<String>>(emptyList())
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    @Synchronized
    fun add(event: String) {
        Log.i(TAG, event)
        _lines.value = (listOf("${timeFormat.format(Date())}  $event") + _lines.value).take(MAX_LINES)
    }
}
