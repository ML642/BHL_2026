package app.rubblemesh.ui.finder

import android.media.AudioManager
import android.media.ToneGenerator
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.ble.FinderReading
import app.rubblemesh.ble.RssiFilter
import app.rubblemesh.ble.Trend
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.Palette
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter

private val Cold = Color(0xFF0D47A1)
private val Hot = Color(0xFFD50000)

/**
 * Hot/cold finder (SPEC §10): the background goes blue → red as the signal nears the best seen so far,
 * the arrow shows the 2.5-s trend, and beeps speed up from 1 to 10 Hz. Colour and arrow work without sound.
 */
@Composable
fun FinderScreen(
    target: NodeId,
    sightings: SharedFlow<BeaconSighting>,
    onBack: () -> Unit,
    onRing: () -> Unit,
    onRingStop: () -> Unit,
) {
    val filter = remember(target) { RssiFilter() }
    var reading by remember { mutableStateOf<FinderReading?>(null) }
    var lastRssi by remember { mutableStateOf<Int?>(null) }
    var lastHeardMs by remember { mutableStateOf(0L) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }

    LaunchedEffect(target) {
        sightings.filter { it.beacon.nodeId == target }.collect { s ->
            reading = filter.add(s.rssi, s.elapsedMs)
            lastRssi = s.rssi
            lastHeardMs = System.currentTimeMillis()
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            nowMs = System.currentTimeMillis()
        }
    }
    Beeper(reading?.heat?.takeIf { nowMs - lastHeardMs < SIGNAL_LOST_MS })

    val heat = reading?.heat ?: 0.0
    val lost = reading == null || nowMs - lastHeardMs >= SIGNAL_LOST_MS
    Box(Modifier.fillMaxSize().background(if (lost) Palette.Gray else lerp(Cold, Hot, heat.toFloat()))) {
        Column(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                BigButton("‹ Back", Color.Black.copy(alpha = 0.4f), Modifier.weight(1f), height = 56.dp, onClick = onBack)
                Text(target.shortId, fontSize = 40.sp, fontWeight = FontWeight.Black, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(start = 16.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (lost) "?" else arrow(reading!!.trend), fontSize = 180.sp, fontWeight = FontWeight.Black)
                    Text(
                        when {
                            reading == null -> "Listening… (up to 10 s)"
                            lost -> "Signal lost — go back"
                            else -> trendText(reading!!.trend)
                        },
                        fontSize = 30.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    if (!lost) {
                        Text("${(heat * 100).toInt()}% hot · ${reading!!.zone.label} · ${lastRssi} dBm", fontSize = 18.sp)
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BigButton("RING", Palette.Sos, Modifier.weight(1f), height = 80.dp, onClick = onRing)
                BigButton("STOP", Color.Black.copy(alpha = 0.5f), Modifier.weight(1f), height = 80.dp, onClick = onRingStop)
            }
        }
    }
}

/** 1 Hz when cold … 10 Hz when hot; silent while no signal. */
@Composable
private fun Beeper(heat: Double?) {
    val currentHeat by rememberUpdatedState(heat)
    val tone = remember { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { tone?.release() } }
    LaunchedEffect(tone) {
        while (true) {
            val h = currentHeat
            if (h == null) {
                delay(250)
                continue
            }
            tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 40)
            delay((1000 / (1 + 9 * h)).toLong())
        }
    }
}

private fun arrow(trend: Trend) = when (trend) {
    Trend.WARMER -> "▲"
    Trend.COLDER -> "▼"
    Trend.STEADY -> "●"
}

private fun trendText(trend: Trend) = when (trend) {
    Trend.WARMER -> "Warmer"
    Trend.COLDER -> "Colder"
    Trend.STEADY -> "Steady"
}

private const val SIGNAL_LOST_MS = 8_000L
