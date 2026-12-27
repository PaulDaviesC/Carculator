package com.kdh.carculator.ui

import android.app.DatePickerDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.kdh.carculator.R
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.data.entity.Expense
import com.kdh.carculator.data.entity.ExpenseCategory
import com.kdh.carculator.databinding.ActivityAddExpenseBinding
import com.kdh.carculator.repo.CarRepository
import com.kdh.carculator.repo.ExpenseCategoryRepository
import com.kdh.carculator.repo.ExpenseRepository
import com.kdh.carculator.repo.SettingsRepository
import com.kdh.carculator.repo.VoiceExpenseSaveException
import com.kdh.carculator.util.Formatters
import com.kdh.carculator.util.VoiceExpenseParser
import com.kdh.carculator.voice.IntentId
import com.kdh.carculator.voice.Interpretation
import com.kdh.carculator.voice.Notice
import com.kdh.carculator.voice.Route
import com.kdh.carculator.voice.Slot
import com.kdh.carculator.voice.VoiceCatalog
import com.kdh.carculator.voice.VoiceCommand
import com.kdh.carculator.voice.VoiceInterpreter
import com.kdh.carculator.voice.VoiceNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.math.BigDecimal
import java.util.Calendar

internal class VoiceExpenseEditor(
    private val activity: AddExpenseActivity,
    private val binding: ActivityAddExpenseBinding,
    private val repo: ExpenseRepository,
    private val categoriesRepo: ExpenseCategoryRepository,
    private val draftId: String,
    hypotheses: List<String>,
    state: Bundle?,
    private val truncated: Boolean = false
) {
    private var hypotheses: List<String> = state?.getStringArrayList("hypotheses") ?: hypotheses
    private val transcript get() = hypotheses[0]
    private var interpretation: Interpretation? = null
    private val usedChips = state?.getStringArrayList("usedChips")?.toMutableSet() ?: mutableSetOf()
    private var pendingOdometer = state?.getBoolean("pendingOdometer") ?: false
    private var odometerDraftId = state?.getString("odometerDraftId")
    private var cars = emptyList<Car>()
    private var categories = emptyList<ExpenseCategory>()
    private var carId = state?.getString("carId")
    private var categoryId = state?.getString("categoryId")
    private var occurredAt = state?.getLong("occurredAt") ?: System.currentTimeMillis()
    private var createdAt = state?.getLong("createdAt") ?: 0L
    private var initialized = state?.getBoolean("initialized") ?: false
    private var loaded = false
    private var bindingChoices = false
    private var saving = false
    private var completed = false
    private var currency = state?.getString("currency") ?: "INR"
    private var lastCatalog: VoiceCatalog? = null
    private var lastCommand: VoiceCommand.AddExpense? = null
    private var truncatedWarning = state?.getBoolean("truncated") ?: truncated

    init {
        binding.voiceFields.visibility = View.VISIBLE
        binding.etVoiceTranscript.setText(state?.getString("transcriptEdit") ?: transcript)
        binding.tvVoiceTranscript.text = activity.getString(R.string.voice_transcript, transcript)
        binding.tvCurrency.text = currency
        binding.tilAmount.helperText = activity.getString(R.string.voice_amount_hint, currency)
        binding.btnDelete.visibility = View.GONE
        listOf(binding.etAmountMinor, binding.etVendor, binding.etNotes, binding.etOdometerMeters,
            binding.spVoiceCar, binding.spCategory, binding.etVoiceTranscript).forEach { it.isSaveEnabled = false }
        binding.etAmountMinor.setText(state?.getString("amount").orEmpty())
        binding.etVendor.setText(state?.getString("vendor").orEmpty())
        binding.etNotes.setText(state?.getString("notes").orEmpty())
        binding.etOdometerMeters.setText(state?.getString("odometer").orEmpty())
        showDate()
        binding.etAmountMinor.doAfterTextChanged { updateSave() }
        binding.etOdometerMeters.doAfterTextChanged { updateSave() }
        binding.spVoiceCar.onItemSelectedListener = selection { position ->
            carId = cars.getOrNull(position - 1)?.id
        }
        binding.spCategory.onItemSelectedListener = selection { position ->
            categoryId = categories.getOrNull(position - 1)?.id
        }
        binding.btnPickDate.setOnClickListener {
            val date = Calendar.getInstance().apply { timeInMillis = occurredAt }
            DatePickerDialog(activity, { _, year, month, day ->
                date.set(year, month, day, 0, 0, 0)
                date.set(Calendar.MILLISECOND, 0)
                occurredAt = date.timeInMillis
                showDate()
            }, date.get(Calendar.YEAR), date.get(Calendar.MONTH), date.get(Calendar.DAY_OF_MONTH)).show()
        }
        binding.btnCancel.setOnClickListener { cancel() }
        binding.btnVoiceOdometer.setOnClickListener {
            pendingOdometer = true
            if (odometerDraftId == null) odometerDraftId = java.util.UUID.randomUUID().toString()
            showStatus()
        }
        binding.btnVoiceReparse.setOnClickListener { reparseFromEditor() }
        binding.btnVoiceSpeakAgain.setOnClickListener { activity.speakAgainFromReview() }
        VoiceReviewUi.bindDebug(activity, binding.voiceDebug, { transcript }) { interpretation?.trace() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnVoiceRetry.setOnClickListener { loadDraft() }
        updateSave()
        loadDraft()
    }

    fun onSpokenAgain(results: List<String>, truncated: Boolean = false) {
        val bounded = VoiceReviewUi.hypotheses(results, results.firstOrNull()) ?: return
        truncatedWarning = truncated
        applyTranscript(bounded)
    }

    private fun reparseFromEditor() {
        val text = binding.etVoiceTranscript.text?.toString()?.trim().orEmpty()
        if (text.isEmpty() || text.length > VoiceNormalizer.MAX_TRANSCRIPT_LENGTH) {
            binding.tvVoiceStatus.setText(R.string.voice_no_result)
            return
        }
        truncatedWarning = false
        applyTranscript(listOf(text))
    }

    private fun applyTranscript(next: List<String>) {
        hypotheses = next
        binding.etVoiceTranscript.setText(next[0])
        initialized = false
        usedChips.clear()
        occurredAt = System.currentTimeMillis()
        pendingOdometer = false
        showDate()
        lastCatalog?.let { bindCatalog(it) }
    }

    private fun loadDraft() {
        binding.btnVoiceRetry.visibility = View.GONE
        activity.lifecycleScope.launch {
            try {
                repo.getById(draftId)?.let {
                    navigate(it)
                    return@launch
                }
                val settings = SettingsRepository(activity).get()
                val unit = settings?.distanceUnit ?: DistanceUnit.KM
                currency = settings?.currencyCode ?: "INR"
                binding.tvCurrency.text = currency
                binding.tilAmount.helperText = activity.getString(R.string.voice_amount_hint, currency)
                combine(CarRepository(activity).observeCars(), categoriesRepo.observeActive()) { allCars, allCategories ->
                    VoiceCatalog.of(allCars, allCategories, unit, currency)
                }.collect { catalog ->
                    bindCatalog(catalog)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                loaded = false
                updateSave()
                binding.tvVoiceStatus.setText(R.string.voice_load_failed)
                binding.btnVoiceRetry.visibility = View.VISIBLE
            }
        }
    }

    private fun bindCatalog(catalog: VoiceCatalog) {
        lastCatalog = catalog
        cars = catalog.cars
        categories = catalog.categories
        currency = catalog.currencyCode
        binding.tvCurrency.text = currency
        val result = VoiceInterpreter.interpret(hypotheses, catalog)
        interpretation = result
        val command = result.commandFor(IntentId.ADD_EXPENSE) as VoiceCommand.AddExpense?
        lastCommand = command
        if (!initialized) {
            carId = (command?.car as? Slot.Resolved)?.value
            categoryId = (command?.category as? Slot.Resolved)?.value
            binding.etAmountMinor.setText((command?.amountMinor as? Slot.Resolved)?.value?.let {
                BigDecimal.valueOf(it, 2).toPlainString()
            }.orEmpty())
            (command?.occurredAt as? Slot.Resolved)?.value?.let { occurredAt = it }
            showDate()
            initialized = true
        }
        if (cars.none { it.id == carId }) carId = null
        if (categories.none { it.id == categoryId }) categoryId = null
        bindingChoices = true
        binding.spVoiceCar.adapter = adapter(listOf(activity.getString(R.string.voice_choose_car)) +
            cars.map { activity.getString(R.string.voice_car_label, it.name.orEmpty(), it.registrationNumber) })
        binding.spVoiceCar.setSelection(cars.indexOfFirst { it.id == carId } + 1)
        binding.spCategory.adapter = adapter(listOf(activity.getString(R.string.voice_choose_category)) +
            categories.map { it.name })
        binding.spCategory.setSelection(categories.indexOfFirst { it.id == categoryId } + 1)
        bindingChoices = false
        loaded = true
        showChips(command)
        showStatus()
        VoiceReviewUi.refreshDebug(binding.voiceDebug, result.trace())
        updateSave()
    }

    /** Chips for suggested or conflicting values; recomputed on every load, never applied until tapped. */
    private fun showChips(command: VoiceCommand.AddExpense?) {
        binding.cgVoiceSuggestions.removeAllViews()
        binding.cgVoiceSuggestions.visibility = View.GONE
        val carSlot = command?.car
        val carIds = when (carSlot) {
            is Slot.Suggested -> listOf(carSlot.value)
            is Slot.Conflict -> carSlot.values
            else -> emptyList()
        }
        if (carId == null && "car" !in usedChips) {
            carIds.forEach { id ->
                val car = cars.firstOrNull { it.id == id } ?: return@forEach
                VoiceReviewUi.addChip(binding.cgVoiceSuggestions,
                    activity.getString(R.string.voice_chip_car, VoiceReviewUi.carLabel(activity, car))) {
                    usedChips += "car"
                    carId = car.id
                    binding.spVoiceCar.setSelection(cars.indexOf(car) + 1)
                    showChips(lastCommand)
                    updateSave()
                }
            }
        }
        val amountSlot = command?.amountMinor
        val amounts = when (amountSlot) {
            is Slot.Suggested -> listOf(amountSlot.value)
            is Slot.Conflict -> amountSlot.values
            else -> emptyList()
        }.toMutableList()
        interpretation?.analysis?.correctedFrom?.let { if (it !in amounts) amounts += it }
        if (binding.etAmountMinor.text.isNullOrEmpty() && "amount" !in usedChips) {
            amounts.distinct().forEach { minor ->
                val amount = BigDecimal.valueOf(minor, 2).toPlainString()
                VoiceReviewUi.addChip(binding.cgVoiceSuggestions,
                    activity.getString(R.string.voice_chip_amount, currency, amount)) {
                    usedChips += "amount"
                    binding.etAmountMinor.setText(amount)
                    showChips(lastCommand)
                }
            }
        } else if (interpretation?.analysis?.correctedFrom != null && "amount-original" !in usedChips) {
            val original = interpretation!!.analysis.correctedFrom!!
            val amount = BigDecimal.valueOf(original, 2).toPlainString()
            VoiceReviewUi.addChip(binding.cgVoiceSuggestions,
                activity.getString(R.string.voice_chip_amount, currency, amount)) {
                    usedChips += "amount-original"
                    binding.etAmountMinor.setText(amount)
                    showChips(lastCommand)
                }
        }
        val categorySlot = command?.category
        val categoryIds = when (categorySlot) {
            is Slot.Suggested -> listOf(categorySlot.value)
            is Slot.Conflict -> categorySlot.values
            else -> emptyList()
        }
        if (categoryId == null && "category" !in usedChips) {
            categoryIds.forEach { id ->
                val category = categories.firstOrNull { it.id == id } ?: return@forEach
                VoiceReviewUi.addChip(binding.cgVoiceSuggestions,
                    activity.getString(R.string.voice_chip_category, category.name)) {
                    usedChips += "category"
                    categoryId = category.id
                    binding.spCategory.setSelection(categories.indexOf(category) + 1)
                    showChips(lastCommand)
                    updateSave()
                }
            }
        }
    }

    private fun showStatus() {
        val result = interpretation
        val parts = mutableListOf(when {
            cars.isEmpty() -> activity.getString(R.string.voice_empty_cars)
            categories.isEmpty() -> activity.getString(R.string.voice_empty_categories)
            result?.route is Route.Unsupported -> activity.getString(R.string.voice_unsupported_banner,
                VoiceReviewUi.unsupportedMessage(activity, (result.route as Route.Unsupported).reason))
            else -> activity.getString(R.string.voice_review)
        })
        val notices = result?.notices.orEmpty()
        if (Notice.AMOUNT_INCOMPLETE in notices) parts += activity.getString(R.string.voice_amount_incomplete)
        if (Notice.DATE_APPLIED in notices) parts += activity.getString(R.string.voice_date_applied)
        if (Notice.DATE_SET_TO_NOW in notices) parts += activity.getString(R.string.voice_date_set_to_now)
        if (truncatedWarning) parts += activity.getString(R.string.voice_truncated)
        val heard = result?.analysis?.distances?.singleOrNull()
        val offerOdometer = Notice.DISTANCE_NOT_SAVED in notices && heard != null
        if (offerOdometer) {
            parts += activity.getString(R.string.voice_distance_not_saved, VoiceReviewUi.spokenDistance(heard!!))
            if (pendingOdometer) parts += activity.getString(R.string.voice_odometer_after)
        }
        binding.btnVoiceOdometer.visibility = if (offerOdometer && !pendingOdometer) View.VISIBLE else View.GONE
        binding.tvVoiceStatus.text = parts.joinToString("\n\n")
    }

    /** Cancel and Back (v1 behavior 11): discard this draft, then open a queued odometer draft. */
    fun cancel() {
        if (pendingOdometer) activity.startActivity(odometerIntent())
        activity.finish()
    }

    private fun odometerIntent(): Intent {
        val id = odometerDraftId ?: java.util.UUID.randomUUID().toString().also { odometerDraftId = it }
        return AddOdometerActivity.voiceIntent(activity, id, hypotheses)
    }

    private fun adapter(labels: List<String>) =
        ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)

    private fun selection(select: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            if (!bindingChoices) {
                select(position)
                updateSave()
            }
        }
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }

    private fun amount() = VoiceExpenseParser.parseNumericAmount(binding.etAmountMinor.text.toString().trim())

    private fun validOdometer(): Boolean {
        val value = binding.etOdometerMeters.text.toString().trim()
        return value.isEmpty() || value.toLongOrNull()?.let { it >= 0 } == true
    }

    private fun updateSave() {
        listOf(binding.etAmountMinor, binding.etVendor, binding.etNotes, binding.etOdometerMeters,
            binding.spVoiceCar, binding.spCategory, binding.btnPickDate, binding.etVoiceTranscript,
            binding.btnVoiceReparse, binding.btnVoiceSpeakAgain).forEach {
            it.isEnabled = loaded && !saving && !completed
        }
        binding.btnSave.isEnabled = loaded && !saving && !completed && amount() != null && validOdometer() &&
            cars.any { it.id == carId } && categories.any { it.id == categoryId }
        binding.tilAmount.error = if (loaded && amount() == null) activity.getString(R.string.voice_invalid_amount) else null
        binding.tilOdometer.error = if (!validOdometer()) activity.getString(R.string.voice_invalid_odometer) else null
    }

    private fun showDate() {
        binding.tvSelectedDate.text = Formatters.formatDateTime(occurredAt)
    }

    fun saveState() = Bundle().apply {
        putBoolean("initialized", initialized)
        putString("carId", carId)
        putString("categoryId", categoryId)
        putLong("occurredAt", occurredAt)
        putLong("createdAt", createdAt)
        putString("amount", binding.etAmountMinor.text.toString())
        putString("vendor", binding.etVendor.text.toString())
        putString("notes", binding.etNotes.text.toString())
        putString("odometer", binding.etOdometerMeters.text.toString())
        putStringArrayList("usedChips", ArrayList(usedChips))
        putBoolean("pendingOdometer", pendingOdometer)
        putString("odometerDraftId", odometerDraftId)
        putStringArrayList("hypotheses", ArrayList(hypotheses))
        putString("transcriptEdit", binding.etVoiceTranscript.text?.toString())
        putString("currency", currency)
        putBoolean("truncated", truncatedWarning)
    }

    private fun save() {
        if (!binding.btnSave.isEnabled) return
        val minor = amount() ?: return
        val selectedCar = carId ?: return
        val selectedCategory = categoryId ?: return
        if (createdAt == 0L) createdAt = System.currentTimeMillis()
        val expense = Expense(draftId, selectedCar, selectedCategory, minor, currency, occurredAt,
            binding.etOdometerMeters.text.toString().trim().toLongOrNull(),
            binding.etVendor.text.toString().trim().takeIf { it.isNotEmpty() },
            binding.etNotes.text.toString().trim().takeIf { it.isNotEmpty() }, null, createdAt, createdAt)
        saving = true
        updateSave()
        activity.lifecycleScope.launch {
            try {
                navigate(repo.addVoice(expense))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val message = when ((e as? VoiceExpenseSaveException)?.reason) {
                    VoiceExpenseSaveException.Reason.INVALID_AMOUNT -> R.string.voice_invalid_amount
                    VoiceExpenseSaveException.Reason.CAR_UNAVAILABLE -> R.string.voice_car_unavailable
                    VoiceExpenseSaveException.Reason.CATEGORY_UNAVAILABLE -> R.string.voice_category_unavailable
                    VoiceExpenseSaveException.Reason.AGGREGATE_LIMIT -> R.string.voice_aggregate_limit
                    null -> R.string.voice_failed
                }
                binding.tvVoiceStatus.setText(message)
            } finally {
                saving = false
                updateSave()
            }
        }
    }

    private fun navigate(expense: Expense) {
        if (completed) return
        completed = true
        updateSave()
        val carPage = Intent(activity, CarDetailActivity::class.java)
            .putExtra("carId", expense.carId).putExtra("savedExpenseId", expense.id)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (pendingOdometer) activity.startActivities(arrayOf(carPage, odometerIntent()))
        else activity.startActivity(carPage)
        activity.finish()
    }
}
