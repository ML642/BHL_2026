package app.rubblemesh.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.random.Random

class DirectionSweepTest {
    /** One slow turn: RSSI peaks when facing [target] (body shadow behind), plus channel noise. */
    private fun sweep(target: Double, shadowDb: Double, seed: Int = 1): DirectionSweep {
        val random = Random(seed)
        val s = DirectionSweep()
        var heading = 0.0
        while (heading < 360) {
            val facing = cos(Math.toRadians(heading - target))
            s.add(heading, (-75 + shadowDb / 2 * facing + random.nextInt(-3, 4)).toInt())
            heading += 4
        }
        return s
    }

    @Test
    fun findsTheHeadingWithTheStrongestSignal() {
        for (target in listOf(0.0, 95.0, 200.0, 333.0)) {
            val result = sweep(target, shadowDb = 14.0).result()!!
            val error = Math.abs(DirectionSweep.turn(target, result.bearingDeg))
            assertTrue("target $target, got ${result.bearingDeg}", error <= 20)
            assertEquals(DirectionConfidence.CLEAR, result.confidence)
        }
    }

    @Test
    fun flatSignalGivesNoDirection() {
        val result = sweep(90.0, shadowDb = 0.0).result()!!
        assertEquals(DirectionConfidence.NONE, result.confidence)
    }

    @Test
    fun needsAlmostAFullTurn() {
        val s = DirectionSweep()
        for (h in 0 until 180 step 5) s.add(h.toDouble(), -70)
        assertFalse(s.isComplete)
        assertNull(s.result())
        for (h in 180 until 360 step 5) s.add(h.toDouble(), -70)
        assertTrue(s.isComplete)
    }

    @Test
    fun turnIsSignedAndWraps() {
        assertEquals(30.0, DirectionSweep.turn(350.0, 20.0), 1e-9)
        assertEquals(-30.0, DirectionSweep.turn(20.0, 350.0), 1e-9)
        assertEquals(0, DirectionSweep.sectorOf(-0.1).let { if (it == 11) 0 else it })
        assertEquals(11, DirectionSweep.sectorOf(359.9))
    }

    @Test
    fun headingIsWhereTheBackOfAnUprightPhoneFaces() {
        // Upright, screen to a rescuer who faces east: device X = south, Y = up, Z = west (world = R · device).
        val facingEast = floatArrayOf(0f, 0f, -1f, -1f, 0f, 0f, 0f, 1f, 0f)
        assertEquals(90.0, Heading.degrees(facingEast), 1e-6)
        // Flat on a table with the top edge to north: falls back to the top edge.
        val flatNorth = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f)
        assertEquals(0.0, Heading.degrees(flatNorth), 1e-6)
    }
}
