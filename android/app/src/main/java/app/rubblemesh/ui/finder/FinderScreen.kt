package app.rubblemesh.ui.finder

import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.rubblemesh.ble.BeaconSighting
import app.rubblemesh.ble.DirectionConfidence
import app.rubblemesh.ble.DirectionSweep
import app.rubblemesh.ble.FinderReading
import app.rubblemesh.ble.Heading
import app.rubblemesh.ble.RssiFilter
import app.rubblemesh.ble.SweepResult
import app.rubblemesh.ble.Trend
import app.rubblemesh.protocol.NodeId
import app.rubblemesh.ui.components.BigButton
import app.rubblemesh.ui.components.ButtonKind
import app.rubblemesh.ui.components.IconCircleButton
import app.rubblemesh.ui.components.LocalTone
import app.rubblemesh.ui.components.Numeric
import app.rubblemesh.ui.components.SystemBarIcons
import app.rubblemesh.ui.components.Tone
import app.rubblemesh.ui.components.Palette
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.filter
import kotlin.math.abs
import kotlin.math.roundToInt


/**
 * Hot/cold finder (SPEC §10): the background goes charcoal → red as the signal nears the best seen so far,
 * the arrow shows the 2.5-s trend, and beeps speed up from 1 to 10 Hz. Colour and arrow work without sound.
 * "Direction" runs a body-shadow sweep (SPEC §10.1): one slow turn with the phone on the chest, then an arrow
 * that keeps pointing at the strongest heading as the rescuer turns.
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
    var reading by remember(target) { mutableStateOf<FinderReading?>(null) }
    var lastRssi by remember(target) { mutableStateOf<Int?>(null) }
    var lastHeardMs by remember(target) { mutableStateOf(0L) }
    var nowMs by remember(target) { mutableStateOf(System.currentTimeMillis()) }
    val compass = rememberCompass()
    var sweep by remember(target) { mutableStateOf<DirectionSweep?>(null) }
    var sweepCovered by remember(target) { mutableIntStateOf(0) }
    var direction by remember(target) { mutableStateOf<SweepResult?>(null) }
    // Beacon packets per second from the target: shows at a glance whether the radio keeps up (100-ms beacon ≈ 10/s).
    val arrivals = remember(target) { ArrayDeque<Long>() }
    var packetsPerSecond by remember(target) { mutableStateOf(0.0) }

    LaunchedEffect(target) {
        sightings.filter { it.beacon.nodeId == target }.collect { s ->
            reading = filter.add(s.rssi, s.elapsedMs)
            lastRssi = s.rssi
            lastHeardMs = System.currentTimeMillis()
            arrivals.addLast(lastHeardMs)
            val active = sweep
            val heading = compass.heading.value
            if (active != null && heading != null) {
                active.add(heading, s.rssi)
                sweepCovered = active.covered
                if (active.isComplete) {
                    direction = active.result()
                    sweep = null
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            nowMs = System.currentTimeMillis()
            while (arrivals.isNotEmpty() && nowMs - arrivals.first() > RATE_WINDOW_MS) arrivals.removeFirst()
            packetsPerSecond = arrivals.size * 1000.0 / RATE_WINDOW_MS
        }
    }
    Beeper(reading?.heat?.takeIf { nowMs - lastHeardMs < SIGNAL_LOST_MS })

    val heat = reading?.heat ?: 0.0
    val lost = reading == null || nowMs - lastHeardMs >= SIGNAL_LOST_MS
    SystemBarIcons(dark = false)
    // Red-screen tone: white text and glass buttons stay readable over every shade of the heat colour.
    CompositionLocalProvider(LocalTone provides Tone.Accent, LocalContentColor provides Palette.White) {
        Box(Modifier.fillMaxSize().background(if (lost) Palette.Ink else lerp(Palette.Cold, Palette.Red, heat.toFloat()))) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    IconCircleButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Back", onBack)
                    Text("Finding", fontSize = 22.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(start = 12.dp))
                    Text(target.shortId, style = Numeric, fontSize = 40.sp, fontWeight = FontWeight.Bold)
                }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(if (lost) "?" else arrow(reading!!.trend), fontSize = 120.sp, fontWeight = FontWeight.Black)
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
                            Text(
                                "${(heat * 100).toInt()}% hot · ${reading!!.zone.label} · ${lastRssi} dBm",
                                style = Numeric,
                                fontSize = 18.sp,
                                color = Palette.OnRedMuted,
                            )
                        }
                        Text(
                            "%.1f pkt/s".format(packetsPerSecond),
                            style = Numeric,
                            fontSize = 16.sp,
                            color = Palette.OnRedMuted,
                        )
                    }
                }
                DirectionPanel(
                    compass = compass,
                    sweeping = sweep != null,
                    covered = sweepCovered,
                    result = direction,
                    onStart = {
                        sweep = DirectionSweep()
                        sweepCovered = 0
                        direction = null
                    },
                    onStop = { sweep = null },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    BigButton("Ring", ButtonKind.OnAccent, Modifier.weight(1f), height = 80.dp, fontSize = 22.sp, onClick = onRing)
                    BigButton("Stop", ButtonKind.Glass, Modifier.weight(1f), height = 80.dp, fontSize = 22.sp, onClick = onRingStop)
                }
            }
        }
    }
}

/** Body-shadow sweep controls and, once done, an arrow that keeps pointing at the strongest heading. */
@Composable
private fun DirectionPanel(
    compass: Compass,
    sweeping: Boolean,
    covered: Int,
    result: SweepResult?,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    if (!compass.available) {
        Text("No compass on this phone: hot/cold only", fontSize = 16.sp, color = Palette.OnRedMuted)
        return
    }
    val heading by compass.heading
    when {
        sweeping -> {
            Text(
                "Phone upright on your chest, screen to you. Turn slowly once · ${covered}/${DirectionSweep.SECTORS}",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
            BigButton("Stop turning", ButtonKind.Glass, height = 56.dp, onClick = onStop)
        }
        result != null && result.confidence != DirectionConfidence.NONE && heading != null -> {
            val turn = DirectionSweep.turn(heading!!, result.bearingDeg)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("⬆", fontSize = 72.sp, fontWeight = FontWeight.Black, modifier = Modifier.rotate(turn.toFloat()))
                Column(Modifier.padding(start = 12.dp)) {
                    Text(turnText(turn), fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(
                        "${if (result.confidence == DirectionConfidence.CLEAR) "clear" else "weak"} · body shadow ${result.contrastDb.roundToInt()} dB",
                        fontSize = 16.sp,
                        color = Palette.OnRedMuted,
                    )
                }
            }
            BigButton("Turn again", ButtonKind.Glass, height = 56.dp, onClick = onStart)
        }
        result != null -> {
            Text("No clear direction. Move a few metres and turn again.", fontSize = 20.sp, fontWeight = FontWeight.Bold)
            BigButton("Turn again", ButtonKind.Glass, height = 56.dp, onClick = onStart)
        }
        else -> BigButton("Direction: turn 360°", ButtonKind.Glass, height = 56.dp, onClick = onStart)
    }
}

private fun turnText(turn: Double): String {
    val degrees = abs(turn).roundToInt()
    return when {
        degrees <= 20 -> "Straight ahead"
        degrees >= 160 -> "Behind you"
        turn > 0 -> "Turn right $degrees°"
        else -> "Turn left $degrees°"
    }
}

/** Compass heading for the sweep; the sensor runs only while the finder is open. */
private class Compass(val available: Boolean, val heading: State<Double?>)

@Composable
private fun rememberCompass(): Compass {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val manager = remember { context.getSystemService(SensorManager::class.java) }
    val sensor = remember { manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) }
    val heading = remember { mutableStateOf<Double?>(null) }
    LaunchedEffect(sensor, lifecycle) {
        if (sensor == null || manager == null) return@LaunchedEffect
        val matrix = FloatArray(9)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(matrix, event.values)
                heading.value = Heading.degrees(matrix)
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
            try {
                awaitCancellation()
            } finally {
                manager.unregisterListener(listener)
            }
        }
    }
    return remember(sensor) { Compass(sensor != null, heading) }
}

/** 1 Hz when cold … 10 Hz when hot; silent while no signal or backgrounded. */
@Composable
private fun Beeper(heat: Double?) {
    val currentHeat by rememberUpdatedState(heat)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val tone = remember { runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80) }.getOrNull() }
    DisposableEffect(Unit) { onDispose { tone?.release() } }
    LaunchedEffect(tone, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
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

/** Some phones pass only one beacon packet every few seconds (field test 2026-12-06), so 8 s flickered "lost". */
private const val SIGNAL_LOST_MS = 20_000L
private const val RATE_WINDOW_MS = 5_000L
