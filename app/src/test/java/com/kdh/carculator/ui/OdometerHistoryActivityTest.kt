package com.kdh.carculator.ui

import android.content.DialogInterface
import android.content.Intent
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.RecyclerView
import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.R
import com.kdh.carculator.VoiceTestDatabase
import com.kdh.carculator.data.entity.OdometerLog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class OdometerHistoryActivityTest {
    private lateinit var fixture: VoiceTestDatabase
    private val now = 1_800_000_000_000L

    @Before fun setup() {
        fixture = VoiceTestDatabase()
        runBlocking {
            val dao = fixture.db.odometerLogDao()
            dao.insert(OdometerLog("initial", fixture.car.id, 10_000_000L, now - 1000, "USER", AddCarActivity.INITIAL_NOTE, now))
            dao.insert(OdometerLog("voice", fixture.car.id, 12_000_000L, now, "VOICE", null, now))
        }
    }
    @After fun close() = fixture.close()

    private fun rows() = runBlocking { fixture.db.odometerLogDao().observeForCar(fixture.car.id).first() }

    private fun RecyclerView.row(position: Int): View {
        measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY))
        layout(0, 0, 1080, 1920)
        return findViewHolderForAdapterPosition(position)!!.itemView
    }

    @Test fun deleteNeedsConfirmationAndTheInitialReadingWarnsAboutMileage() {
        val controller = Robolectric.buildActivity(OdometerHistoryActivity::class.java,
            Intent(fixture.context, OdometerHistoryActivity::class.java).putExtra("carId", fixture.car.id)).setup()
        val list = controller.get().findViewById<RecyclerView>(R.id.rvReadings)
        fixture.await { list.adapter!!.itemCount == 2 }
        assertThat(list.row(0).findViewById<android.widget.TextView>(R.id.tvMeta).text.toString()).contains("Voice")
        val initial = list.row(1)
        assertThat(initial.findViewById<android.widget.TextView>(R.id.tvMeta).text.toString()).contains("Initial")
        val delete = initial.findViewById<View>(R.id.btnDeleteReading)
        assertThat(delete.contentDescription.toString()).contains("10,000 km")
        delete.performClick()
        var dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertThat(dialog.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString())
            .contains("Mileage card")
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        assertThat(rows()).hasSize(2)
        list.row(1).findViewById<View>(R.id.btnDeleteReading).performClick()
        dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        fixture.await { list.adapter!!.itemCount == 1 }
        assertThat(rows().map { it.id }).containsExactly("voice")
        controller.pause().stop().destroy()
    }

    @Test fun carPageCardsRefreshAfterADelete() {
        val controller = Robolectric.buildActivity(CarDetailActivity::class.java,
            Intent(fixture.context, CarDetailActivity::class.java).putExtra("carId", fixture.car.id)).setup()
        val latest = controller.get().findViewById<android.widget.TextView>(R.id.tvLatestOdo)
        val mileage = controller.get().findViewById<android.widget.TextView>(R.id.tvSummaryMileage)
        fixture.await { latest.text.contains("12,000 km") && mileage.text.toString() == "2,000 km" }
        runBlocking { fixture.db.odometerLogDao().delete(rows().first { it.id == "voice" }) }
        fixture.await { latest.text.contains("10,000 km") && mileage.text.toString() == "0 km" }
        controller.pause().stop().destroy()
    }
}
