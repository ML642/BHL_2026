package app.rubblemesh.ble

import kotlin.math.pow

enum class Trend { WARMER, COLDER, STEADY }

enum class DistanceZone(val label: String) {
    FAR(">10 m"),
    NEAR("3–10 m"),
    CLOSE("1–3 m"),
    HERE("here"),
}

data class FinderReading(
    /** Smoothed RSSI in dBm. */
    val smoothed: Double,
    /** 0 = cold (blue) … 1 = hot (red), relative to the best signal seen in this session. */
    val heat: Double,
    val trend: Trend,
    val zone: DistanceZone,
)

/**
 * Hot/cold signal pipeline (SPEC §10): median of the last 5 samples (advertising channels differ by 5–8 dB),
 * EMA, peak tracking, heat relative to the peak, 2.5-s trend, rough distance zone. Pure and unit-tested.
 */
class RssiFilter(private val txPower1m: Int = -59) {
    private val window = ArrayDeque<Int>()
    private val history = ArrayDeque<Pair<Long, Double>>()
    private var smoothed: Double? = null
    private var peak = Double.NEGATIVE_INFINITY

    fun add(rssi: Int, timeMs: Long): FinderReading {
        window.addLast(rssi)
        if (window.size > MEDIAN_WINDOW) window.removeFirst()
        val median = window.sorted()[window.size / 2].toDouble()

        val s = smoothed?.let { EMA_NEW * median + (1 - EMA_NEW) * it } ?: median
        smoothed = s
        peak = maxOf(peak, s)

        history.addLast(timeMs to s)
        while (history.size > 1 && timeMs - history[1].first >= TREND_WINDOW_MS) history.removeFirst()

        val heat = ((s - peak + HEAT_RANGE_DB) / HEAT_RANGE_DB).coerceIn(0.0, 1.0)
        return FinderReading(s, heat, trend(timeMs, s), zone(s))
    }

    /** Compares with the newest sample that is at least 2.5 s old. */
    private fun trend(now: Long, s: Double): Trend {
        val past = history.firstOrNull()?.takeIf { now - it.first >= TREND_WINDOW_MS } ?: return Trend.STEADY
        val delta = s - past.second
        return when {
            delta > TREND_DB -> Trend.WARMER
            delta < -TREND_DB -> Trend.COLDER
            else -> Trend.STEADY
        }
    }

    /** d = 10^((txPower1m − s) / (10·n)), n = 3. Shown as small secondary text only. */
    private fun zone(s: Double): DistanceZone {
        val d = 10.0.pow((txPower1m - s) / 30.0)
        return when {
            d > 10 -> DistanceZone.FAR
            d > 3 -> DistanceZone.NEAR
            d > 1 -> DistanceZone.CLOSE
            else -> DistanceZone.HERE
        }
    }

    private companion object {
        const val MEDIAN_WINDOW = 5
        const val EMA_NEW = 0.3
        const val HEAT_RANGE_DB = 20.0
        const val TREND_WINDOW_MS = 2_500L
        const val TREND_DB = 2.0
    }
}
