package com.kdh.carculator.ui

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
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.databinding.ActivityAddOdometerBinding
import com.kdh.carculator.repo.CarRepository
import com.kdh.carculator.repo.ExpenseCategoryRepository
import com.kdh.carculator.repo.OdometerRepository
import com.kdh.carculator.repo.SettingsRepository
import com.kdh.carculator.repo.VoiceOdometerSaveException
import com.kdh.carculator.util.Formatters
import com.kdh.carculator.voice.IntentId
import com.kdh.carculator.voice.Interpretation
import com.kdh.carculator.voice.Notice
import com.kdh.carculator.voice.NumberGrammar
import com.kdh.carculator.voice.OdometerPlausibility
import com.kdh.carculator.voice.Route
import com.kdh.carculator.voice.Slot
import com.kdh.carculator.voice.SpokenDistance
import com.kdh.carculator.voice.VoiceCatalog
import com.kdh.carculator.voice.VoiceCommand
import com.kdh.carculator.voice.VoiceDistance
import com.kdh.carculator.voice.VoiceInterpreter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Voice mode of [AddOdometerActivity] (PRD v2, odometer reading intent): a one-time prefill from
 * resolved values, chips for suggestions, the plausibility gate with an explicit confirmation, and an
 * idempotent Save keyed by the draft id.
 */
