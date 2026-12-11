package com.kdh.carculator.repo

import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.VoiceTestDatabase
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.voice.OdometerPlausibility.Reason
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Real Room: the voice odometer Save is idempotent and re-checks plausibility in its transaction. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class VoiceOdometerSaveTest {
    private lateinit var fixture: VoiceTestDatabase
    private lateinit var repo: OdometerRepository
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    @Before fun setup() {
        fixture = VoiceTestDatabase()
        repo = OdometerRepository(fixture.context)
    }
    @After fun close() = fixture.close()

    private fun reading(id: String, km: Long, at: Long = now, source: String = "VOICE") =
        OdometerLog(id, fixture.car.id, km * 1000, at, source, null, at)

    private suspend fun failure(block: suspend () -> Unit) =
        runCatching { block() }.exceptionOrNull() as VoiceOdometerSaveException

    @Test fun retryWithTheSameDraftSavesOnce() = runBlocking {
        val attempts = List(2) { async { repo.addVoice(reading("draft", 45_000), confirmed = emptySet()) } }.awaitAll()
        assertThat(attempts[0]).isEqualTo(attempts[1])
        assertThat(repo.addVoice(reading("draft", 99_000), confirmed = Reason.entries.toSet())).isEqualTo(attempts[0])
        assertThat(repo.observeForCar(fixture.car.id).first()).containsExactly(attempts[0])
        assertThat(repo.getById("draft")!!.source).isEqualTo("VOICE")
    }

    @Test fun competingManualReadingMakesTheGateAskAgain() = runBlocking {
        repo.add(reading("old", 45_000, now - 30 * day, "USER"))
        // Reviewed as plausible; then a manual 60,000 km reading is added before Save.
        repo.add(reading("manual", 60_000, now - day, "USER"))
        val error = failure { repo.addVoice(reading("draft", 50_000), confirmed = emptySet()) }
        assertThat(error.reason).isEqualTo(VoiceOdometerSaveException.Reason.NEEDS_CONFIRMATION)
        assertThat(error.plausibility).containsExactly(Reason.BELOW_HIGHEST)
        assertThat(repo.getById("draft")).isNull()
        assertThat(repo.addVoice(reading("draft", 50_000), confirmed = setOf(Reason.BELOW_HIGHEST)).readingMeters)
            .isEqualTo(50_000_000L)
    }

    @Test fun aConfirmationCoversOnlyTheReasonsTheUserSaw() = runBlocking {
        repo.add(reading("old", 45_000, now - day / 2, "USER"))
        // Reviewed and confirmed as a daily jump; then a manual 120,000 km reading is added before Save.
        repo.add(reading("manual", 120_000, now - day / 4, "USER"))
        val error = failure { repo.addVoice(reading("draft", 100_000), confirmed = setOf(Reason.DAILY_JUMP)) }
        assertThat(error.reason).isEqualTo(VoiceOdometerSaveException.Reason.NEEDS_CONFIRMATION)
        assertThat(error.plausibility).containsExactly(Reason.BELOW_HIGHEST)
        assertThat(repo.getById("draft")).isNull()
        // A confirmation that covers every reason found, and more, saves.
        val saved = repo.addVoice(reading("draft", 100_000), confirmed = setOf(Reason.BELOW_HIGHEST, Reason.DAILY_JUMP))
        assertThat(saved.readingMeters).isEqualTo(100_000_000L)
    }

    @Test fun sameDayMishearingNeedsConfirmationAndConfirmedSaves() = runBlocking {
        repo.add(reading("old", 45_000, now - day / 2, "USER"))
        val error = failure { repo.addVoice(reading("draft", 450_000), confirmed = emptySet()) }
        assertThat(error.plausibility).containsExactly(Reason.DAILY_JUMP, Reason.TEN_X)
        assertThat(failure { repo.addVoice(reading("draft", 450_000), confirmed = setOf(Reason.DAILY_JUMP)) }
            .plausibility).containsExactly(Reason.DAILY_JUMP, Reason.TEN_X)
        assertThat(repo.addVoice(reading("draft", 450_000), confirmed = setOf(Reason.DAILY_JUMP, Reason.TEN_X)).id)
            .isEqualTo("draft")
    }

    @Test fun archivedCarAndOutOfRangeReadingsAreRejected() = runBlocking {
        assertThat(failure { repo.addVoice(reading("big", 2_000_001), confirmed = Reason.entries.toSet()) }.reason)
            .isEqualTo(VoiceOdometerSaveException.Reason.INVALID_READING)
        fixture.db.carDao().update(fixture.car.copy(archivedAtEpochMs = now))
        assertThat(failure { repo.addVoice(reading("draft", 45_000), confirmed = Reason.entries.toSet()) }.reason)
            .isEqualTo(VoiceOdometerSaveException.Reason.CAR_UNAVAILABLE)
        assertThat(repo.observeForCar(fixture.car.id).first()).isEmpty()
    }

    @Test fun highestAndLiveCardFlowsFollowInsertsAndDeletes() = runBlocking {
        repo.add(reading("a", 50_000, now - 2 * day, "USER"))
        repo.add(reading("b", 40_000, now - day, "USER"))
        assertThat(repo.highest(fixture.car.id)!!.id).isEqualTo("a")
        assertThat(repo.observeLatest(fixture.car.id).first()!!.id).isEqualTo("b")
        assertThat(repo.observeTotalDistance(fixture.car.id).first()).isEqualTo(10_000_000L)
        repo.delete(repo.getById("a")!!)
        assertThat(repo.highest(fixture.car.id)!!.id).isEqualTo("b")
        assertThat(repo.observeTotalDistance(fixture.car.id).first()).isEqualTo(0L)
        repo.delete(repo.getById("b")!!)
        assertThat(repo.observeLatest(fixture.car.id).first()).isNull()
    }
}
