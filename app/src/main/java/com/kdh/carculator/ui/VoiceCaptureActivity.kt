package com.kdh.carculator.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.HapticFeedbackConstants
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import com.google.android.material.color.MaterialColors
import com.kdh.carculator.R
import com.kdh.carculator.databinding.ActivityVoiceCaptureBinding
import com.kdh.carculator.voice.VoiceInterpreter
import com.kdh.carculator.voice.VoiceNormalizer

/**
 * Carculator's own listening screen (PRD v2, "Listening screen"). Unlike the system speech dialog,
 * it keeps listening through pauses and stops only when the user taps Done or Cancel. It also
 * pauses when the user leaves the screen, after a long silence, or at [MAX_LISTEN_MS].
 *
 * The recognizer still ends each utterance at a pause. Every utterance becomes a segment, and the
 * screen starts listening again straight away. The result has the system dialog's shape:
 * [RecognizerIntent.EXTRA_RESULTS], best first, so Home routes it unchanged. When the microphone
 * can't be used, the result is [RESULT_USE_PROVIDER] and Home opens the system dialog instead.
 */
class VoiceCaptureActivity : AppCompatActivity() {
    private enum class State { WAITING_FOR_PERMISSION, LISTENING, FINISHING, PAUSED }
    private enum class Segment { ADDED, EMPTY, TOO_LONG }

    private lateinit var binding: ActivityVoiceCaptureBinding
    private var recognizer: SpeechRecognizer? = null
    /** One entry per pause-separated utterance, each holding its hypotheses best first. */
    private val segments = ArrayList<ArrayList<String>>()
    private var partial: String? = null
    private var state = State.LISTENING
    @StringRes private var pausedReason = R.string.voice_capture_paused
    private var recognizerActive = false
    private var silentRounds = 0
    private var transientRetries = 0
    private var requestingMicrophone = false
    private var closed = false
    private var readyForSpeech = false
    private var truncated = false
    private var nearLimit = false
    private val handler = Handler(Looper.getMainLooper())
    private val restart = Runnable { listen() }
    private val timeLimit = Runnable { done() }
    private val finishTimeout = Runnable { deliver() }

    private val requestMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        requestingMicrophone = false
        if (granted) {
            startSession()
        } else {
            closed = true
            setResult(RESULT_USE_PROVIDER)
            finish()
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            if (closed || state != State.LISTENING) return
            readyForSpeech = true
            binding.root.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            render()
        }
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onRmsChanged(rmsdB: Float) {
            if (state == State.LISTENING) showLevel(rmsdB)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (closed) return
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull { !it.isNullOrBlank() }?.trim() ?: return
            partial = text
            render()
        }

        override fun onResults(results: Bundle?) {
            if (closed) return
            recognizerActive = false
            // Final words replace the partial ones. An empty final result keeps the partial words.
            val final = addSegment(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
            val segment = if (final == Segment.EMPTY) commitPartial() else final.also { partial = null }
            when {
                segment == Segment.TOO_LONG && state == State.FINISHING -> deliver()
                segment == Segment.TOO_LONG -> pause(R.string.voice_truncated)
                state == State.FINISHING -> deliver()
                state == State.LISTENING -> continueAfter(heard = segment == Segment.ADDED)
                else -> render()
            }
        }

        override fun onError(error: Int) {
            if (closed) return
            recognizerActive = false
            onRecognizerError(error)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVoiceCaptureBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setFinishOnTouchOutside(false)
        binding.btnCaptureCancel.setOnClickListener { cancel() }
        binding.btnCaptureResume.setOnClickListener { startSession() }
        binding.btnCaptureDone.setOnClickListener { done() }

        if (savedInstanceState != null) {
            val count = savedInstanceState.getInt(KEY_SEGMENTS)
            for (i in 0 until count) {
                savedInstanceState.getStringArrayList(KEY_SEGMENT + i)?.let { segments.add(it) }
            }
            requestingMicrophone = savedInstanceState.getBoolean(KEY_REQUESTING)
            truncated = savedInstanceState.getBoolean(KEY_TRUNCATED)
            nearLimit = transcript().length >= NEAR_LIMIT
        }
        when {
            // The permission answer is delivered again to this instance.
            requestingMicrophone -> state = State.WAITING_FOR_PERMISSION
            // Never start recording again by itself after recreation.
            savedInstanceState != null -> pause(if (truncated) R.string.voice_truncated else R.string.voice_capture_paused)
            hasMicrophone() -> startSession()
            else -> {
                state = State.WAITING_FOR_PERMISSION
                requestingMicrophone = true
                requestMicrophone.launch(Manifest.permission.RECORD_AUDIO)
            }
        }
        render()
    }

    override fun onStop() {
        super.onStop()
        if (closed || isFinishing) return
        // Leaving the screen stops the microphone. Coming back does not restart it.
        when (state) {
            State.LISTENING -> pause(R.string.voice_capture_paused_background)
            State.FINISHING -> deliver()
            else -> Unit
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putInt(KEY_SEGMENTS, segments.size)
        segments.forEachIndexed { i, hypotheses -> outState.putStringArrayList(KEY_SEGMENT + i, hypotheses) }
        outState.putBoolean(KEY_REQUESTING, requestingMicrophone)
        outState.putBoolean(KEY_TRUNCATED, truncated)
        super.onSaveInstanceState(outState)
    }

    private fun hasMicrophone() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun startSession() {
        if (closed) return
        state = State.LISTENING
        silentRounds = 0
        transientRetries = 0
        handler.removeCallbacks(timeLimit)
        handler.postDelayed(timeLimit, MAX_LISTEN_MS)
        listen()
    }

    private fun listen() {
        if (closed || state != State.LISTENING) return
        val r = recognizer ?: try {
            SpeechRecognizer.createSpeechRecognizer(this).also {
                it.setRecognitionListener(listener)
                recognizer = it
            }
        } catch (_: RuntimeException) {
            null
        }
        if (r == null) {
            pause(R.string.voice_capture_error)
            return
        }
        partial = null
        readyForSpeech = false
        try {
            r.startListening(recognitionIntent())
            recognizerActive = true
        } catch (_: SecurityException) {
            pause(R.string.voice_capture_error_permission)
            return
        }
        render()
    }

    private fun recognitionIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
        .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, VoiceInterpreter.MAX_HYPOTHESES)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
        // A hint only: fewer restarts where the service honours it. Done still ends at once.
        .putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, PAUSE_HINT_MS)

