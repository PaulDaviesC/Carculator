package com.kdh.carculator.voice

import android.content.Context
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import com.kdh.carculator.repo.CarRepository
import com.kdh.carculator.repo.ExpenseCategoryRepository
import com.kdh.carculator.repo.SettingsRepository
import kotlinx.coroutines.flow.first
import java.time.ZoneId

/** One-shot snapshot of the user's own records that the interpreter matches against. */
data class VoiceCatalog(
    val cars: List<Car>,
    val archivedCars: List<Car>,
    val categories: List<ExpenseCategory>,
    val distanceUnit: DistanceUnit,
    val currencyCode: String = "INR",
    val nowEpochMs: Long = System.currentTimeMillis(),
    val zoneId: ZoneId = ZoneId.systemDefault()
) {
    companion object {
        /** Splits raw lists: archived cars only suppress suggestions; deleted categories are ignored. */
        fun of(
            cars: List<Car>,
            categories: List<ExpenseCategory>,
            distanceUnit: DistanceUnit,
            currencyCode: String = "INR",
            nowEpochMs: Long = System.currentTimeMillis(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ) = VoiceCatalog(
            cars.filter { it.archivedAtEpochMs == null },
            cars.filter { it.archivedAtEpochMs != null },
            categories.filterNot { it.isDeleted },
            distanceUnit,
            currencyCode,
            nowEpochMs,
            zoneId
        )

        suspend fun load(context: Context): VoiceCatalog {
            val settings = SettingsRepository(context).get()
            return of(
                CarRepository(context).observeCars().first(),
                ExpenseCategoryRepository(context).observeActive().first(),
                settings?.distanceUnit ?: DistanceUnit.KM,
                settings?.currencyCode ?: "INR"
            )
        }
    }
}
