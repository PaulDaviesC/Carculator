package com.kdh.carculator.repo

import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.VoiceTestDatabase
import com.kdh.carculator.data.entity.Expense
import com.kdh.carculator.data.entity.OdometerLog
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class VoiceExpenseSaveTest {
    private lateinit var fixture: VoiceTestDatabase
    private lateinit var repo: ExpenseRepository
    private val now = 1700000000000

    @Before fun setup() {
        fixture = VoiceTestDatabase()
        repo = ExpenseRepository(fixture.context)
    }
    @After fun close() = fixture.close()

    private fun expense(id: String, amount: Long = 500000) = Expense(id, fixture.car.id, "SYSTEM:FUEL",
        amount, "INR", now, null, null, null, null, now, now)

    @Test fun boundarySaveKeepsAllAggregateQueriesReadableAndRetryDoesNotSpendBudget() = runBlocking {
        repo.add(expense("existing"))
        val rejected = runCatching { repo.addVoice(expense("large", Long.MAX_VALUE - 499999)) }.exceptionOrNull()
        assertThat((rejected as VoiceExpenseSaveException).reason).isEqualTo(VoiceExpenseSaveException.Reason.AGGREGATE_LIMIT)
        assertThat(repo.getById("large")).isNull()
        val attempts = List(2) { async { repo.addVoice(expense("large", Long.MAX_VALUE - 500000)) } }.awaitAll()
        assertThat(attempts[0]).isEqualTo(attempts[1])
        val saved = attempts.first()
        assertThat(repo.addVoice(saved.copy(amountMinor = 1))).isEqualTo(saved)
        val dao = fixture.db.expenseDao()
        assertThat(dao.observeTotalsByCar(fixture.car.id).first().single().totalAmountMinor).isEqualTo(Long.MAX_VALUE)
        assertThat(dao.observeTotalsByCarCategory(fixture.car.id).first().single().totalAmountMinor).isEqualTo(Long.MAX_VALUE)
        assertThat(dao.observeMonthlyTotalsByCar(fixture.car.id).first().single().totalAmountMinor).isEqualTo(Long.MAX_VALUE)
        fixture.db.odometerLogDao().insert(OdometerLog("start", fixture.car.id, 0, now, "TEST", null, now))
        fixture.db.odometerLogDao().insert(OdometerLog("end", fixture.car.id, 1000, now + 1, "TEST", null, now))
        assertThat(dao.observeCostPerUnitByCar(fixture.car.id).first()).hasSize(1)
        assertThat(dao.observeCostPerUnitByCarCategory(fixture.car.id).first()).hasSize(1)
        assertThat(dao.observeCostPerUnitForAllCars().first()).hasSize(1)
    }

    @Test fun negativeRowsCannotCreateHeadroomAndMinimumLongDoesNotWrap() = runBlocking {
        repo.add(expense("negative", -500000))
        assertThat(runCatching { repo.addVoice(expense("too-large", Long.MAX_VALUE)) }.exceptionOrNull())
            .isInstanceOf(VoiceExpenseSaveException::class.java)
        fixture.db.expenseDao().delete(expense("negative", -500000))
        repo.add(expense("minimum", Long.MIN_VALUE))
        assertThat(runCatching { repo.addVoice(expense("small", 1)) }.exceptionOrNull())
            .isInstanceOf(VoiceExpenseSaveException::class.java)
        assertThat(repo.getById("small")).isNull()
    }

    @Test fun budgetIgnoresOtherCarsAndCurrenciesButSerializesCompetingVoiceWrites() = runBlocking {
        val other = fixture.car.copy(id = "other", registrationNumber = "OTHER")
        fixture.db.carDao().insert(other)
        repo.add(expense("usd", Long.MAX_VALUE).copy(currencyCode = "USD"))
        repo.add(expense("other", Long.MAX_VALUE).copy(carId = other.id))
        repo.addVoice(expense("near", Long.MAX_VALUE - 1))
        val results = listOf("a", "b").map { id -> async { runCatching { repo.addVoice(expense(id, 1)) } } }.awaitAll()
        assertThat(results.count { it.isSuccess }).isEqualTo(1)
        assertThat(results.count { it.exceptionOrNull() is VoiceExpenseSaveException }).isEqualTo(1)
    }

    @Test fun eligibilityIsCheckedAtWriteAndIndependentCommandsRemainDistinct() = runBlocking<Unit> {
        val category = fixture.db.expenseCategoryDao().getById("SYSTEM:FUEL")!!
        fixture.db.expenseCategoryDao().update(category.copy(isDeleted = true))
        assertThat(runCatching { repo.addVoice(expense("deleted")) }.exceptionOrNull())
            .isInstanceOf(VoiceExpenseSaveException::class.java)
        fixture.db.expenseCategoryDao().update(category)
        fixture.db.carDao().update(fixture.car.copy(archivedAtEpochMs = now))
        assertThat(runCatching { repo.addVoice(expense("archived")) }.exceptionOrNull())
            .isInstanceOf(VoiceExpenseSaveException::class.java)
        fixture.db.carDao().update(fixture.car)
        repo.addVoice(expense("first"))
        repo.addVoice(expense("second"))
        assertThat(repo.listAllForCar(fixture.car.id).map { it.id }).containsExactly("first", "second")
    }
}
