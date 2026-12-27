package com.kdh.carculator.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.view.View
import android.widget.Toast
import androidx.core.view.isEmpty
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.kdh.carculator.R
import com.kdh.carculator.data.DistanceUnit
import com.kdh.carculator.data.entity.Car
import com.kdh.carculator.databinding.VoiceDebugPanelBinding
import com.kdh.carculator.voice.SpokenDistance
import com.kdh.carculator.voice.UnsupportedReason
import com.kdh.carculator.voice.VoiceInterpreter
import com.kdh.carculator.voice.VoiceNormalizer

/** Pieces shared by the expense and odometer voice review screens. */
internal object VoiceReviewUi {
    /** Reads the hypotheses a destination was started with: at most 5, each bounded, the first non-blank. */
    fun hypotheses(list: List<String>?, fallback: String?): List<String>? {
        val bounded = (list ?: listOfNotNull(fallback)).take(VoiceInterpreter.MAX_HYPOTHESES)
        if (bounded.isEmpty() || bounded[0].isBlank() ||
            bounded.any { it.length > VoiceNormalizer.MAX_TRANSCRIPT_LENGTH }) return null
        return bounded
    }

    /** "45,000 km" as heard, in the spoken (or app) unit. */
    fun spokenDistance(distance: SpokenDistance): String {
        val number = java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 2 }
            .format(distance.value)
        return "$number ${if (distance.unit == DistanceUnit.KM) "km" else "miles"}"
    }

    fun carLabel(context: Context, car: Car) =
        context.getString(R.string.voice_car_label, car.name.orEmpty(), car.registrationNumber)

    fun unsupportedMessage(context: Context, reason: UnsupportedReason) = context.getString(when (reason) {
        UnsupportedReason.EDIT_OR_QUERY -> R.string.voice_unsupported_edit
        UnsupportedReason.INCOME -> R.string.voice_unsupported_income
        UnsupportedReason.FUEL_EFFICIENCY -> R.string.voice_unsupported_efficiency
        UnsupportedReason.MULTI_COMMAND -> R.string.voice_unsupported_multi
        UnsupportedReason.NOTHING_FOUND -> R.string.voice_unsupported_nothing
    })

    /** A suggestion chip: it never changes a field until it is tapped, and it disappears once used. */
    fun addChip(group: ChipGroup, text: String, onTap: () -> Unit) {
        val chip = Chip(group.context).apply {
            this.text = text
            minHeight = (48 * resources.displayMetrics.density).toInt()
            setOnClickListener {
                onTap()
                group.removeView(this)
                if (group.isEmpty()) group.visibility = View.GONE
            }
        }
        group.addView(chip)
        group.visibility = View.VISIBLE
    }

    /**
     * Debug builds only: an opt-in interpretation panel and a Copy transcript button that marks the clip
     * sensitive (hidden below API 33, where that flag does not exist). Nothing here is logged.
     */
    fun bindDebug(activity: Activity, panel: VoiceDebugPanelBinding, transcript: () -> String, trace: () -> String?) {
        if (!activity.resources.getBoolean(R.bool.voice_debug_tools)) {
            panel.root.visibility = View.GONE
            return
        }
        panel.root.visibility = View.VISIBLE
        panel.swVoiceDebug.isSaveEnabled = false
        panel.swVoiceDebug.setOnCheckedChangeListener { _, checked ->
            panel.tvVoiceDebug.text = if (checked) trace().orEmpty() else ""
            panel.tvVoiceDebug.visibility = if (checked) View.VISIBLE else View.GONE
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            panel.btnCopyTranscript.visibility = View.VISIBLE
            panel.btnCopyTranscript.setOnClickListener {
                val clip = ClipData.newPlainText(activity.getString(R.string.voice_copy_transcript), transcript())
                clip.description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
                activity.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
                Toast.makeText(activity, R.string.voice_copied, Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun refreshDebug(panel: VoiceDebugPanelBinding, trace: String?) {
        if (panel.swVoiceDebug.isChecked) panel.tvVoiceDebug.text = trace.orEmpty()
    }
}
