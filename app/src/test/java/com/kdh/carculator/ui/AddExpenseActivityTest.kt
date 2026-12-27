package com.kdh.carculator.ui

import android.content.Intent
import android.view.View
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import androidx.recyclerview.widget.RecyclerView
import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.R
import com.kdh.carculator.VoiceTestDatabase
import com.kdh.carculator.data.entity.Expense
import com.kdh.carculator.databinding.ActivityAddExpenseBinding
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class AddExpenseActivityTest {
    private lateinit var fixture: VoiceTestDatabase
    private val controllers = mutableListOf<ActivityController<AddExpenseActivity>>()
    private fun binding(controller: ActivityController<AddExpenseActivity>) =
        ActivityAddExpenseBinding.bind(controller.get().findViewById<android.view.ViewGroup>(R.id.contentContainer).getChildAt(0))

    @Before fun setup() { fixture = VoiceTestDatabase() }
    @After fun close() {
        controllers.forEach { it.pause().stop().destroy() }
        fixture.close()
    }

    private fun open(text: String = "Please add rupees 5000 as cost of fuel for Etios",
        id: String = UUID.randomUUID().toString()): ActivityController<AddExpenseActivity> {
        val controller = Robolectric.buildActivity(AddExpenseActivity::class.java,
            AddExpenseActivity.voiceIntent(fixture.context, id, listOf(text))).setup()
        controllers += controller
        fixture.await { binding(controller).spCategory.adapter != null || controller.get().isFinishing }
        return controller
    }

    private fun rows() = runBlocking { fixture.db.expenseDao().listAllForCar(fixture.car.id) }

    @Test fun prefillIsUnsavedINRAndEditsSurviveListEmissionsAndRotation() {
        val controller = open()
        var form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.tvCurrency.text.toString()).isEqualTo("INR")
        assertThat(form.etAmountMinor.text.toString()).isEqualTo("5000.00")
        assertThat(form.spVoiceCar.selectedItem.toString()).contains("TEST-01")
        assertThat(rows()).isEmpty()
        form.etAmountMinor.setText("6000.50")
        form.etNotes.setText("my edited note")
        form.etVendor.setText("my vendor")
        runBlocking {
            val category = fixture.db.expenseCategoryDao().getById("SYSTEM:FUEL")!!
            fixture.db.expenseCategoryDao().update(category.copy(name = "Fuel renamed"))
        }
        fixture.await { form.spCategory.selectedItem.toString() == "Fuel renamed" }
        controller.recreate()
        form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etAmountMinor.text.toString()).isEqualTo("6000.50")
        assertThat(form.etNotes.text.toString()).isEqualTo("my edited note")
        assertThat(form.etVendor.text.toString()).isEqualTo("my vendor")
        form.btnCancel.performClick()
        assertThat(rows()).isEmpty()
    }

    @Test fun unresolvedSelectorsAndInvalidEditedAmountsCannotSave() {
        val controller = open("add dollars 5000 as fuel cost for unknown")
        val form = binding(controller)
        assertThat(form.etAmountMinor.text.toString()).isEmpty()
        assertThat(form.spVoiceCar.selectedItemPosition).isEqualTo(0)
        assertThat(form.btnSave.isEnabled).isFalse()
        form.spVoiceCar.setSelection(1)
        form.etAmountMinor.setText("12.50")
        fixture.await { form.btnSave.isEnabled }
        form.etAmountMinor.setText("1.001")
        assertThat(form.btnSave.isEnabled).isFalse()
        form.etAmountMinor.setText("12.50")
        runBlocking { fixture.db.carDao().update(fixture.car.copy(archivedAtEpochMs = 1)) }
        fixture.await { form.spVoiceCar.adapter.count == 1 }
        assertThat(form.spVoiceCar.selectedItemPosition).isEqualTo(0)
        assertThat(form.btnSave.isEnabled).isFalse()
        assertThat(rows()).isEmpty()
    }

    @Test fun explicitSaveAndCommittedDraftRestoreInsertOnlyOnceButNewDraftCanMatch() {
        val id = UUID.randomUUID().toString()
        val controller = open(id = id)
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        form.btnSave.performClick()
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        assertThat(rows().single().amountMinor).isEqualTo(500000)
        val destination = shadowOf(controller.get()).nextStartedActivity
        assertThat(destination.getStringExtra("carId")).isEqualTo(fixture.car.id)
        val restored = open(id = id)
        fixture.await { restored.get().isFinishing }
        assertThat(rows()).hasSize(1)
        val independent = open()
        fixture.await { binding(independent).btnSave.isEnabled }
        binding(independent).btnSave.performClick()
        fixture.await { independent.get().isFinishing }
        assertThat(rows()).hasSize(2)
    }

    @Test fun aggregateRejectionRetainsEditsAndSuccessfulBoundarySaveOpensRealDetailCollectors() {
        val now = 1700000000000L
        runBlocking {
            fixture.db.expenseDao().insert(Expense("old", fixture.car.id, "SYSTEM:FUEL",
                500000, "INR", now, null, null, null, null, now, now))
        }
        val controller = open()
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        val tooLarge = BigDecimal.valueOf(Long.MAX_VALUE - 499999, 2).toPlainString()
        form.etAmountMinor.setText(tooLarge)
        form.etVendor.setText("retain me")
        form.btnSave.performClick()
        fixture.await { form.tvVoiceStatus.text.toString().contains("safe total") }
        assertThat(rows()).hasSize(1)
        assertThat(form.etAmountMinor.text.toString()).isEqualTo(tooLarge)
        assertThat(form.etVendor.text.toString()).isEqualTo("retain me")
        assertThat(controller.get().isFinishing).isFalse()
        form.etAmountMinor.setText(BigDecimal.valueOf(Long.MAX_VALUE - 500000, 2).toPlainString())
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        val detail = Robolectric.buildActivity(CarDetailActivity::class.java,
            shadowOf(controller.get()).nextStartedActivity).setup()
        try {
            fixture.await { detail.get().findViewById<android.widget.TextView>(R.id.tvSummaryTotalCost).text.isNotEmpty() }
            assertThat(rows()).hasSize(2)
            assertVisibleVendor(detail.get(), "retain me")
        } finally {
            detail.pause().stop().destroy()
        }
    }

    private fun assertVisibleVendor(detail: CarDetailActivity, vendor: String) {
        val recycler = detail.findViewById<RecyclerView>(R.id.recyclerExpenses)
        fixture.await { recycler.adapter!!.itemCount > 1 }
        @Suppress("UNCHECKED_CAST")
        val adapter = recycler.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
        val vendors = (0 until adapter.itemCount).filter { adapter.getItemViewType(it) == 1 }.map {
            val holder = adapter.createViewHolder(recycler, 1)
            adapter.bindViewHolder(holder, it)
            holder.itemView.findViewById<android.widget.TextView>(R.id.tvVendor).text.toString()
        }
        assertThat(vendors).contains(vendor)
    }

    @Test fun failedWriteCanRetryAndOlderSavedExpenseIsExpandedPastFirstPage() {
        val now = System.currentTimeMillis()
        runBlocking {
            repeat(12) {
                fixture.db.expenseDao().insert(Expense("future-$it", fixture.car.id, "SYSTEM:FUEL",
                    1, "INR", now + 366L * 86400000 + it, null, null, null, null, now, now))
            }
        }
        val sql = fixture.db.openHelper.writableDatabase
        sql.execSQL("CREATE TRIGGER reject_insert BEFORE INSERT ON expense BEGIN SELECT RAISE(ABORT, 'write failed'); END")
        val controller = open()
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        form.etVendor.setText("new voice expense")
        form.btnSave.performClick()
        fixture.await { form.tvVoiceStatus.text.toString().contains("Could not") && form.btnSave.isEnabled }
        assertThat(rows()).hasSize(12)
        sql.execSQL("DROP TRIGGER reject_insert")
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        val detail = Robolectric.buildActivity(CarDetailActivity::class.java,
            shadowOf(controller.get()).nextStartedActivity).setup()
        try {
            assertVisibleVendor(detail.get(), "new voice expense")
            assertThat(rows()).hasSize(13)
        } finally {
            detail.pause().stop().destroy()
        }
    }

    @Test fun backDiscardsWithoutWriting() {
        val controller = open()
        fixture.await { binding(controller).btnSave.isEnabled }
        controller.get().onBackPressedDispatcher.onBackPressed()
        assertThat(controller.get().isFinishing).isTrue()
        assertThat(shadowOf(controller.get()).nextStartedActivity).isNull()
        assertThat(rows()).isEmpty()
    }

    @Test fun backLikeCancelOpensTheQueuedOdometerDraft() {
        val controller = open("fuel 3000 rupees for Etios odometer 45000")
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        form.btnVoiceOdometer.performClick()
        // With the drawer open, Back only closes the drawer and keeps the form.
        val drawer = controller.get().findViewById<DrawerLayout>(R.id.drawerLayout)
        drawer.openDrawer(GravityCompat.START, false)
        var drawerState = DrawerLayout.STATE_IDLE
        drawer.addDrawerListener(object : DrawerLayout.SimpleDrawerListener() {
            override fun onDrawerStateChanged(newState: Int) { drawerState = newState }
        })
        controller.get().onBackPressedDispatcher.onBackPressed()
        assertThat(drawerState).isEqualTo(DrawerLayout.STATE_SETTLING)
        assertThat(controller.get().isFinishing).isFalse()
        assertThat(shadowOf(controller.get()).nextStartedActivity).isNull()
        // Robolectric doesn't draw, so the closing animation never settles by itself.
        drawer.closeDrawer(GravityCompat.START, false)
        controller.get().onBackPressedDispatcher.onBackPressed()
        assertThat(controller.get().isFinishing).isTrue()
        val started = shadowOf(controller.get()).nextStartedActivity
        assertThat(started.component!!.className).isEqualTo(AddOdometerActivity::class.java.name)
        assertThat(started.getStringArrayListExtra("voiceHypotheses"))
            .containsExactly("fuel 3000 rupees for Etios odometer 45000")
        assertThat(rows()).isEmpty()
    }

    @Test fun failedInitialLoadOffersRetryWithoutCreatingAnExpense() {
        val sql = fixture.db.openHelper.writableDatabase
        val schema = sql.query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = 'expense'").use {
            it.moveToFirst()
            it.getString(0)
        }
        sql.execSQL("DROP TABLE expense")
        val controller = Robolectric.buildActivity(AddExpenseActivity::class.java,
            AddExpenseActivity.voiceIntent(fixture.context, UUID.randomUUID().toString(),
                listOf("add 5000 as fuel cost for Etios"))).setup()
        controllers += controller
        val form = binding(controller)
        fixture.await { form.btnVoiceRetry.visibility == View.VISIBLE }
        assertThat(form.btnSave.isEnabled).isFalse()
        sql.execSQL(schema)
        form.btnVoiceRetry.performClick()
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etAmountMinor.text.toString()).isEqualTo("5000.00")
        assertThat(rows()).isEmpty()
    }

    @Test fun noEligibleRecordsKeepSaveDisabled() {
        runBlocking {
            fixture.db.carDao().delete(fixture.car)
            fixture.db.expenseCategoryDao().observeActive().let { flow ->
                flow.first().forEach { fixture.db.expenseCategoryDao().update(it.copy(isDeleted = true)) }
            }
        }
        val form = binding(open())
        assertThat(form.spVoiceCar.adapter.count).isEqualTo(1)
        assertThat(form.spCategory.adapter.count).isEqualTo(1)
        assertThat(form.btnSave.isEnabled).isFalse()
    }

    @Test @Config(sdk = [26])
    fun manualCreateAndEditStillUseExistingPathOnMinimumOS() {
        val controller = Robolectric.buildActivity(AddExpenseActivity::class.java,
            Intent(fixture.context, AddExpenseActivity::class.java).putExtra("carId", fixture.car.id)).setup()
        controllers += controller
        val form = binding(controller)
        fixture.await { form.spCategory.adapter.count > 0 }
        assertThat(form.voiceFields.visibility).isEqualTo(View.GONE)
        form.etAmountMinor.setText("12.50")
        form.btnSave.performClick()
        fixture.await { rows().size == 1 }
        val editor = Robolectric.buildActivity(AddExpenseActivity::class.java,
            Intent(fixture.context, AddExpenseActivity::class.java).putExtra("carId", fixture.car.id)
                .putExtra("expenseId", rows().single().id)).setup()
        controllers += editor
        val editForm = binding(editor)
        fixture.await { editForm.btnDelete.visibility == View.VISIBLE }
        editForm.etAmountMinor.setText("15.00")
        editForm.btnSave.performClick()
        fixture.await { rows().single().amountMinor == 1500L }
    }
    @Test fun suggestionChipsChangeNothingUntilTapped() {
        val controller = open("Please just put 5000 fuel Ethios")
        val form = binding(controller)
        fixture.await { form.cgVoiceSuggestions.childCount == 1 }
        assertThat(form.etAmountMinor.text.toString()).isEqualTo("5000.00")
        assertThat(form.spVoiceCar.selectedItemPosition).isEqualTo(0)
        assertThat(form.btnSave.isEnabled).isFalse()
        val chip = form.cgVoiceSuggestions.getChildAt(0) as com.google.android.material.chip.Chip
        assertThat(chip.text.toString()).contains("TEST-01")
        chip.performClick()
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.spVoiceCar.selectedItem.toString()).contains("TEST-01")
        controller.recreate()
        val restored = binding(controller)
        fixture.await { restored.btnSave.isEnabled }
        assertThat(restored.cgVoiceSuggestions.childCount).isEqualTo(0)
        assertThat(rows()).isEmpty()
    }

    @Test fun aSpokenYearIsOnlyAnAmountChip() {
        val form = binding(open("add insurance for 2025 for Etios"))
        fixture.await { form.cgVoiceSuggestions.childCount == 1 }
        assertThat(form.etAmountMinor.text.toString()).isEmpty()
        assertThat(form.spCategory.selectedItem.toString()).isEqualTo("Insurance")
        assertThat(form.spVoiceCar.selectedItem.toString()).contains("TEST-01")
        assertThat(form.btnSave.isEnabled).isFalse()
        val chip = form.cgVoiceSuggestions.getChildAt(0) as com.google.android.material.chip.Chip
        assertThat(chip.text.toString()).contains("2025.00")
        chip.performClick()
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etAmountMinor.text.toString()).isEqualTo("2025.00")
        assertThat(rows()).isEmpty()
    }

    @Test fun unsupportedSpeechOpensAnEmptyFormWithItsReason() {
        val form = binding(open("delete the fuel expense"))
        fixture.await { form.tvVoiceStatus.text.contains("Fill in the fields yourself") }
        assertThat(form.etAmountMinor.text.toString()).isEmpty()
        assertThat(form.spVoiceCar.selectedItemPosition).isEqualTo(0)
        assertThat(form.spCategory.selectedItemPosition).isEqualTo(0)
    }

    @Test fun heardDistanceIsNotSavedAndCanFollowAsItsOwnOdometerDraft() {
        val controller = open("fuel 3000 rupees for Etios odometer 45000 yesterday")
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etOdometerMeters.text.toString()).isEmpty()
        assertThat(form.tvVoiceStatus.text.toString()).contains("Heard 45,000 km — not saved")
        assertThat(form.tvVoiceStatus.text.toString()).contains("Spoken date applied")
        form.btnVoiceOdometer.performClick()
        assertThat(form.btnVoiceOdometer.visibility).isEqualTo(View.GONE)
        assertThat(form.tvVoiceStatus.text.toString()).contains("opens after you save")
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        // Robolectric returns the most recent start first: the odometer draft sits on top of the car page.
        val started = generateSequence { shadowOf(controller.get()).nextStartedActivity }.toList()
        assertThat(started.map { it.component!!.className })
            .containsExactly(AddOdometerActivity::class.java.name, CarDetailActivity::class.java.name).inOrder()
        assertThat(started[0].getStringArrayListExtra("voiceHypotheses"))
            .containsExactly("fuel 3000 rupees for Etios odometer 45000 yesterday")
        assertThat(rows().single().odometerAtMeters).isNull()
    }

    @Test fun configuredUsdIsShownAndSavedOnTheVoiceDraft() {
        runBlocking {
            val settings = fixture.db.appSettingsDao().get()!!
            fixture.db.appSettingsDao().update(settings.copy(currencyCode = "USD"))
        }
        val controller = open("Please add 5000 as cost of fuel for Etios")
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.tvCurrency.text.toString()).isEqualTo("USD")
        form.btnSave.performClick()
        fixture.await { controller.get().isFinishing }
        assertThat(rows().single().currencyCode).isEqualTo("USD")
    }

    @Test fun decimalAmountPrefillsAndReparseResetsSpokenDate() {
        val controller = open("paid 12.50 for fuel yesterday")
        val form = binding(controller)
        fixture.await { form.btnSave.isEnabled }
        assertThat(form.etAmountMinor.text.toString()).isEqualTo("12.50")
        val yesterday = form.tvSelectedDate.text.toString()
        form.etVoiceTranscript.setText("paid 20 for fuel")
        form.btnVoiceReparse.performClick()
        fixture.await { form.etAmountMinor.text.toString() == "20.00" }
        assertThat(form.tvSelectedDate.text.toString()).isNotEqualTo(yesterday)
        assertThat(rows()).isEmpty()
    }

    @Test fun tappingOneAmountConflictChipClearsTheOthers() {
        val form = binding(open("add 5000 and 2000 for fuel"))
        fixture.await { form.cgVoiceSuggestions.childCount >= 2 }
        assertThat(form.etAmountMinor.text.toString()).isEmpty()
        (form.cgVoiceSuggestions.getChildAt(0) as com.google.android.material.chip.Chip).performClick()
        fixture.await { form.etAmountMinor.text.toString().isNotEmpty() }
        assertThat(form.cgVoiceSuggestions.childCount).isEqualTo(0)
        assertThat(rows()).isEmpty()
    }

    @Test fun debugPanelIsOptInAndCopyMarksTheClipSensitive() {
        val form = binding(open())
        fixture.await { form.btnSave.isEnabled }
        val panel = form.voiceDebug
        assertThat(panel.root.visibility).isEqualTo(View.VISIBLE)
        assertThat(panel.tvVoiceDebug.visibility).isEqualTo(View.GONE)
        panel.swVoiceDebug.isChecked = true
        assertThat(panel.tvVoiceDebug.text.toString()).contains("route: Intent(id=ADD_EXPENSE)")
        panel.btnCopyTranscript.performClick()
        val clip = fixture.context.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assertThat(clip.getItemAt(0).text.toString()).isEqualTo("Please add rupees 5000 as cost of fuel for Etios")
        assertThat(clip.description.extras!!.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE)).isTrue()
    }
}
