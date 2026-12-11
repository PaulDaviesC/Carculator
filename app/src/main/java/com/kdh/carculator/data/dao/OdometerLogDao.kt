package com.kdh.carculator.data.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.kdh.carculator.data.entity.OdometerLog
import kotlinx.coroutines.flow.Flow

@Dao
interface OdometerLogDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(log: OdometerLog)

    @Update
    suspend fun update(log: OdometerLog)

    @Delete
    suspend fun delete(log: OdometerLog)

    @Query("SELECT * FROM odometer_log WHERE carId = :carId ORDER BY readingAtEpochMs DESC")
    fun observeForCar(carId: String): Flow<List<OdometerLog>>

    @Query("SELECT * FROM odometer_log WHERE carId = :carId ORDER BY readingAtEpochMs DESC LIMIT 1")
    suspend fun getLatestForCar(carId: String): OdometerLog?

    @Query("""
        SELECT MAX(readingMeters) - MIN(readingMeters)
        FROM odometer_log
        WHERE carId = :carId
    """)
    suspend fun getTotalDistanceMeters(carId: String): Long?

    @Query("SELECT * FROM odometer_log WHERE id = :id")
    suspend fun getById(id: String): OdometerLog?

    /** The plausibility reference: the highest reading, newest first among equal readings. */
    @Query("SELECT * FROM odometer_log WHERE carId = :carId ORDER BY readingMeters DESC, readingAtEpochMs DESC LIMIT 1")
    suspend fun getHighestForCar(carId: String): OdometerLog?

    @Query("SELECT * FROM odometer_log WHERE carId = :carId ORDER BY readingAtEpochMs DESC LIMIT 1")
    fun observeLatestForCar(carId: String): Flow<OdometerLog?>

    @Query("SELECT MAX(readingMeters) - MIN(readingMeters) FROM odometer_log WHERE carId = :carId")
    fun observeTotalDistanceMeters(carId: String): Flow<Long?>
}