    private fun onRecognizerError(error: Int) {
        val unfinished = commitPartial()
        if (unfinished == Segment.TOO_LONG) {
            if (state == State.FINISHING) deliver() else pause(R.string.voice_truncated)
            return
        }
        if (state == State.FINISHING) {
            deliver()
            return
        }
        if (state != State.LISTENING) return
        when (error) {
            // A pause with nothing new, or a pause the service could not finalize: keep listening.
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                continueAfter(heard = unfinished == Segment.ADDED)
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT ->
                if (transientRetries++ < MAX_TRANSIENT_RETRIES) {
                    recognizer?.destroy()
                    recognizer = null
                    handler.postDelayed(restart, RETRY_DELAY_MS)
                } else {
                    pause(R.string.voice_capture_error)
                }
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> pause(R.string.voice_capture_error_permission)
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER ->
                pause(R.string.voice_capture_error_network)
            else -> pause(R.string.voice_capture_error)
        }
    }

    /** Listen for the next utterance, unless nothing at all has been heard for a while. */
    private fun continueAfter(heard: Boolean) {
        silentRounds = if (heard) 0 else silentRounds + 1
        if (heard) transientRetries = 0
        if (silentRounds >= MAX_SILENT_ROUNDS) {
            pause(R.string.voice_capture_paused_silence)
        } else {
            handler.postDelayed(restart, RESTART_DELAY_MS)
            render()
        }
    }

    private fun addSegment(hypotheses: List<String?>?): Segment {
        val clean = hypotheses.orEmpty().mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            .take(VoiceInterpreter.MAX_HYPOTHESES)
        if (clean.isEmpty()) return Segment.EMPTY
        val joined = (transcript() + " " + clean[0]).trim()
        if (joined.length > VoiceNormalizer.MAX_TRANSCRIPT_LENGTH) {
            truncated = true
            val room = VoiceNormalizer.MAX_TRANSCRIPT_LENGTH - transcript().length - if (segments.isEmpty()) 0 else 1
            if (room > 0) {
                val clipped = clean[0].take(room).trim()
                if (clipped.isNotEmpty()) segments.add(arrayListOf(clipped))
            }
            return Segment.TOO_LONG
        }
        segments.add(ArrayList(clean))
        nearLimit = transcript().length >= NEAR_LIMIT
        return Segment.ADDED
    }

    /** Keep words heard in an unfinished utterance rather than dropping them. */
    private fun commitPartial(): Segment {
        val text = partial ?: return Segment.EMPTY
        partial = null
        return addSegment(listOf(text))
    }

    private fun pause(@StringRes reason: Int) {
        handler.removeCallbacks(restart)
        handler.removeCallbacks(timeLimit)
        commitPartial()
        state = State.PAUSED
        pausedReason = reason
        recognizerActive = false
        recognizer?.cancel()
        render()
    }

