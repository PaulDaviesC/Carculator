package com.kdh.carculator.ui

import android.content.Intent
import android.view.View
import com.google.android.material.chip.Chip
import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.R
import com.kdh.carculator.VoiceTestDatabase
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.databinding.ActivityAddOdometerBinding
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class AddOdometerActivityTest {
    private lateinit var fixture: VoiceTestDatabase
    private val controllers = mutableListOf<ActivityController<AddOdometerActivity>>()
    private fun binding(controller: ActivityController<AddOdometerActivity>) =
        ActivityAddOdometerBinding.bind(controller.get().findViewById<android.view.ViewGroup>(R.id.contentContainer).getChildAt(0))

    @Before fun setup() { fixture = VoiceTestDatabase() }
    @After fun close() {
        controllers.forEach { it.pause().stop().destroy() }
        fixture.close()
    }

    private fun open(text: String, id: String = UUID.randomUUID().toString()): ActivityController<AddOdometerActivity> {
        val controller = Robolectric.buildActivity(AddOdometerActivity::class.java,
            AddOdometerActivity.voiceIntent(fixture.context, id, listOf(text))).setup()
        controllers += controller
        fixture.await { binding(controller).spVoiceCar.adapter != null || controller.get().isFinishing }
        return controller
    }

    private fun rows() = runBlocking { fixture.db.odometerLogDao().observeForCar(fixture.car.id).first() }

    @Test fun prefillShowsHeardAndSavedValuesAndSavesOnce() {
        val id = UUID.randomUUID().toString()
        val controller = open("update mileage at 45,000 kilometer for Etios", id)
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etReading.text.toString()).isEqualTo("45000")
        assertThat(form.spVoiceCar.selectedItem.toString()).contains("TEST-01")
        assertThat(form.tvSpoken.text.toString()).contains("45,000 km")
        assertThat(form.tvConverted.text.toString()).contains("45,000 km")
        assertThat(form.tvHighest.text.toString()).isEqualTo(fixture.context.getString(R.string.odometer_no_readings))
        assertThat(rows()).isEmpty()
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        val carPage = shadowOf(controller.get()).nextStartedActivity
        assertThat(carPage.component!!.className).isEqualTo(CarDetailActivity::class.java.name)
        assertThat(carPage.getStringExtra("carId")).isEqualTo(fixture.car.id)
        val saved = rows().single()
        assertThat(saved.id).isEqualTo(id)
        assertThat(saved.readingMeters).isEqualTo(45_000_000L)
        assertThat(saved.source).isEqualTo("VOICE")
        val replay = open("update mileage at 45,000 kilometer for Etios", id)
        fixture.await { replay.get().isFinishing }
        assertThat(rows()).hasSize(1)
    }

    @Test fun implausibleReadingNeedsAConfirmationThatResetsOnEveryChange() {
        val now = System.currentTimeMillis()
        runBlocking {
            fixture.db.odometerLogDao().insert(OdometerLog("old", fixture.car.id, 45_000_000L, now - 3_600_000L,
                "USER", null, now))
        }
        val controller = open("odometer 4,50,000 km for Etios")
        val form = binding(controller)
        fixture.await { form.cbConfirmImplausible.visibility == View.VISIBLE }
        assertThat(form.tvHighest.text.toString()).contains("45,000 km")
        assertThat(form.tvImplausible.text.toString()).contains("1,500 km per day")
        assertThat(form.btnSave.isEnabled).isFalse()
        form.cbConfirmImplausible.isChecked = true
        assertThat(form.btnSave.isEnabled).isTrue()
        form.etReading.setText("450001")
        assertThat(form.cbConfirmImplausible.isChecked).isFalse()
        assertThat(form.btnSave.isEnabled).isFalse()
        form.cbConfirmImplausible.isChecked = true
        form.spVoiceUnit.setSelection(1)
        fixture.await { !form.cbConfirmImplausible.isChecked }
        form.spVoiceUnit.setSelection(0)
        fixture.await { form.cbConfirmImplausible.visibility == View.VISIBLE }
        form.etReading.setText("45500")
        assertThat(form.cbConfirmImplausible.visibility).isEqualTo(View.GONE)
        assertThat(form.btnSave.isEnabled).isTrue()
        form.btnCancel.performClick()
        assertThat(rows().map { it.id }).containsExactly("old")
    }

    @Test fun aConfirmationCoversOnlyTheReasonsItShowed() {
        val now = System.currentTimeMillis()
        val dao = fixture.db.odometerLogDao()
        runBlocking { dao.insert(OdometerLog("old", fixture.car.id, 45_000_000L, now - 3_600_000L, "USER", null, now)) }
        val controller = open("odometer 100000 km for Etios")
        val form = binding(controller)
        fixture.await { form.cbConfirmImplausible.visibility == View.VISIBLE }
        assertThat(form.tvImplausible.text.toString()).contains("1,500 km per day")
        form.cbConfirmImplausible.isChecked = true
        // Before Save, a manual reading makes the value lower than the highest: a reason never shown.
        val manual = OdometerLog("manual", fixture.car.id, 120_000_000L, now - 60_000L, "USER", null, now)
        runBlocking { dao.insert(manual) }
        form.btnSave.performClick()
        fixture.await { form.tvHighest.text.contains("120,000 km") }
        assertThat(form.tvVoiceStatus.text.toString())
            .contains(fixture.context.getString(R.string.odometer_changed_confirm))
        assertThat(form.tvImplausible.text.toString()).contains("lower than the highest reading")
        assertThat(form.tvImplausible.text.toString()).doesNotContain("1,500 km per day")
        assertThat(form.cbConfirmImplausible.isChecked).isFalse()
        assertThat(form.btnSave.isEnabled).isFalse()
        assertThat(rows().map { it.id }).containsExactly("old", "manual")
        form.cbConfirmImplausible.isChecked = true
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        assertThat(rows()).hasSize(3)
    }

    @Test fun chooserPickKeepsBareNumberAsChipAndRestoreKeepsEdits() {
        val controller = open("add 5000 for my Etios car")
        var form = binding(controller)
        fixture.await { form.cgVoiceSuggestions.childCount == 1 }
        assertThat(form.etReading.text.toString()).isEmpty()
        assertThat(form.btnSave.isEnabled).isFalse()
        val chip = form.cgVoiceSuggestions.getChildAt(0) as Chip
        assertThat(chip.text.toString()).contains("5,000 km")
        chip.performClick()
        assertThat(form.etReading.text.toString()).isEqualTo("5000")
        form.etReading.setText("5100")
        controller.recreate()
        form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etReading.text.toString()).isEqualTo("5100")
        assertThat(form.cgVoiceSuggestions.childCount).isEqualTo(0)
    }

    @Test fun spokenMilesSurviveRecreateAndSaveTheConvertedReading() {
        val controller = open("update odometer to 28,000 miles for Etios")
        var form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.spVoiceUnit.selectedItemPosition).isEqualTo(1)
        assertThat(form.tvConverted.text.toString()).contains("45,061.63 km")
        controller.recreate()
        form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etReading.text.toString()).isEqualTo("28000")
        assertThat(form.spVoiceUnit.selectedItemPosition).isEqualTo(1)
        assertThat(form.tvConverted.text.toString()).contains("45,061.63 km")
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        assertThat(rows().single().readingMeters).isEqualTo(45_061_632L)
    }

    @Test fun withoutASpokenUnitTheAppUnitIsUsedAndKeptAfterRecreate() {
        runBlocking {
            val settings = fixture.db.appSettingsDao().get()!!
            fixture.db.appSettingsDao().update(settings.copy(distanceUnit = DistanceUnit.MILE))
        }
        val controller = open("add 5000 for my Etios car")
        var form = binding(controller)
        fixture.await { form.cgVoiceSuggestions.childCount == 1 }
        assertThat(form.spVoiceUnit.selectedItemPosition).isEqualTo(1)
        form.etReading.setText("5000")
        fixture.await { form.btnSave.isEnabled }
        controller.recreate()
        form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.spVoiceUnit.selectedItemPosition).isEqualTo(1)
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        assertThat(rows().single().readingMeters).isEqualTo(8_046_720L)
    }

    @Test fun spokenDateIsVisibleEditableAndReparseClearsAStaleReading() {
        val controller = open("odometer 45000 yesterday")
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.tvSelectedDate.visibility).isEqualTo(View.VISIBLE)
        assertThat(form.tvSelectedDate.text.toString()).isNotEmpty()
        assertThat(form.btnPickDate.visibility).isEqualTo(View.VISIBLE)
        val spokenDate = form.tvSelectedDate.text.toString()
        form.etVoiceTranscript.setText("odometer reading")
        form.btnVoiceReparse.performClick()
        fixture.await { form.etReading.text.toString().isEmpty() }
        assertThat(form.tvSelectedDate.text.toString()).isNotEqualTo(spokenDate)
        assertThat(rows()).isEmpty()
    }

    @Test fun manualModeIsUnchanged() {
        val controller = Robolectric.buildActivity(AddOdometerActivity::class.java,
            Intent(fixture.context, AddOdometerActivity::class.java).putExtra("carId", fixture.car.id)).setup()
        controllers += controller
        val form = binding(controller)
        fixture.await { form.tilReading.hint.toString() == "Odometer (KM)" }
        assertThat(form.voiceFields.visibility).isEqualTo(View.GONE)
        assertThat(form.voiceReadingFields.visibility).isEqualTo(View.GONE)
    }
}
