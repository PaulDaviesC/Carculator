package com.kdh.carculator.ui

import android.content.Intent
import android.content.ActivityNotFoundException
import android.os.Bundle
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import android.view.View
import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.chip.Chip
import com.google.android.material.color.DynamicColors
import com.kdh.carculator.R
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.databinding.ActivityMainBinding
import com.kdh.carculator.repo.CarRepository
import com.kdh.carculator.repo.ExpenseRepository
import com.kdh.carculator.repo.SettingsRepository
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale
import java.util.UUID
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.kdh.carculator.voice.IntentId
import com.kdh.carculator.voice.Route
import com.kdh.carculator.voice.UnsupportedReason
import com.kdh.carculator.voice.VoiceCatalog
import com.kdh.carculator.voice.VoiceInterpreter
import com.kdh.carculator.voice.VoiceNormalizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job

class MainActivity : BaseDrawerActivity() {
    private var pendingVoiceId: String? = null
    private var voiceDraftId: String? = null
    private var voiceHypotheses: ArrayList<String>? = null
    private var voiceTruncated = false
    /** [ROUTE_CHOOSE] or "unsupported:<reason>" while its dialog is open; null while routing. */
    private var voiceRoute: String? = null
    private var voiceDialog: AlertDialog? = null
    private var routingJob: Job? = null
    private var explainingVoice = false
    /** The system speech dialog: used only when Carculator's listening screen can't run. */
    private val recognizeSpeech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        onSpeechResult(result)
    }
    /** Carculator's listening screen, which keeps listening until the user taps Done. */
    private val captureSpeech = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == VoiceCaptureActivity.RESULT_USE_PROVIDER && pendingVoiceId != null) {
            pendingVoiceId = null
            Toast.makeText(this, R.string.voice_capture_fallback, Toast.LENGTH_LONG).show()
            launchProvider()
        } else {
            onSpeechResult(result)
        }
    }

    private fun onSpeechResult(result: ActivityResult) {
        val draftId = pendingVoiceId
        pendingVoiceId = null
        invalidateOptionsMenu()
        if (draftId != null && result.resultCode == RESULT_OK) {
            val hypotheses = try {
                boundedHypotheses(result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
            } catch (_: RuntimeException) {
                null
            }
            if (hypotheses != null) {
                // Consumed once: from here the draft lives only in this activity's saved state.
                voiceDraftId = draftId
                voiceHypotheses = hypotheses
                voiceTruncated = voiceTruncated ||
                    result.data?.getBooleanExtra(VoiceCaptureActivity.EXTRA_TRUNCATED, false) == true
                voiceRoute = null
                invalidateOptionsMenu()
                routeVoice()
            } else {
                Toast.makeText(this, R.string.voice_no_result, Toast.LENGTH_LONG).show()
            }
        } else if (draftId != null && result.resultCode != RESULT_CANCELED) {
            Toast.makeText(this, R.string.voice_no_result, Toast.LENGTH_LONG).show()
        }
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var repo: CarRepository
    private lateinit var expRepo: ExpenseRepository
    private lateinit var settingsRepo: SettingsRepository
    private var currency: String = "INR"
    private var nf: NumberFormat = NumberFormat.getCurrencyInstance(Locale.getDefault())

    private val adapter = CarAdapter { car ->
        val i = Intent(this, CarDetailActivity::class.java)
        i.putExtra("carId", car.id)
        startActivity(i)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        pendingVoiceId = savedInstanceState?.getString("pendingVoiceId")
        voiceDraftId = savedInstanceState?.getString("voiceDraftId")
        voiceHypotheses = savedInstanceState?.getStringArrayList("voiceHypotheses")
        voiceTruncated = savedInstanceState?.getBoolean("voiceTruncated") ?: false
        voiceRoute = savedInstanceState?.getString("voiceRoute")
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        repo = CarRepository(this)
        expRepo = ExpenseRepository(this)
        settingsRepo = SettingsRepository(this)
        binding.recyclerCars.adapter = adapter
        if (voiceDraftId != null && voiceHypotheses != null) {
            if (voiceRoute == null) routeVoice() else showVoiceDialog()
        }

        binding.fabAddCar.setOnClickListener {
            startActivity(Intent(this, AddCarActivity::class.java))
        }

        lifecycleScope.launch {
            val s = settingsRepo.get()
            currency = s?.currencyCode ?: "INR"
            nf.currency = java.util.Currency.getInstance(currency)

            launch {
                repo.observeCars().collectLatest { cars ->
                    adapter.submitList(cars)
                    binding.emptyState.visibility = if (cars.isEmpty()) View.VISIBLE else View.GONE
                    binding.recyclerCars.visibility = if (cars.isEmpty()) View.GONE else View.VISIBLE
                }
            }

            launch {
                expRepo.observeCostPerUnitForAllCars().collect { rows ->
                    val map = rows
                        .filter { it.currencyCode == currency }
                        .associate { row ->
                            val text = nf.format(row.costPerUnitMinor / 100.0) + " / ${row.unit}"
                            row.carId to text
                        }
                    adapter.updateCpuMap(map)
                }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_voice_expense)?.isEnabled = voiceIdle()
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean = when (item.itemId) {
        R.id.action_voice_expense -> {
            if (voiceIdle()) {
                val prefs = getSharedPreferences("voice_entry", MODE_PRIVATE)
                if (prefs.getBoolean(PREF_EXPLAINED, false)) {
                    launchRecognition()
                } else {
                    explainingVoice = true
                    invalidateOptionsMenu()
                    AlertDialog.Builder(this)
                        .setTitle(R.string.voice_action)
                        .setMessage(R.string.voice_provider_explanation)
                        .setPositiveButton(R.string.voice_continue) { _, _ ->
                            prefs.edit().putBoolean(PREF_EXPLAINED, true).apply()
                            launchRecognition()
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .setOnDismissListener {
                            explainingVoice = false
                            invalidateOptionsMenu()
                        }
                        .show()
                }
            }
            true
        }
        R.id.action_settings -> {
            startActivity(Intent(this, SettingsActivity::class.java))
            true
        }
        else -> super.onOptionsItemSelected(item)
    }

    private fun launchRecognition() {
        if (pendingVoiceId != null) return
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            launchVoice(captureSpeech, Intent(this, VoiceCaptureActivity::class.java))
        } else {
            launchProvider()
        }
    }

    private fun launchProvider() {
        if (pendingVoiceId != null) return
        launchVoice(recognizeSpeech, Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, VoiceInterpreter.MAX_HYPOTHESES)
            .putExtra(RecognizerIntent.EXTRA_PROMPT, getString(R.string.voice_example)))
    }

    private fun launchVoice(launcher: ActivityResultLauncher<Intent>, intent: Intent) {
        pendingVoiceId = UUID.randomUUID().toString()
        invalidateOptionsMenu()
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            recognitionUnavailable()
        } catch (_: SecurityException) {
            recognitionUnavailable()
        }
    }

    private fun recognitionUnavailable() {
        pendingVoiceId = null
        invalidateOptionsMenu()
        Toast.makeText(this, R.string.voice_unavailable, Toast.LENGTH_LONG).show()
    }

    private fun voiceIdle() = pendingVoiceId == null && voiceDraftId == null && !explainingVoice

    /** The first result must be usable; alternates are kept only if bounded. At most 5 in all. */
    private fun boundedHypotheses(results: List<String?>?): ArrayList<String>? {
        val first = results?.firstOrNull()
        if (first.isNullOrBlank()) return null
        val clippedFirst = first.take(VoiceNormalizer.MAX_TRANSCRIPT_LENGTH)
        if (first.length > VoiceNormalizer.MAX_TRANSCRIPT_LENGTH) voiceTruncated = true
        return ArrayList(listOf(clippedFirst) + results.drop(1).filterNotNull()
            .filter { it.isNotBlank() && it.length <= VoiceNormalizer.MAX_TRANSCRIPT_LENGTH }
            .take(VoiceInterpreter.MAX_HYPOTHESES - 1))
    }

    /** Decide the action locally, then open it, ask which one, or explain why it is unsupported. */
    private fun routeVoice() {
        val hypotheses = voiceHypotheses ?: return
        routingJob?.cancel()
        routingJob = lifecycleScope.launch {
            val catalog = try {
                VoiceCatalog.load(this@MainActivity)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                clearVoice()
                Toast.makeText(this@MainActivity, R.string.voice_failed, Toast.LENGTH_LONG).show()
                return@launch
            }
            when (val route = VoiceInterpreter.interpret(hypotheses, catalog).route) {
                is Route.Intent -> openVoiceDestination(route.id)
                is Route.Choose -> {
                    voiceRoute = ROUTE_CHOOSE
                    showVoiceDialog()
                }
                is Route.Unsupported -> {
                    voiceRoute = ROUTE_UNSUPPORTED + route.reason.name
                    showVoiceDialog()
                }
            }
        }
    }

    private fun showVoiceDialog() {
        val route = voiceRoute ?: return
        voiceDialog?.dismiss()
        val builder = MaterialAlertDialogBuilder(this)
        if (route == ROUTE_CHOOSE) {
            builder.setTitle(R.string.voice_choose_title)
                .setItems(arrayOf(getString(R.string.voice_choose_expense), getString(R.string.voice_choose_odometer))) { _, which ->
                    openVoiceDestination(if (which == 0) IntentId.ADD_EXPENSE else IntentId.ADD_ODOMETER_READING)
                }
        } else {
            val reason = runCatching { UnsupportedReason.valueOf(route.removePrefix(ROUTE_UNSUPPORTED)) }
                .getOrDefault(UnsupportedReason.NOTHING_FOUND)
            val heard = voiceHypotheses?.firstOrNull().orEmpty()
            builder.setTitle(R.string.voice_unsupported_title)
                .setMessage(getString(R.string.voice_heard, heard) + "\n\n" +
                    VoiceReviewUi.unsupportedMessage(this, reason) + "\n\n" + getString(R.string.voice_try_examples))
                .setPositiveButton(R.string.voice_enter_manually) { _, _ -> openVoiceDestination(IntentId.ADD_EXPENSE) }
                .setNeutralButton(R.string.voice_try_again) { _, _ ->
                    clearVoice()
                    launchRecognition()
                }
        }
        voiceDialog = builder
            .setNegativeButton(R.string.cancel) { _, _ -> clearVoice() }
            .setOnCancelListener { clearVoice() }
            .show()
    }

    private fun openVoiceDestination(id: IntentId) {
        val draftId = voiceDraftId ?: return
        val hypotheses = voiceHypotheses ?: return
        val destination = when (id) {
            IntentId.ADD_EXPENSE -> AddExpenseActivity.voiceIntent(this, draftId, hypotheses, voiceTruncated)
            IntentId.ADD_ODOMETER_READING -> AddOdometerActivity.voiceIntent(this, draftId, hypotheses, voiceTruncated)
        }
        clearVoice()
        startActivity(destination)
    }

    private fun clearVoice() {
        routingJob?.cancel()
        voiceDraftId = null
        voiceHypotheses = null
        voiceTruncated = false
        voiceRoute = null
        voiceDialog = null
        invalidateOptionsMenu()
    }

    override fun onDestroy() {
        // Dismissing for recreation keeps the saved route, so the dialog comes back.
        voiceDialog?.dismiss()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingVoiceId", pendingVoiceId)
        outState.putString("voiceDraftId", voiceDraftId)
        outState.putStringArrayList("voiceHypotheses", voiceHypotheses)
        outState.putBoolean("voiceTruncated", voiceTruncated)
        outState.putString("voiceRoute", voiceRoute)
        super.onSaveInstanceState(outState)
    }

    private companion object {
        const val ROUTE_CHOOSE = "choose"
        const val ROUTE_UNSUPPORTED = "unsupported:"
        /** Renamed when the listening screen arrived, so the updated explanation is shown once. */
        const val PREF_EXPLAINED = "listening_explained"
    }
}

private object CarDiff : DiffUtil.ItemCallback<Car>() {
    override fun areItemsTheSame(oldItem: Car, newItem: Car) = oldItem.id == newItem.id
    override fun areContentsTheSame(oldItem: Car, newItem: Car) = oldItem == newItem
}

private class CarAdapter(val onClick: (Car) -> Unit) : ListAdapter<Car, CarVH>(CarDiff) {
    private var cpuByCarId: Map<String, String> = emptyMap()

    fun updateCpuMap(newMap: Map<String, String>) {
        cpuByCarId = newMap
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): CarVH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_car_row, parent, false)
        return CarVH(view, onClick)
    }

    override fun onBindViewHolder(holder: CarVH, position: Int) {
        val car = getItem(position)
        holder.bind(car, cpuByCarId[car.id])
    }
}

private class CarVH(itemView: View, val onClick: (Car) -> Unit) : RecyclerView.ViewHolder(itemView) {
    private val tvReg: TextView = itemView.findViewById(R.id.tvReg)
    private val tvName: TextView = itemView.findViewById(R.id.tvName)
    private val chipCpu: Chip = itemView.findViewById(R.id.chipCpu)
    private val tvDistance: TextView? = itemView.findViewById(R.id.tvDistance)

    fun bind(car: Car, cpuText: String?) {
        tvReg.text = car.registrationNumber
        tvName.text = car.name ?: ""
        chipCpu.text = cpuText ?: "—"
        tvDistance?.text = ""
        itemView.setOnClickListener { onClick(car) }
    }
}