    private fun done() {
        if (closed || state == State.FINISHING || state == State.WAITING_FOR_PERMISSION) return
        handler.removeCallbacks(restart)
        handler.removeCallbacks(timeLimit)
        if (state == State.LISTENING && recognizerActive) {
            // Let the service finish the utterance in progress, but don't wait for long.
            state = State.FINISHING
            recognizer?.stopListening()
            handler.postDelayed(finishTimeout, FINISH_TIMEOUT_MS)
            render()
        } else {
            deliver()
        }
    }

    private fun deliver() {
        if (closed) return
        commitPartial()
        closed = true
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        val data = Intent()
        val hypotheses = combine(segments)
        if (hypotheses.isNotEmpty()) data.putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, hypotheses)
        if (truncated) data.putExtra(EXTRA_TRUNCATED, true)
        setResult(RESULT_OK, data)
        finish()
    }

    private fun cancel() {
        closed = true
        handler.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        setResult(RESULT_CANCELED)
        finish()
    }

    private fun transcript() = segments.joinToString(" ") { it[0] }

    private fun render() {
        if (closed) return
        val listening = state == State.LISTENING
        binding.tvCaptureTitle.setText(when (state) {
            State.WAITING_FOR_PERMISSION -> R.string.voice_capture_permission_title
            State.LISTENING -> if (readyForSpeech) R.string.voice_capture_listening else R.string.voice_capture_getting_ready
            State.FINISHING -> R.string.voice_capture_finishing
            State.PAUSED -> R.string.voice_capture_paused_title
        })
        binding.tvCaptureStatus.setText(when {
            state == State.WAITING_FOR_PERMISSION -> R.string.voice_capture_permission_hint
            state == State.LISTENING && !readyForSpeech -> R.string.voice_capture_getting_ready_hint
            state == State.LISTENING && truncated -> R.string.voice_truncated
            state == State.LISTENING && nearLimit -> R.string.voice_near_limit
            state == State.LISTENING -> R.string.voice_capture_hint
            state == State.FINISHING -> R.string.voice_capture_finishing_hint
            else -> pausedReason
        })
        val text = SpannableStringBuilder(transcript())
        partial?.let {
            if (text.isNotEmpty()) text.append(' ')
            val start = text.length
            text.append(it)
            val muted = MaterialColors.getColor(binding.tvCaptureTranscript, com.google.android.material.R.attr.colorOnSurfaceVariant)
            text.setSpan(ForegroundColorSpan(muted), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        binding.tvCaptureTranscript.text = text
        binding.btnCaptureResume.isVisible = state == State.PAUSED
        binding.btnCaptureDone.isEnabled = listening || (state == State.PAUSED && segments.isNotEmpty())
        binding.vCaptureLevel.alpha = if (listening) 1f else 0.38f
        if (!listening) showLevel(0f)
    }

    private fun showLevel(rmsdB: Float) {
        val scale = 1f + ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) * 0.45f
        binding.vCaptureLevel.scaleX = scale
        binding.vCaptureLevel.scaleY = scale
    }

    companion object {
        /** The microphone can't be used here; the caller should open the system speech dialog. */
        const val RESULT_USE_PROVIDER = RESULT_FIRST_USER
        const val MAX_LISTEN_MS = 60_000L
        const val FINISH_TIMEOUT_MS = 2_500L
        const val RESTART_DELAY_MS = 150L
        const val RETRY_DELAY_MS = 400L
        const val MAX_SILENT_ROUNDS = 4
        const val MAX_TRANSIENT_RETRIES = 3
        const val EXTRA_TRUNCATED = "voiceTruncated"
        const val NEAR_LIMIT = 900
        private const val PAUSE_HINT_MS = 4_000L
        private const val KEY_SEGMENTS = "segments"
        private const val KEY_SEGMENT = "segment_"
        private const val KEY_REQUESTING = "requestingMicrophone"
        private const val KEY_TRUNCATED = "truncated"

        /**
         * Joins segments into whole-request hypotheses: the first uses each segment's best result;
         * hypothesis i uses each segment's i-th alternate where it has one. At most 5, bounded.
         */
        fun combine(segments: List<List<String>>): ArrayList<String> {
            if (segments.isEmpty()) return ArrayList()
            val out = LinkedHashSet<String>()
            for (i in 0 until VoiceInterpreter.MAX_HYPOTHESES) {
                if (i > 0 && segments.none { it.size > i }) break
                out += segments.joinToString(" ") { it.getOrElse(i) { _ -> it[0] } }
            }
            return ArrayList(out.map { text ->
                if (text.length <= VoiceNormalizer.MAX_TRANSCRIPT_LENGTH) text
                else text.take(VoiceNormalizer.MAX_TRANSCRIPT_LENGTH)
            }.filter { it.isNotBlank() })
        }
    }
}
