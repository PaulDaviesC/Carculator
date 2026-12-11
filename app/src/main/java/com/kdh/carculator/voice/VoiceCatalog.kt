package com.kdh.carculator.voice

import android.content.Context
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.ExpenseCategory
import com.kdh.carculator.repo.CarRepository
import com.kdh.carculator.repo.ExpenseCategoryRepository
import com.kdh.carculator.repo.SettingsRepository
import kotlinx.coroutines.flow.first

/** One-shot snapshot of the user's own records that the interpreter matches against. */
data class VoiceCatalog(
    val cars: List<Car>,
    val archivedCars: List<Car>,
    val categories: List<ExpenseCategory>,
    val distanceUnit: DistanceUnit
) {
    companion object {
        /** Splits raw lists: archived cars only suppress suggestions; deleted categories are ignored. */
        fun of(cars: List<Car>, categories: List<ExpenseCategory>, distanceUnit: DistanceUnit) = VoiceCatalog(
            cars.filter { it.archivedAtEpochMs == null },
            cars.filter { it.archivedAtEpochMs != null },
            categories.filterNot { it.isDeleted },
            distanceUnit
        )

        suspend fun load(context: Context): VoiceCatalog = of(
            CarRepository(context).observeCars().first(),
            ExpenseCategoryRepository(context).observeActive().first(),
            SettingsRepository(context).get()?.distanceUnit ?: DistanceUnit.KM
        )
    }
}
