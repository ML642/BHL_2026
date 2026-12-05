package app.rubblemesh.node

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import kotlin.math.sin

class ShakeDetectorTest {
    private val g = 9.81f

    /** Feeds 25 Hz samples for [seconds]; [dynamic] gives the extra acceleration along z at time t (s). */
    private fun feed(d: ShakeDetector, startMs: Long, seconds: Int, dynamic: (Double) -> Double): Int {
        var fired = 0
        for (i in 0 until seconds * 25) {
            val t = startMs + i * 40L
            if (d.add(t, 0f, 0f, g + dynamic(i * 0.04).toFloat())) fired++
        }
        return fired
    }

    @Test
    fun hardShakingFiresOnce() {
        val d = ShakeDetector()
        assertEquals(1, feed(d, 0, 10) { t -> 8 * sin(2 * Math.PI * 4 * t) + if (sin(2 * Math.PI * 4 * t) >= 0) 3 else -3 })
    }

    @Test
    fun walkingDoesNotFire() {
        // Step strikes: 6 m/s² for 120 ms twice a second, otherwise ~0.5 m/s² sway.
        val d = ShakeDetector()
        assertEquals(0, feed(d, 0, 30) { t -> if ((t % 0.5) < 0.12) 6.0 else 0.5 * sin(2 * Math.PI * t) })
    }

    @Test
    fun stillPhoneDoesNotFire() {
        assertEquals(0, feed(ShakeDetector(), 0, 30) { 0.0 })
    }

    @Test
    fun staysQuietDuringCooldown() {
        val d = ShakeDetector()
        val shaking = { t: Double -> if (sin(2 * Math.PI * 4 * t) >= 0) 9.0 else -9.0 }
        assertEquals(1, feed(d, 0, 5, shaking))
        assertEquals(0, feed(d, 10_000, 5, shaking))
        assertFalse(ShakeDetector.COOLDOWN_MS < 20_000)
        assertEquals(1, feed(d, ShakeDetector.COOLDOWN_MS + 10_000, 5, shaking))
    }
}
