package app.rubblemesh.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RssiFilterTest {

    @Test
    fun medianIgnoresASingleChannelSpike() {
        val f = RssiFilter()
        var t = 0L
        repeat(5) { f.add(-80, t); t += 100 }
        val r = f.add(-50, t) // one advertising channel 30 dB hotter
        assertEquals(-80.0, r.smoothed, 0.01)
    }

    @Test
    fun heatIsRelativeToThePeak() {
        val f = RssiFilter()
        var t = 0L
        var r = f.add(-60, t)
        assertEquals("first sample is the peak", 1.0, r.heat, 0.001)
        repeat(30) { t += 100; r = f.add(-90, t) }
        assertTrue("20+ dB below the peak is cold", r.heat < 0.05)
    }

    @Test
    fun trendComparesWithTwoAndAHalfSecondsAgo() {
        val f = RssiFilter()
        var t = 0L
        var r = f.add(-90, t)
        assertEquals(Trend.STEADY, r.trend)
        repeat(40) { i -> t += 100; r = f.add(-90 + i, t) }
        assertEquals(Trend.WARMER, r.trend)
        repeat(40) { i -> t += 100; r = f.add(-50 - i, t) }
        assertEquals(Trend.COLDER, r.trend)
    }

    @Test
    fun distanceZonesFromLogDistanceModel() {
        val f = RssiFilter(txPower1m = -59)
        assertEquals(DistanceZone.HERE, f.add(-50, 0).zone)
        val far = RssiFilter(txPower1m = -59)
        assertEquals(DistanceZone.FAR, far.add(-95, 0).zone)
    }
}