internal class VoiceOdometerEditor(
    private val activity: AddOdometerActivity,
    private val binding: ActivityAddOdometerBinding,
    private val repo: OdometerRepository,
    private val draftId: String,
    private val hypotheses: List<String>,
    state: Bundle?
) {
    private val transcript = hypotheses[0]
    private val units = listOf(DistanceUnit.KM, DistanceUnit.MILE)
    private var interpretation: Interpretation? = null
    private var cars = emptyList<Car>()
    private var appUnit = DistanceUnit.KM
    private var carId = state?.getString("carId")
    private var unit = state?.getString("unit")?.let { DistanceUnit.valueOf(it) }
    private var spoken: SpokenDistance? = null
    /** The reading's time, fixed when the draft is created. */
    private var readingAt = state?.getLong("readingAt")?.takeIf { it > 0 } ?: System.currentTimeMillis()
    private var initialized = state?.getBoolean("initialized") ?: false
    private val usedChips = state?.getStringArrayList("usedChips")?.toMutableSet() ?: mutableSetOf()
    private var highest: OdometerLog? = null
    private var highestFor: String? = null
    private var highestJob: Job? = null
    private var verdict: OdometerPlausibility.Verdict = OdometerPlausibility.Verdict.Ok
    private var notice: Int? = null
    private var loaded = false
    private var bindingChoices = false
    private var saving = false
    private var completed = false

    init {
        binding.voiceFields.visibility = View.VISIBLE
        binding.voiceReadingFields.visibility = View.VISIBLE
        activity.supportActionBar?.title = activity.getString(R.string.odometer_voice_title)
        binding.tvVoiceTranscript.text = activity.getString(R.string.voice_transcript, transcript)
        binding.tilReading.hint = activity.getString(R.string.odometer_reading_hint)
        listOf(binding.etReading, binding.spVoiceCar, binding.spVoiceUnit, binding.cbConfirmImplausible)
            .forEach { it.isSaveEnabled = false }
        binding.etReading.setText(state?.getString("reading").orEmpty())
        binding.cbConfirmImplausible.isChecked = state?.getBoolean("confirmed") ?: false
        binding.etReading.doAfterTextChanged { readingChanged() }
        binding.spVoiceCar.onItemSelectedListener = selection { position ->
            val id = cars.getOrNull(position - 1)?.id
            if (id != carId) {
                carId = id
                resetConfirmation()
                loadHighest()
            }
        }
        binding.spVoiceUnit.adapter = adapter(listOf(activity.getString(R.string.km), activity.getString(R.string.mile)))
        binding.spVoiceUnit.onItemSelectedListener = selection { position ->
            if (units[position] != unit) {
                unit = units[position]
                readingChanged()
            }
        }
        binding.cbConfirmImplausible.setOnCheckedChangeListener { _, _ -> updateSave() }
        binding.btnCancel.setOnClickListener { activity.finish() }
        binding.btnSave.setOnClickListener { save() }
        binding.btnVoiceRetry.setOnClickListener { loadDraft() }
        VoiceReviewUi.bindDebug(activity, binding.voiceDebug, transcript) { interpretation?.trace() }
        updateSave()
        loadDraft()
    }

    private fun loadDraft() {
        binding.btnVoiceRetry.visibility = View.GONE
        activity.lifecycleScope.launch {
            try {
                repo.getById(draftId)?.let {
                    navigate(it)
                    return@launch
                }
                appUnit = SettingsRepository(activity).get()?.distanceUnit ?: DistanceUnit.KM
                combine(CarRepository(activity).observeCars(),
                    ExpenseCategoryRepository(activity).observeActive()) { allCars, categories ->
                    VoiceCatalog.of(allCars, categories, appUnit)
                }.collect { catalog ->
                    cars = catalog.cars
                    val result = VoiceInterpreter.interpret(hypotheses, catalog)
                    interpretation = result
                    val command = result.commandFor(IntentId.ADD_ODOMETER_READING) as VoiceCommand.AddOdometerReading?
                    spoken = (command?.distance as? Slot.Resolved)?.value
                    if (!initialized) {
                        // One-time prefill with resolved values only; suggestions stay chips.
                        carId = (command?.car as? Slot.Resolved)?.value
                        spoken?.let {
                            unit = it.unit
                            binding.etReading.setText(it.value.toPlainString())
                        }
                        initialized = true
                    }
                    if (cars.none { it.id == carId }) carId = null
                    if (unit == null) unit = appUnit
                    bindingChoices = true
                    binding.spVoiceCar.adapter = adapter(listOf(activity.getString(R.string.voice_choose_car)) +
                        cars.map { VoiceReviewUi.carLabel(activity, it) })
                    binding.spVoiceCar.setSelection(cars.indexOfFirst { it.id == carId } + 1)
                    binding.spVoiceUnit.setSelection(units.indexOf(unit))
                    bindingChoices = false
                    loaded = true
                    showChips(command)
                    showStatus()
                    VoiceReviewUi.refreshDebug(binding.voiceDebug, result.trace())
                    if (highestFor != carId) loadHighest() else showReading()
                    updateSave()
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

    /** The plausibility reference for the chosen car; the Save transaction checks it again. */
    private fun loadHighest() {
        highestJob?.cancel()
        val id = carId
        highest = null
        highestFor = null
        if (id == null) {
            showReading()
            updateSave()
            return
        }
        highestJob = activity.lifecycleScope.launch {
            try {
                highest = repo.highest(id)
                highestFor = id
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                binding.tvVoiceStatus.setText(R.string.voice_load_failed)
                binding.btnVoiceRetry.visibility = View.VISIBLE
            }
            showReading()
            updateSave()
        }
    }

    private fun showChips(command: VoiceCommand.AddOdometerReading?) {
        binding.cgVoiceSuggestions.removeAllViews()
        binding.cgVoiceSuggestions.visibility = View.GONE
        val car = (command?.car as? Slot.Suggested)?.value?.let { id -> cars.firstOrNull { it.id == id } }
        if (car != null && carId == null && "car" !in usedChips) {
            VoiceReviewUi.addChip(binding.cgVoiceSuggestions,
                activity.getString(R.string.voice_chip_car, VoiceReviewUi.carLabel(activity, car))) {
                usedChips += "car"
                binding.spVoiceCar.setSelection(cars.indexOf(car) + 1)
            }
        }
        val distance = (command?.distance as? Slot.Suggested)?.value
        if (distance != null && binding.etReading.text.isNullOrEmpty() && "distance" !in usedChips) {
            VoiceReviewUi.addChip(binding.cgVoiceSuggestions,
                activity.getString(R.string.voice_chip_distance, VoiceReviewUi.spokenDistance(distance))) {
                usedChips += "distance"
                unit = distance.unit
                binding.spVoiceUnit.setSelection(units.indexOf(distance.unit))
                binding.etReading.setText(distance.value.toPlainString())
            }
        }
    }

    private fun showStatus() {
        val result = interpretation
        val parts = mutableListOf(when {
            notice != null -> activity.getString(notice!!)
            cars.isEmpty() -> activity.getString(R.string.odometer_empty_cars)
            result?.route is Route.Unsupported -> activity.getString(R.string.voice_unsupported_banner,
                VoiceReviewUi.unsupportedMessage(activity, (result.route as Route.Unsupported).reason))
            else -> activity.getString(R.string.odometer_voice_review)
        })
        if (Notice.DATE_SET_TO_NOW in result?.notices.orEmpty()) parts += activity.getString(R.string.voice_date_set_to_now)
        binding.tvVoiceStatus.text = parts.joinToString("\n\n")
    }

    private fun meters(): Long? {
        val value = NumberGrammar.parseTypedDecimal(binding.etReading.text.toString().trim()) ?: return null
        return VoiceDistance.toMetersExact(value, unit ?: return null)
    }

    private fun readingChanged() {
        resetConfirmation()
        showReading()
        updateSave()
    }

    private fun resetConfirmation() {
        binding.cbConfirmImplausible.isChecked = false
    }

    private fun showReading() {
        val heard = spoken
        binding.tvSpoken.visibility = if (heard != null) View.VISIBLE else View.GONE
        if (heard != null) binding.tvSpoken.text = activity.getString(R.string.odometer_spoken, VoiceReviewUi.spokenDistance(heard))
        val meters = meters()
        binding.tvConverted.visibility = if (meters != null) View.VISIBLE else View.GONE
        if (meters != null) {
            val both = appUnit == DistanceUnit.MILE || unit != appUnit
            val text = Formatters.formatDistance(meters, appUnit) +
                if (both) " (${Formatters.formatDistance(meters, if (appUnit == DistanceUnit.KM) DistanceUnit.MILE else DistanceUnit.KM)})" else ""
            binding.tvConverted.text = activity.getString(R.string.odometer_converted, text)
        }
        val car = cars.firstOrNull { it.id == carId }
        binding.tvHighest.visibility = if (car != null && highestFor == car.id) View.VISIBLE else View.GONE
        binding.tvHighest.text = highest?.let {
            activity.getString(R.string.odometer_highest, Formatters.formatDistance(it.readingMeters, appUnit),
                Formatters.formatDateTime(it.readingAtEpochMs))
        } ?: activity.getString(R.string.odometer_no_readings)
        verdict = if (car != null && meters != null && highestFor == car.id) {
            OdometerPlausibility.check(meters, readingAt, highest, car)
        } else OdometerPlausibility.Verdict.Ok
        val reasons = (verdict as? OdometerPlausibility.Verdict.NeedsConfirmation)?.reasons
        binding.tvImplausible.visibility = if (reasons != null) View.VISIBLE else View.GONE
        binding.cbConfirmImplausible.visibility = if (reasons != null) View.VISIBLE else View.GONE
        if (reasons != null) {
            binding.tvImplausible.text = activity.getString(R.string.odometer_implausible,
                reasons.sorted().joinToString("; ") { activity.getString(reasonText(it)) })
        } else {
            binding.cbConfirmImplausible.isChecked = false
        }
    }

    private fun reasonText(reason: OdometerPlausibility.Reason) = when (reason) {
        OdometerPlausibility.Reason.BELOW_HIGHEST -> R.string.odometer_reason_below_highest
        OdometerPlausibility.Reason.BELOW_INITIAL -> R.string.odometer_reason_below_initial
        OdometerPlausibility.Reason.DAILY_JUMP -> R.string.odometer_reason_daily_jump
        OdometerPlausibility.Reason.TEN_X -> R.string.odometer_reason_ten_x
    }

    private fun updateSave() {
        val editable = loaded && !saving && !completed
        listOf(binding.etReading, binding.spVoiceCar, binding.spVoiceUnit, binding.cbConfirmImplausible)
            .forEach { it.isEnabled = editable }
        val meters = meters()
        binding.btnSave.isEnabled = editable && meters != null && carId != null && highestFor == carId &&
            cars.any { it.id == carId } &&
            (verdict == OdometerPlausibility.Verdict.Ok || binding.cbConfirmImplausible.isChecked)
        binding.tilReading.error = if (loaded && meters == null) activity.getString(R.string.odometer_invalid_reading) else null
    }

    private fun adapter(labels: List<String>) =
        ArrayAdapter(activity, android.R.layout.simple_spinner_dropdown_item, labels)

    private fun selection(select: (Int) -> Unit) = object : AdapterView.OnItemSelectedListener {
        override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
            // The unit spinner reports its default (km) on its first layout, before the draft is
            // bound. That isn't the user's choice: it would replace a spoken or restored unit.
            if (loaded && !bindingChoices) {
                select(position)
                updateSave()
            }
        }
        override fun onNothingSelected(parent: AdapterView<*>?) = Unit
    }

    fun saveState() = Bundle().apply {
        putBoolean("initialized", initialized)
        putString("carId", carId)
        putString("unit", unit?.name)
        putLong("readingAt", readingAt)
        putString("reading", binding.etReading.text.toString())
        putBoolean("confirmed", binding.cbConfirmImplausible.isChecked)
        putStringArrayList("usedChips", ArrayList(usedChips))
    }

    private fun save() {
        if (!binding.btnSave.isEnabled) return
        val meters = meters() ?: return
        val selectedCar = carId ?: return
        val log = OdometerLog(draftId, selectedCar, meters, readingAt, "VOICE", null, readingAt)
        // The tick confirms only the reasons on screen; the Save transaction blocks any other.
        val confirmed = (verdict as? OdometerPlausibility.Verdict.NeedsConfirmation)?.reasons
            ?.takeIf { binding.cbConfirmImplausible.isChecked }.orEmpty()
        saving = true
        notice = null
        updateSave()
        activity.lifecycleScope.launch {
            try {
                navigate(repo.addVoice(log, confirmed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = when ((e as? VoiceOdometerSaveException)?.reason) {
                    VoiceOdometerSaveException.Reason.NEEDS_CONFIRMATION -> R.string.odometer_changed_confirm
                    VoiceOdometerSaveException.Reason.CAR_UNAVAILABLE -> R.string.voice_car_unavailable
                    VoiceOdometerSaveException.Reason.INVALID_READING -> R.string.odometer_invalid_reading
                    null -> R.string.voice_failed
                }
                showStatus()
                if ((e as? VoiceOdometerSaveException)?.reason == VoiceOdometerSaveException.Reason.NEEDS_CONFIRMATION) {
                    // The user must see the new reasons and confirm again.
                    resetConfirmation()
                    loadHighest()
                }
            } finally {
                saving = false
                updateSave()
            }
        }
    }

    private fun navigate(log: OdometerLog) {
        if (completed) return
        completed = true
        updateSave()
        activity.startActivity(Intent(activity, CarDetailActivity::class.java)
            .putExtra("carId", log.carId).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        activity.finish()
    }
}
