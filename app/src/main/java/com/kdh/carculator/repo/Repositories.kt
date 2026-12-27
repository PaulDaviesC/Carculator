package com.kdh.carculator.repo

import android.content.Context
import androidx.room.withTransaction
import com.kdh.carculator.data.DatabaseProvider
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.Expense
import com.kdh.carculator.data.entity.ExpenseCategory
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.data.entity.AppSettings
import com.kdh.carculator.voice.OdometerPlausibility
import com.kdh.carculator.voice.VoiceDistance
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.math.BigInteger

class CarRepository(context: Context) {
    private val db = DatabaseProvider.get(context)
    private val carDao = db.carDao()

    fun observeCars(): Flow<List<Car>> = carDao.observeAll()

    suspend fun addCar(car: Car) = carDao.insert(car)
    suspend fun updateCar(car: Car) = carDao.update(car)
    suspend fun getById(id: String) = carDao.getById(id)
}

class OdometerRepository(context: Context) {
    private val db = DatabaseProvider.get(context)
    private val dao = db.odometerLogDao()

    fun observeForCar(carId: String): Flow<List<OdometerLog>> = dao.observeForCar(carId)
    suspend fun add(log: OdometerLog) = dao.insert(log)
    suspend fun latest(carId: String) = dao.getLatestForCar(carId)
    suspend fun totalDistanceMeters(carId: String) = dao.getTotalDistanceMeters(carId) ?: 0L
    suspend fun getById(id: String) = dao.getById(id)
    suspend fun delete(log: OdometerLog) = dao.delete(log)
    suspend fun highest(carId: String) = dao.getHighestForCar(carId)
    fun observeLatest(carId: String): Flow<OdometerLog?> = dao.observeLatestForCar(carId)
    fun observeTotalDistance(carId: String): Flow<Long> = dao.observeTotalDistanceMeters(carId).map { it ?: 0L }

    /**
     * Saves a reviewed voice reading once. A retry with the same draft id returns the saved row.
     * [confirmed] holds the plausibility reasons the user saw and confirmed. The gate runs again here,
     * so a reading added meanwhile is taken into account: any reason outside [confirmed] blocks the save.
     */
    suspend fun addVoice(
        log: OdometerLog,
        confirmed: Set<OdometerPlausibility.Reason>
    ): OdometerLog = db.withTransaction {
        dao.getById(log.id)?.let { return@withTransaction it }
        if (log.readingMeters !in 0..VoiceDistance.MAX_METERS) {
            throw VoiceOdometerSaveException(VoiceOdometerSaveException.Reason.INVALID_READING)
        }
        val car = db.carDao().getById(log.carId)
        if (car == null || car.archivedAtEpochMs != null) {
            throw VoiceOdometerSaveException(VoiceOdometerSaveException.Reason.CAR_UNAVAILABLE)
        }
        val verdict = OdometerPlausibility.check(log.readingMeters, log.readingAtEpochMs,
            dao.getHighestForCar(log.carId), car)
        if (verdict is OdometerPlausibility.Verdict.NeedsConfirmation && !confirmed.containsAll(verdict.reasons)) {
            throw VoiceOdometerSaveException(VoiceOdometerSaveException.Reason.NEEDS_CONFIRMATION, verdict.reasons)
        }
        dao.insert(log)
        log
    }
}

class VoiceOdometerSaveException(
    val reason: Reason,
    val plausibility: Set<OdometerPlausibility.Reason> = emptySet()
) : IllegalArgumentException() {
    enum class Reason { INVALID_READING, CAR_UNAVAILABLE, NEEDS_CONFIRMATION }
}

class ExpenseRepository(context: Context) {
    private val db = DatabaseProvider.get(context)
    private val dao = db.expenseDao()

    fun observeForCar(carId: String) = dao.observeForCar(carId)
    fun observeForCarAndCategory(carId: String, categoryId: String) = dao.observeForCarAndCategory(carId, categoryId)

    fun observeTotalsByCar(carId: String) = dao.observeTotalsByCar(carId)
    fun observeTotalsByCarCategory(carId: String) = dao.observeTotalsByCarCategory(carId)
    fun observeCostPerUnitByCar(carId: String) = dao.observeCostPerUnitByCar(carId)
    fun observeCostPerUnitByCarCategory(carId: String) = dao.observeCostPerUnitByCarCategory(carId)

    fun observeCostPerUnitForAllCars() = dao.observeCostPerUnitForAllCars()

    suspend fun add(expense: Expense) = dao.insert(expense)
    suspend fun update(expense: Expense) = dao.update(expense)
    suspend fun delete(expense: Expense) = dao.delete(expense)
    suspend fun getById(id: String) = dao.getById(id)
    suspend fun listAllForCar(carId: String) = dao.listAllForCar(carId)

    suspend fun addVoice(expense: Expense): Expense = db.withTransaction {
        dao.getById(expense.id)?.let { return@withTransaction it }
        val configured = db.appSettingsDao().get()?.currencyCode ?: "INR"
        if (expense.amountMinor <= 0 || expense.currencyCode != configured) {
            throw VoiceExpenseSaveException(VoiceExpenseSaveException.Reason.INVALID_AMOUNT)
        }
        val car = db.carDao().getById(expense.carId)
        if (car == null || car.archivedAtEpochMs != null) {
            throw VoiceExpenseSaveException(VoiceExpenseSaveException.Reason.CAR_UNAVAILABLE)
        }
        if (db.expenseCategoryDao().getById(expense.categoryId)?.isDeleted != false) {
            throw VoiceExpenseSaveException(VoiceExpenseSaveException.Reason.CATEGORY_UNAVAILABLE)
        }
        val budget = dao.listAllForCar(expense.carId).asSequence()
            .filter { it.currencyCode == expense.currencyCode }
            .fold(BigInteger.valueOf(expense.amountMinor)) { sum, row ->
                sum + BigInteger.valueOf(row.amountMinor).abs()
            }
        if (budget > BigInteger.valueOf(Long.MAX_VALUE)) {
            throw VoiceExpenseSaveException(VoiceExpenseSaveException.Reason.AGGREGATE_LIMIT)
        }
        dao.insert(expense)
        expense
    }

    // Pagination
    suspend fun pageInitialByCar(carId: String, limit: Int): List<Expense> = dao.pageInitialByCar(carId, limit)
    suspend fun pageAfterByCar(carId: String, beforeTs: Long, beforeId: String, limit: Int): List<Expense> =
        dao.pageAfterByCar(carId, beforeTs, beforeId, limit)

    // Monthly totals
    fun observeMonthlyTotalsByCar(carId: String) = dao.observeMonthlyTotalsByCar(carId)
}

class VoiceExpenseSaveException(val reason: Reason) : IllegalArgumentException() {
    enum class Reason { INVALID_AMOUNT, CAR_UNAVAILABLE, CATEGORY_UNAVAILABLE, AGGREGATE_LIMIT }
}

class ExpenseCategoryRepository(context: Context) {
    private val db = DatabaseProvider.get(context)
    private val dao = db.expenseCategoryDao()

    fun observeActive(): Flow<List<ExpenseCategory>> = dao.observeActive()
    suspend fun getActiveByName(name: String) = dao.getActiveByName(name)
    suspend fun getByIds(ids: List<String>) = dao.getByIds(ids)
}

class SettingsRepository(context: Context) {
    private val db = DatabaseProvider.get(context)
    private val dao = db.appSettingsDao()

    fun observe(): Flow<AppSettings?> = dao.observe()
    suspend fun get(): AppSettings? = dao.get()
    suspend fun upsert(settings: AppSettings) = dao.upsert(settings)
}
