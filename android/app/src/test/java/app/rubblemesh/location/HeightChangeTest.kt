package app.rubblemesh.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeightChangeTest {
    private val event = 1_000_000L

    /** 1 Hz pressure: [before] hPa until the event, a door-slam spike around it, [after] hPa from 5 s on. */
    private fun samples(before: Float, after: Float) = (-180..90).map { s ->
        val t = event + s * 1000L
        val p = when {
            s in -3..3 -> before + 2f // pressure wave: must be ignored
            s < 5 -> before
            else -> after
        }
        PressureSample(t, p)
    }

    @Test
    fun fallOfThreeMetresIsMinusThirtyDecimetres() {
        // Falling 3 m raises pressure by about 0.36 hPa (8.3 m/hPa).
        assertEquals(-30, HeightChange.decimetres(samples(1000.00f, 1000.36f), event))
    }

    @Test
    fun noMovementIsZeroDespiteTheSpike() {
        assertEquals(0, HeightChange.decimetres(samples(1000f, 1000f), event))
    }

    @Test
    fun missingHistoryGivesNull() {
        val onlyAfter = samples(1000f, 1000f).filter { it.elapsedMs > event }
        assertNull(HeightChange.decimetres(onlyAfter, event))
        val onlyBefore = samples(1000f, 1000f).filter { it.elapsedMs < event + 30_000 }
        assertNull(HeightChange.decimetres(onlyBefore, event))
    }

    @Test
    fun historyKeepsFiveMinutes() {
        val history = PressureHistory()
        for (s in 0..600) history.add(PressureSample(s * 1000L, 1000f))
        val kept = history.snapshot()
        assertEquals(300_000L, kept.last().elapsedMs - kept.first().elapsedMs)
        assertTrue(kept.size in 300..301)
    }
}
