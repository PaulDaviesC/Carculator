package com.kdh.carculator.ui

import android.app.Activity
import android.app.DatePickerDialog
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.GravityCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.DynamicColors
import com.kdh.carculator.databinding.ActivityAddExpenseBinding
import com.kdh.carculator.data.entity.Expense
import com.kdh.carculator.repo.ExpenseRepository
import com.kdh.carculator.repo.ExpenseCategoryRepository
import com.kdh.carculator.util.Formatters
import com.kdh.carculator.repo.SettingsRepository
import kotlinx.coroutines.flow.collectLatest
import java.math.BigDecimal
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.UUID

class AddExpenseActivity : BaseDrawerActivity() {
    private var voiceEditor: VoiceExpenseEditor? = null
    private lateinit var binding: ActivityAddExpenseBinding
    private lateinit var repo: ExpenseRepository
    private lateinit var catRepo: ExpenseCategoryRepository
    private lateinit var settingsRepo: SettingsRepository

    private var categoryIds: List<String> = emptyList()
    private var selectedEpochMs: Long = System.currentTimeMillis()
    private var configuredCurrency: String = "INR"
    private var editingExpenseId: String? = null
    private val speakAgain = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val heard = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS).orEmpty()
            val truncated = result.data?.getBooleanExtra(VoiceCaptureActivity.EXTRA_TRUNCATED, false) == true
            voiceEditor?.onSpokenAgain(heard, truncated)
        }
    }

    fun speakAgainFromReview() {
        speakAgain.launch(Intent(this, VoiceCaptureActivity::class.java))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        binding = ActivityAddExpenseBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repo = ExpenseRepository(this)
        catRepo = ExpenseCategoryRepository(this)
        settingsRepo = SettingsRepository(this)

        if (intent.getBooleanExtra(EXTRA_VOICE_MODE, false)) {
            val id = intent.getStringExtra(EXTRA_VOICE_ID)
            val hypotheses = VoiceReviewUi.hypotheses(intent.getStringArrayListExtra(EXTRA_VOICE_HYPOTHESES),
                intent.getStringExtra(EXTRA_VOICE_TEXT))
            val validId = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
            if (!validId || hypotheses == null) {
                finish()
                return
            }
            val editor = VoiceExpenseEditor(this, binding, repo, catRepo, id!!, hypotheses,
                savedInstanceState?.getBundle("voiceEditor"),
                intent.getBooleanExtra(EXTRA_VOICE_TRUNCATED, false))
            voiceEditor = editor
            // Back is Cancel, so an odometer draft queued from this form still opens.
            onBackPressedDispatcher.addCallback(this) {
                val drawer = baseBinding.drawerLayout
                if (drawer.isDrawerOpen(GravityCompat.START)) drawer.closeDrawer(GravityCompat.START)
                else editor.cancel()
            }
            return
        }

        val carId = intent.getStringExtra("carId")
        if (carId == null) { finish(); return }
        editingExpenseId = intent.getStringExtra("expenseId")

        lifecycleScope.launch {
            val s = settingsRepo.get()
            configuredCurrency = s?.currencyCode ?: "INR"
            binding.tvCurrency.text = configuredCurrency
        }

        val adapter = ArrayAdapter<String>(this, android.R.layout.simple_spinner_dropdown_item, mutableListOf())
        binding.spCategory.adapter = adapter

        lifecycleScope.launch {
            catRepo.observeActive().collectLatest { list ->
                categoryIds = list.map { it.id }
                adapter.clear()
                adapter.addAll(list.map { it.name })
                adapter.notifyDataSetChanged()

                val id = editingExpenseId
                if (id != null) {
                    val existing = repo.getById(id)
                    if (existing != null) {
                        configuredCurrency = existing.currencyCode
                        binding.tvCurrency.text = configuredCurrency
                        selectedEpochMs = existing.occurredAtEpochMs
                        updateSelectedDateLabel()
                        binding.etAmountMinor.setText(BigDecimal(existing.amountMinor).divide(BigDecimal(100)).toPlainString())
                        binding.etOdometerMeters.setText(existing.odometerAtMeters?.toString() ?: "")
                        binding.etVendor.setText(existing.vendor ?: "")
                        binding.etNotes.setText(existing.notes ?: "")
                        val selIndex = categoryIds.indexOf(existing.categoryId)
                        if (selIndex >= 0) binding.spCategory.setSelection(selIndex)
                        binding.btnSave.setText(com.kdh.carculator.R.string.update)
                        binding.btnDelete.visibility = android.view.View.VISIBLE
                    }
                }
            }
        }

        updateSelectedDateLabel()
        binding.btnPickDate.setOnClickListener {
            val cal = Calendar.getInstance().apply { timeInMillis = selectedEpochMs }
            DatePickerDialog(
                this,
                { _, year, month, dayOfMonth ->
                    val c = Calendar.getInstance().apply {
                        set(Calendar.YEAR, year)
                        set(Calendar.MONTH, month)
                        set(Calendar.DAY_OF_MONTH, dayOfMonth)
                        set(Calendar.HOUR_OF_DAY, 0)
                        set(Calendar.MINUTE, 0)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    selectedEpochMs = c.timeInMillis
                    updateSelectedDateLabel()
                },
                cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)
            ).show()
        }

        binding.btnCancel.setOnClickListener { finish() }
        binding.btnDelete.setOnClickListener {
            val id = editingExpenseId
            if (id == null) return@setOnClickListener
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(getString(com.kdh.carculator.R.string.delete))
                .setMessage(getString(com.kdh.carculator.R.string.confirm_delete))
                .setPositiveButton(com.kdh.carculator.R.string.delete) { _, _ ->
                    lifecycleScope.launch {
                        try {
                            val existing = repo.getById(id)
                            if (existing != null) {
                                repo.delete(existing)
                            }
                            finish()
                        } catch (t: Throwable) {
                            Toast.makeText(this@AddExpenseActivity, t.message ?: "Error", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                .setNegativeButton(com.kdh.carculator.R.string.cancel, null)
                .show()
        }
        binding.btnSave.setOnClickListener {
            val amountMajorStr = binding.etAmountMinor.text?.toString()?.trim()
            val amountMajor = amountMajorStr?.toBigDecimalOrNull()
            val selectedPos = binding.spCategory.selectedItemPosition
            val categoryId = categoryIds.getOrNull(selectedPos)
            val odo = binding.etOdometerMeters.text?.toString()?.toLongOrNull()
            val vendor = binding.etVendor.text?.toString()?.trim().takeIf { it?.isNotEmpty() == true }
            val notes = binding.etNotes.text?.toString()?.trim().takeIf { it?.isNotEmpty() == true }

            if (amountMajor == null || categoryId == null) {
                if (amountMajor == null) binding.tilAmount.error = "Required"
                Toast.makeText(this, "Fill amount and category", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            binding.tilAmount.error = null

            val amountMinor = Formatters.majorToMinorCurrency(amountMajor)
            val now = System.currentTimeMillis()
            val editingId = editingExpenseId
            if (editingId == null) {
                val expense = Expense(
                    id = UUID.randomUUID().toString(),
                    carId = carId,
                    categoryId = categoryId,
                    amountMinor = amountMinor,
                    currencyCode = configuredCurrency,
                    occurredAtEpochMs = selectedEpochMs,
                    odometerAtMeters = odo,
                    vendor = vendor,
                    notes = notes,
                    attachmentUri = null,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )

                lifecycleScope.launch {
                    try {
                        repo.add(expense)
                        finish()
                    } catch (t: Throwable) {
                        Toast.makeText(this@AddExpenseActivity, t.message ?: "Error", Toast.LENGTH_LONG).show()
                    }
                }
            } else {
                lifecycleScope.launch {
                    try {
                        val existing = repo.getById(editingId)
                        if (existing == null) {
                            Toast.makeText(this@AddExpenseActivity, "Expense not found", Toast.LENGTH_LONG).show()
                            return@launch
                        }
                        val updated = existing.copy(
                            categoryId = categoryId,
                            amountMinor = amountMinor,
                            currencyCode = configuredCurrency,
                            occurredAtEpochMs = selectedEpochMs,
                            odometerAtMeters = odo,
                            vendor = vendor,
                            notes = notes,
                            updatedAtEpochMs = now
                        )
                        repo.update(updated)
                        finish()
                    } catch (t: Throwable) {
                        Toast.makeText(this@AddExpenseActivity, t.message ?: "Error", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun updateSelectedDateLabel() {
        binding.tvSelectedDate.text = Formatters.formatDateTime(selectedEpochMs)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        voiceEditor?.let { outState.putBundle("voiceEditor", it.saveState()) }
        super.onSaveInstanceState(outState)
    }

    override fun onDrawerNavigation() {
        if (voiceEditor != null) finish()
    }

    companion object {
        private const val EXTRA_VOICE_MODE = "voiceCreate"
        private const val EXTRA_VOICE_ID = "voiceDraftId"
        private const val EXTRA_VOICE_TEXT = "voiceText"
        private const val EXTRA_VOICE_HYPOTHESES = "voiceHypotheses"
        const val EXTRA_VOICE_TRUNCATED = "voiceTruncated"

        /** [hypotheses] are the recognizer's results, best first; the first one is the transcript. */
        fun voiceIntent(context: Context, draftId: String, hypotheses: List<String>, truncated: Boolean = false): Intent =
            Intent(context, AddExpenseActivity::class.java)
                .putExtra(EXTRA_VOICE_MODE, true)
                .putExtra(EXTRA_VOICE_ID, draftId)
                .putExtra(EXTRA_VOICE_TEXT, hypotheses.first())
                .apply { if (truncated) putExtra(EXTRA_VOICE_TRUNCATED, true) }
                .putStringArrayListExtra(EXTRA_VOICE_HYPOTHESES, ArrayList(hypotheses))
    }
}
