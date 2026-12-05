package app.rubblemesh.ble

import kotlin.math.atan2
import kotlin.math.hypot

enum class DirectionConfidence { CLEAR, WEAK, NONE }

data class SweepResult(
    /** Degrees clockwise from magnetic north where the signal was strongest. */
    val bearingDeg: Double,
    /** Strongest minus weakest smoothed sector: how much the body blocked the signal. */
    val contrastDb: Double,
    val confidence: DirectionConfidence,
)

/**
 * Body-shadow direction finding (SPEC §10.1). The rescuer holds the phone upright against the chest and turns once
 * on the spot. 2.4 GHz barely passes through a human body, so the target's RSSI is highest while the rescuer faces
 * it and lowest with the back to it. Samples are binned by compass heading into [SECTORS] sectors; the median per
 * sector removes the 5–8 dB jumps between advertising channels, and the best sector (refined between its
 * neighbours) is the direction. Pure and unit-tested; heading comes from [Heading].
 */
class DirectionSweep {
    private val samples = Array(SECTORS) { ArrayList<Int>() }

    fun add(headingDeg: Double, rssi: Int) {
        samples[sectorOf(headingDeg)].add(rssi)
    }

    /** Sectors with enough samples so far. */
    val covered: Int get() = samples.count { it.size >= MIN_PER_SECTOR }

    /** A full turn: all but [SECTORS] − [COMPLETE_SECTORS] sectors covered (a fast turn may skip one or two). */
    val isComplete: Boolean get() = covered >= COMPLETE_SECTORS

    fun result(): SweepResult? {
        if (covered < COMPLETE_SECTORS) return null
        val medians = samples.map { if (it.size >= MIN_PER_SECTOR) median(it) else null }
        val smooth = medians.indices.map { i -> if (medians[i] == null) null else smoothAt(medians, i) }
        val best = smooth.indices.filter { smooth[it] != null }.maxBy { smooth[it]!! }
        val contrast = smooth[best]!! - smooth.filterNotNull().min()
        val confidence = when {
            contrast >= CLEAR_DB -> DirectionConfidence.CLEAR
            contrast >= WEAK_DB -> DirectionConfidence.WEAK
            else -> DirectionConfidence.NONE
        }
        return SweepResult(normalize((best + 0.5 + peakOffset(smooth, best)) * SECTOR_DEG), contrast, confidence)
    }

    /** Weights 1-2-1 over the sector and its neighbours that have data (the circle wraps around). */
    private fun smoothAt(medians: List<Double?>, i: Int): Double {
        var sum = 0.0
        var weight = 0.0
        for ((offset, w) in listOf(-1 to 1.0, 0 to 2.0, 1 to 1.0)) {
            medians[(i + offset + SECTORS) % SECTORS]?.let {
                sum += it * w
                weight += w
            }
        }
        return sum / weight
    }

    /** Parabolic interpolation between the best sector and its neighbours, in sectors (−0.5 … 0.5). */
    private fun peakOffset(smooth: List<Double?>, best: Int): Double {
        val left = smooth[(best - 1 + SECTORS) % SECTORS] ?: return 0.0
        val right = smooth[(best + 1) % SECTORS] ?: return 0.0
        val centre = smooth[best]!!
        val denominator = left - 2 * centre + right
        if (denominator >= 0) return 0.0
        return (0.5 * (left - right) / denominator).coerceIn(-0.5, 0.5)
    }

    private fun median(values: List<Int>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid].toDouble() else (sorted[mid - 1] + sorted[mid]) / 2.0
    }

    companion object {
        const val SECTORS = 12
        const val SECTOR_DEG = 360.0 / SECTORS
        const val COMPLETE_SECTORS = 10
        const val MIN_PER_SECTOR = 2
        const val CLEAR_DB = 6.0
        const val WEAK_DB = 3.0

        fun sectorOf(headingDeg: Double): Int = (normalize(headingDeg) / SECTOR_DEG).toInt() % SECTORS

        fun normalize(deg: Double): Double = ((deg % 360) + 360) % 360

        /** Signed turn from [headingDeg] to [bearingDeg], −180 … 180; positive = turn right. */
        fun turn(headingDeg: Double, bearingDeg: Double): Double {
            val d = normalize(bearingDeg - headingDeg)
            return if (d > 180) d - 360 else d
        }
    }
}

/** Compass heading from a rotation matrix (SensorManager.getRotationMatrixFromVector: world = R · device). */
object Heading {
    /**
     * Degrees clockwise from magnetic north that the back of the phone faces: with the phone upright against the
     * chest, the direction the rescuer faces. A phone lying flat falls back to the direction of its top edge.
     */
    fun degrees(r: FloatArray): Double {
        var east = -r[2].toDouble()
        var north = -r[5].toDouble()
        if (hypot(east, north) < FLAT) {
            east = r[1].toDouble()
            north = r[4].toDouble()
        }
        return DirectionSweep.normalize(Math.toDegrees(atan2(east, north)))
    }

    private const val FLAT = 0.5
}
