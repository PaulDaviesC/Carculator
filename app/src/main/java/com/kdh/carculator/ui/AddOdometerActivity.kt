package com.kdh.carculator.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.google.android.material.color.DynamicColors
import com.kdh.carculator.databinding.ActivityAddOdometerBinding
import com.kdh.carculator.data.entity.OdometerLog
import com.kdh.carculator.repo.OdometerRepository
import com.kdh.carculator.repo.SettingsRepository
import com.kdh.carculator.util.Formatters
import kotlinx.coroutines.launch
import java.util.UUID

class AddOdometerActivity : BaseDrawerActivity() {
    private var voiceEditor: VoiceOdometerEditor? = null
    private lateinit var binding: ActivityAddOdometerBinding
    private lateinit var repo: OdometerRepository
    private lateinit var settingsRepo: SettingsRepository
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
        binding = ActivityAddOdometerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        repo = OdometerRepository(this)
        settingsRepo = SettingsRepository(this)

        if (intent.getBooleanExtra(EXTRA_VOICE_MODE, false)) {
            val id = intent.getStringExtra(EXTRA_VOICE_ID)
            val hypotheses = VoiceReviewUi.hypotheses(intent.getStringArrayListExtra(EXTRA_VOICE_HYPOTHESES), null)
            val validId = runCatching { UUID.fromString(id).toString() == id }.getOrDefault(false)
            if (!validId || hypotheses == null) {
                finish()
                return
            }
            voiceEditor = VoiceOdometerEditor(this, binding, repo, id!!, hypotheses,
                savedInstanceState?.getBundle("voiceEditor"),
                intent.getBooleanExtra(EXTRA_VOICE_TRUNCATED, false))
            return
        }

        val carId = intent.getStringExtra("carId")
        if (carId == null) { finish(); return }

        lifecycleScope.launch {
            val s = settingsRepo.get()
            val unit = s?.distanceUnit ?: com.kdh.carculator.data.DistanceUnit.KM
            binding.tilReading.hint = "Odometer (${if (unit == com.kdh.carculator.data.DistanceUnit.KM) "KM" else "Mile"})"

            binding.btnCancel.setOnClickListener { finish() }
            binding.btnSave.setOnClickListener {
                val input = binding.etReading.text?.toString()?.toDoubleOrNull()
                if (input == null) {
                    binding.tilReading.error = "Enter a valid reading"
                    return@setOnClickListener
                }
                binding.tilReading.error = null
                val readingMeters = Formatters.toMetersFromUnit(input, unit)
                val now = System.currentTimeMillis()
                val log = OdometerLog(
                    id = UUID.randomUUID().toString(),
                    carId = carId,
                    readingMeters = readingMeters,
                    readingAtEpochMs = now,
                    source = "USER",
                    note = null,
                    createdAtEpochMs = now
                )
                lifecycleScope.launch {
                    try {
                        repo.add(log)
                        finish()
                    } catch (t: Throwable) {
                        Toast.makeText(this@AddOdometerActivity, t.message ?: "Error", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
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
        private const val EXTRA_VOICE_HYPOTHESES = "voiceHypotheses"
        const val EXTRA_VOICE_TRUNCATED = "voiceTruncated"

        /** Voice mode: the draft id becomes the saved reading's id, so Save is idempotent. */
        fun voiceIntent(context: Context, draftId: String, hypotheses: List<String>, truncated: Boolean = false): Intent =
            Intent(context, AddOdometerActivity::class.java)
                .putExtra(EXTRA_VOICE_MODE, true)
                .putExtra(EXTRA_VOICE_ID, draftId)
                .apply { if (truncated) putExtra(EXTRA_VOICE_TRUNCATED, true) }
                .putStringArrayListExtra(EXTRA_VOICE_HYPOTHESES, ArrayList(hypotheses))
    }
}
