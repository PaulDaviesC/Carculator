package com.kdh.carculator.voice

import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.voice.OdometerPlausibility.Reason
import com.kdh.carculator.voice.OdometerPlausibility.Verdict
import org.junit.Test
import java.math.BigDecimal

class OdometerVoiceMathTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L
    private val car = Car("c", "KA 01", "Etios", now - 400 * day, null)
    private fun log(km: Long, at: Long) = OdometerLog("l$km", "c", km * 1000, at, "USER", null, at)
    private fun check(km: Long, highest: OdometerLog?, target: Car = car) =
        OdometerPlausibility.check(km * 1000, now, highest, target)

    @Test fun conversionIsExactRoundedHalfUpAndCapped() {
        assertThat(VoiceDistance.toMetersExact(BigDecimal("45000"), DistanceUnit.KM)).isEqualTo(45_000_000L)
        assertThat(VoiceDistance.toMetersExact(BigDecimal("1.0005"), DistanceUnit.KM)).isEqualTo(1001L)
        assertThat(VoiceDistance.toMetersExact(BigDecimal("1"), DistanceUnit.MILE)).isEqualTo(1609L)
        assertThat(VoiceDistance.toMetersExact(BigDecimal("2000000"), DistanceUnit.KM)).isEqualTo(VoiceDistance.MAX_METERS)
        assertThat(VoiceDistance.toMetersExact(BigDecimal("2000000.001"), DistanceUnit.KM)).isNull()
        assertThat(VoiceDistance.toMetersExact(BigDecimal("1e30"), DistanceUnit.KM)).isNull()
        assertThat(VoiceDistance.toMetersExact(BigDecimal("-1"), DistanceUnit.KM)).isNull()
        assertThat(VoiceDistance.fromMeters(45_000_000L, DistanceUnit.KM)).isEqualTo(BigDecimal("45000"))
        assertThat(VoiceDistance.fromMeters(1609L, DistanceUnit.MILE)).isEqualTo(BigDecimal("1"))
    }

    @Test fun sameDayMishearingNeedsConfirmation() {
        val verdict = check(450_000, log(45_000, now - day / 2))
        assertThat(verdict).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.DAILY_JUMP, Reason.TEN_X)))
    }

    @Test fun tenTimesTheReferenceAYearLaterNeedsConfirmation() {
        assertThat(check(450_000, log(5_000, now - 365 * day))).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.TEN_X)))
    }

    @Test fun normalIncreasesPassAndDailyAllowanceScalesWithDays() {
        assertThat(check(45_800, log(45_000, now - day / 2))).isEqualTo(Verdict.Ok)
        assertThat(check(46_500, log(45_000, now - day / 2))).isEqualTo(Verdict.Ok)
        assertThat(check(46_501, log(45_000, now - day / 2))).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.DAILY_JUMP)))
        assertThat(check(48_000, log(45_000, now - 2 * day))).isEqualTo(Verdict.Ok)
        assertThat(check(48_001, log(45_000, now - 2 * day))).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.DAILY_JUMP)))
    }

    @Test fun belowHighestOrInitialNeedsConfirmation() {
        assertThat(check(44_000, log(45_000, now - day))).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.BELOW_HIGHEST)))
        val withInitial = car.copy(initialOdometerMeters = 10_000_000L)
        assertThat(check(9_000, null, withInitial)).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.BELOW_INITIAL)))
    }

    @Test fun initialReadingIsDatedByAcquisitionThenCreation() {
        val acquired = car.copy(initialOdometerMeters = 10_000_000L, acquisitionDateEpochMs = now - 10 * day)
        assertThat(check(25_000, null, acquired)).isEqualTo(Verdict.Ok)
        assertThat(check(25_001, null, acquired)).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.DAILY_JUMP)))
        val created = car.copy(initialOdometerMeters = 10_000_000L, createdAtEpochMs = now - 10 * day)
        assertThat(check(25_001, null, created)).isEqualTo(Verdict.NeedsConfirmation(setOf(Reason.DAILY_JUMP)))
    }

    @Test fun withoutAnyReferenceOnlyTheCapApplies() {
        assertThat(check(1_999_999, null)).isEqualTo(Verdict.Ok)
    }
}
