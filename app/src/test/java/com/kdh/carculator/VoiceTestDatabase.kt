package com.kdh.carculator

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.kdh.carculator.data.DatabaseProvider
import com.kdh.carculator.data.KdhDatabase
import com.kdh.carculator.data.entity.Car
import kotlinx.coroutines.runBlocking
import android.os.Looper
import org.robolectric.Shadows.shadowOf

class VoiceTestDatabase : AutoCloseable {
    val context: Context = ApplicationProvider.getApplicationContext()
    val db: KdhDatabase = Room.inMemoryDatabaseBuilder(context, KdhDatabase::class.java)
        .allowMainThreadQueries().build()
    val car = Car("etios", "TEST-01", "Etios", 1700000000000, null)

    init {
        val companion = KdhDatabase::class.java.getDeclaredField("Companion").get(null)
        for (method in listOf("createViewsAndTriggers", "seedDefaults")) {
            KdhDatabase.Companion::class.java
                .getDeclaredMethod(method, androidx.sqlite.db.SupportSQLiteDatabase::class.java)
                .apply { isAccessible = true }.invoke(companion, db.openHelper.writableDatabase)
        }
        DatabaseProvider::class.java.getDeclaredField("db").apply { isAccessible = true }.set(null, db)
        runBlocking { db.carDao().insert(car) }
    }

    override fun close() {
        db.close()
        DatabaseProvider::class.java.getDeclaredField("db").apply { isAccessible = true }.set(null, null)
    }

    fun await(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Timed out waiting for UI/database state" }
            Thread.sleep(10)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }
}
