package app.rubblemesh.location

import kotlin.math.roundToInt

/** One barometer reading: elapsedRealtime ms and pressure in hPa. */
data class PressureSample(val elapsedMs: Long, val hPa: Float)

/**
 * Guard mode's pressure history (SPEC §5.4, §15.4 S2): the last 5 minutes at about 1 Hz, oldest first.
 * Only relative changes on one phone are meaningful; absolute pressure is never compared between phones.
 */
class PressureHistory(private val spanMs: Long = SPAN_MS) {
    private val samples = ArrayDeque<PressureSample>()

    @Synchronized
    fun add(sample: PressureSample) {
        samples.addLast(sample)
        while (sample.elapsedMs - samples.first().elapsedMs > spanMs) samples.removeFirst()
    }

    @Synchronized
    fun snapshot(): List<PressureSample> = samples.toList()

    companion object {
        const val SPAN_MS = 5 * 60 * 1000L
    }
}

/**
 * Height change across an event such as a collapse (SPEC §5.4):
 * `dh_dm = round(83 × (median(p[t−120 s .. t−10 s]) − median(p[t+50 s .. t+60 s])))`, 8.3 m/hPa × 10.
 * ±10 s around the event are skipped: slamming doors and pressure waves produce outliers. Negative = fell.
 */
object HeightChange {
    const val BEFORE_FROM_MS = -120_000L
    const val BEFORE_TO_MS = -10_000L
    const val AFTER_FROM_MS = 50_000L
    const val AFTER_TO_MS = 60_000L
    private const val DM_PER_HPA = 83.0
    private const val MIN_SAMPLES = 3

    /** @return decimetres, or null when either window has too few samples (no barometer, or Guard started late). */
    fun decimetres(samples: List<PressureSample>, eventMs: Long): Int? {
        val before = window(samples, eventMs + BEFORE_FROM_MS, eventMs + BEFORE_TO_MS) ?: return null
        val after = window(samples, eventMs + AFTER_FROM_MS, eventMs + AFTER_TO_MS) ?: return null
        return (DM_PER_HPA * (before - after)).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
    }

    private fun window(samples: List<PressureSample>, fromMs: Long, toMs: Long): Double? {
        val values = samples.filter { it.elapsedMs in fromMs..toMs }.map { it.hPa.toDouble() }.sorted()
        if (values.size < MIN_SAMPLES) return null
        val mid = values.size / 2
        return if (values.size % 2 == 1) values[mid] else (values[mid - 1] + values[mid]) / 2
    }
}
