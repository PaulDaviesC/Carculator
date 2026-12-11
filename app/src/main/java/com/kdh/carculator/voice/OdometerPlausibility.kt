package com.kdh.carculator.voice

import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.OdometerLog

/**
 * Blocks unlikely voice readings until the user confirms them (PRD v2, odometer prerequisite 3).
 * The reference is the car's highest reading, else its initial odometer dated by acquisition or creation.
 */
object OdometerPlausibility {
    const val MAX_METERS_PER_DAY = 1_500_000L
    private const val DAY_MS = 24L * 60 * 60 * 1000

    enum class Reason { BELOW_HIGHEST, BELOW_INITIAL, DAILY_JUMP, TEN_X }

    sealed interface Verdict {
        data object Ok : Verdict
        data class NeedsConfirmation(val reasons: Set<Reason>) : Verdict
    }

    data class Reference(val meters: Long, val atEpochMs: Long, val isInitial: Boolean)

    fun reference(highest: OdometerLog?, car: Car): Reference? =
        highest?.let { Reference(it.readingMeters, it.readingAtEpochMs, isInitial = false) }
            ?: car.initialOdometerMeters?.let {
                Reference(it, car.acquisitionDateEpochMs ?: car.createdAtEpochMs, isInitial = true)
            }

    fun check(readingMeters: Long, nowMs: Long, highest: OdometerLog?, car: Car): Verdict {
        val reasons = mutableSetOf<Reason>()
        val initial = car.initialOdometerMeters
        if (initial != null && readingMeters < initial) reasons += Reason.BELOW_INITIAL
        val reference = reference(highest, car)
        if (reference != null) {
            if (!reference.isInitial && readingMeters < reference.meters) reasons += Reason.BELOW_HIGHEST
            val days = maxOf(1L, (nowMs - reference.atEpochMs) / DAY_MS)
            val allowed = if (days > Long.MAX_VALUE / MAX_METERS_PER_DAY) Long.MAX_VALUE else days * MAX_METERS_PER_DAY
            if (readingMeters - reference.meters > allowed) reasons += Reason.DAILY_JUMP
            if (reference.meters > 0 && readingMeters / 10 >= reference.meters) reasons += Reason.TEN_X
        }
        return if (reasons.isEmpty()) Verdict.Ok else Verdict.NeedsConfirmation(reasons)
    }
}
