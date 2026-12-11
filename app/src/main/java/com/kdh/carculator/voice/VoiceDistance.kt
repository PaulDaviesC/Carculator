package com.kdh.carculator.voice

import com.kdh.carculator.data.DistanceUnit
import java.math.BigDecimal
import java.math.RoundingMode

/** Exact conversion for voice readings only. Manual entry keeps `Formatters.toMetersFromUnit`. */
object VoiceDistance {
    /** 2,000,000 km. */
    const val MAX_METERS = 2_000_000_000L
    private val METERS_PER_MILE = BigDecimal("1609.344")
    private val METERS_PER_KM = BigDecimal(1000)

    private fun factor(unit: DistanceUnit) = if (unit == DistanceUnit.KM) METERS_PER_KM else METERS_PER_MILE

    /** Whole meters, rounded half-up; null when negative, above [MAX_METERS], or not representable. */
    fun toMetersExact(value: BigDecimal, unit: DistanceUnit): Long? = try {
        value.multiply(factor(unit)).setScale(0, RoundingMode.HALF_UP).longValueExact()
            .takeIf { it in 0..MAX_METERS }
    } catch (_: ArithmeticException) {
        null
    }

    /** Meters shown in [unit], at most 2 decimals, without trailing zeros. */
    fun fromMeters(meters: Long, unit: DistanceUnit): BigDecimal =
        BigDecimal.valueOf(meters).divide(factor(unit), 2, RoundingMode.HALF_UP).stripTrailingZeros()
            .let { if (it.scale() < 0) it.setScale(0) else it }
}
