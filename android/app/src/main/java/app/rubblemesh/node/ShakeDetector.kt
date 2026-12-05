package app.rubblemesh.node

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Guard mode's shaking trigger (SPEC §15.4 S2). Feeds on raw accelerometer samples and fires on strong shaking
 * that lasts: over the last [WINDOW_MS], the RMS of the dynamic acceleration `| |a| − g |` is at least
 * [RMS_THRESHOLD] and most samples are above [SAMPLE_THRESHOLD]. Walking produces short step peaks and does not
 * pass both tests; a phone shaken hard, or lying on a floor in a strong quake, does.
 *
 * A false alarm costs little: it only starts a 60-s countdown that the owner can cancel. After firing, the
 * detector stays quiet for [COOLDOWN_MS]. Pure and unit-tested.
 */
class ShakeDetector {
    private val window = ArrayDeque<Pair<Long, Float>>()
    private var lastFiredMs = Long.MIN_VALUE / 2

    /** @return true when this sample completes a shaking episode. */
    fun add(elapsedMs: Long, x: Float, y: Float, z: Float): Boolean {
        val dynamic = abs(sqrt(x * x + y * y + z * z) - GRAVITY)
        window.addLast(elapsedMs to dynamic)
        while (elapsedMs - window.first().first > WINDOW_MS) window.removeFirst()

        if (elapsedMs - lastFiredMs < COOLDOWN_MS) return false
        if (elapsedMs - window.first().first < WINDOW_MS * 9 / 10 || window.size < MIN_SAMPLES) return false
        val rms = sqrt(window.sumOf { (it.second * it.second).toDouble() } / window.size)
        val strong = window.count { it.second >= SAMPLE_THRESHOLD }.toDouble() / window.size
        if (rms < RMS_THRESHOLD || strong < STRONG_FRACTION) return false
        lastFiredMs = elapsedMs
        window.clear()
        return true
    }

    companion object {
        const val WINDOW_MS = 3_000L
        const val COOLDOWN_MS = 120_000L
        const val RMS_THRESHOLD = 3.0
        const val SAMPLE_THRESHOLD = 2.0f
        const val STRONG_FRACTION = 0.6
        private const val GRAVITY = 9.81f
        private const val MIN_SAMPLES = 20
    }
}
