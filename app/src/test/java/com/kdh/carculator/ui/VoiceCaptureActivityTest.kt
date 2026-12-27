package com.kdh.carculator.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.View
import androidx.lifecycle.Lifecycle
import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.R
import com.kdh.carculator.voice.VoiceNormalizer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class VoiceCaptureActivityTest {
    private var controller: ActivityController<VoiceCaptureActivity>? = null
    private val activity get() = controller!!.get()

    @Before fun reset() = ShadowSpeechRecognizer.reset()

    @After fun close() {
        val c = controller ?: return
        val state = c.get().lifecycle.currentState
        if (state.isAtLeast(Lifecycle.State.RESUMED)) c.pause()
        if (state.isAtLeast(Lifecycle.State.STARTED)) c.stop()
        if (state != Lifecycle.State.DESTROYED) c.destroy()
    }

    private fun open(granted: Boolean = true) {
        val app = shadowOf(RuntimeEnvironment.getApplication())
        if (granted) app.grantPermissions(Manifest.permission.RECORD_AUDIO)
        else app.denyPermissions(Manifest.permission.RECORD_AUDIO)
        controller = Robolectric.buildActivity(VoiceCaptureActivity::class.java).setup()
    }

    private fun recognizer(): ShadowSpeechRecognizer = Shadow.extract(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
    private fun lastIntent() = recognizer().lastRecognizerIntent
    private fun bundle(vararg text: String) = Bundle().apply {
        putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(*text))
    }
    private fun idle(ms: Long = 500) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun heard(vararg text: String) { recognizer().triggerOnResults(bundle(*text)); idle() }
    private fun pauseWithNothingNew() { recognizer().triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT); idle() }
    private fun text(id: Int) = activity.findViewById<android.widget.TextView>(id).text.toString()
    private fun view(id: Int) = activity.findViewById<View>(id)

    private fun delivered(): List<String>? {
        assertThat(activity.isFinishing).isTrue()
        assertThat(shadowOf(activity).resultCode).isEqualTo(Activity.RESULT_OK)
        return shadowOf(activity).resultIntent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
    }

    @Test fun keepsListeningThroughPausesUntilDone() {
        open()
        val request = lastIntent()
        assertThat(request.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)).isEqualTo("en-IN")
        assertThat(request.getBooleanExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)).isTrue()
        assertThat(request.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0)).isEqualTo(5)
        recognizer().triggerOnReadyForSpeech(Bundle())
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_listening))

        recognizer().triggerOnPartialResults(bundle("add 5,000 as"))
        assertThat(text(R.id.tvCaptureTranscript)).isEqualTo("add 5,000 as")
        heard("add 5,000 as a cost of fuel", "add 5000 as a cost of fuel")
        // The recognizer ended the utterance at a pause; the screen listens again by itself.
        assertThat(activity.isFinishing).isFalse()
        val second = lastIntent()
        assertThat(second).isNotSameInstanceAs(request)
        pauseWithNothingNew()
        assertThat(lastIntent()).isNotSameInstanceAs(second)
        heard("for the car Etios")
        assertThat(text(R.id.tvCaptureTranscript)).isEqualTo("add 5,000 as a cost of fuel for the car Etios")

        view(R.id.btnCaptureDone).performClick()
        assertThat(activity.isFinishing).isFalse()
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_finishing))
        recognizer().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertThat(delivered()).containsExactly("add 5,000 as a cost of fuel for the car Etios",
            "add 5000 as a cost of fuel for the car Etios").inOrder()
    }

    @Test fun doneMidSentenceKeepsTheWordsAlreadyHeard() {
        open()
        heard("odometer")
        recognizer().triggerOnPartialResults(bundle("45,000 km for Etios"))
        view(R.id.btnCaptureDone).performClick()
        idle(VoiceCaptureActivity.FINISH_TIMEOUT_MS + 100)
        assertThat(delivered()).containsExactly("odometer 45,000 km for Etios")
    }

    @Test fun doneUsesTheFinalWordsWhenTheServiceSendsThem() {
        open()
        recognizer().triggerOnPartialResults(bundle("fuel 2000"))
        view(R.id.btnCaptureDone).performClick()
        recognizer().triggerOnResults(bundle("fuel 2000 for Etios"))
        assertThat(delivered()).containsExactly("fuel 2000 for Etios")
    }

    @Test fun anEmptyFinalResultKeepsThePartialWords() {
        open()
        recognizer().triggerOnPartialResults(bundle("add 300"))
        heard("")
        assertThat(text(R.id.tvCaptureTranscript)).isEqualTo("add 300")
        recognizer().triggerOnPartialResults(bundle("for tolls"))
        view(R.id.btnCaptureDone).performClick()
        recognizer().triggerOnResults(bundle(""))
        assertThat(delivered()).containsExactly("add 300 for tolls")
    }

    @Test fun leavingTheScreenPausesAndListeningNeverRestartsByItself() {
        open()
        heard("add 300 for tolls")
        controller!!.pause().stop()
        val stopped = lastIntent()
        controller!!.start().resume()
        idle()
        assertThat(lastIntent()).isSameInstanceAs(stopped)
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_paused_title))
        assertThat(text(R.id.tvCaptureStatus)).isEqualTo(activity.getString(R.string.voice_capture_paused_background))
        assertThat(view(R.id.btnCaptureResume).visibility).isEqualTo(View.VISIBLE)
        assertThat(view(R.id.btnCaptureDone).isEnabled).isTrue()

        view(R.id.btnCaptureResume).performClick()
        assertThat(lastIntent()).isNotSameInstanceAs(stopped)
        heard("for Etios")
        view(R.id.btnCaptureDone).performClick()
        recognizer().triggerOnError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertThat(delivered()).containsExactly("add 300 for tolls for Etios")
    }

    @Test fun longSilencePausesInsteadOfListeningForever() {
        open()
        repeat(VoiceCaptureActivity.MAX_SILENT_ROUNDS) { pauseWithNothingNew() }
        assertThat(text(R.id.tvCaptureStatus)).isEqualTo(activity.getString(R.string.voice_capture_paused_silence))
        assertThat(view(R.id.btnCaptureDone).isEnabled).isFalse()
        val paused = lastIntent()
        idle(5_000)
        assertThat(lastIntent()).isSameInstanceAs(paused)
        view(R.id.btnCaptureResume).performClick()
        recognizer().triggerOnReadyForSpeech(Bundle())
        assertThat(lastIntent()).isNotSameInstanceAs(paused)
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_listening))
    }

    @Test fun timeLimitEndsListeningWithWhatWasHeard() {
        open()
        heard("add 400 for wash")
        idle(VoiceCaptureActivity.MAX_LISTEN_MS)
        assertThat(activity.isFinishing).isFalse()
        recognizer().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertThat(delivered()).containsExactly("add 400 for wash")
    }

    @Test fun networkErrorPausesAndKeepsWhatWasHeard() {
        open()
        heard("fuel 2000 for Etios")
        recognizer().triggerOnError(SpeechRecognizer.ERROR_NETWORK)
        idle()
        assertThat(activity.isFinishing).isFalse()
        assertThat(text(R.id.tvCaptureStatus)).isEqualTo(activity.getString(R.string.voice_capture_error_network))
        view(R.id.btnCaptureDone).performClick()
        assertThat(delivered()).containsExactly("fuel 2000 for Etios")
    }

    @Test fun busyRecognizerIsRetriedThenReportedWithoutLooping() {
        open()
        repeat(VoiceCaptureActivity.MAX_TRANSIENT_RETRIES) {
            recognizer().triggerOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
            idle()
            recognizer().triggerOnReadyForSpeech(Bundle())
            assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_listening))
        }
        recognizer().triggerOnError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        idle()
        assertThat(text(R.id.tvCaptureStatus)).isEqualTo(activity.getString(R.string.voice_capture_error))
    }

    @Test fun nothingHeardReturnsNoResults() {
        open()
        view(R.id.btnCaptureDone).performClick()
        recognizer().triggerOnError(SpeechRecognizer.ERROR_NO_MATCH)
        assertThat(delivered()).isNull()
    }

    @Test fun cancelReturnsNothingEvenAfterSpeech() {
        open()
        heard("add 5000 for fuel")
        view(R.id.btnCaptureCancel).performClick()
        assertThat(activity.isFinishing).isTrue()
        assertThat(shadowOf(activity).resultCode).isEqualTo(Activity.RESULT_CANCELED)
        assertThat(shadowOf(activity).resultIntent).isNull()
    }

    @Test fun deniedMicrophoneAsksHomeToUseTheSystemDialog() {
        open(granted = false)
        val request = shadowOf(activity).lastRequestedPermission
        assertThat(request.requestedPermissions).asList().containsExactly(Manifest.permission.RECORD_AUDIO)
        assertThat(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).isNull()
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_permission_title))
        @Suppress("DEPRECATION")
        activity.onRequestPermissionsResult(request.requestCode, arrayOf(Manifest.permission.RECORD_AUDIO),
            intArrayOf(PackageManager.PERMISSION_DENIED))
        assertThat(activity.isFinishing).isTrue()
        assertThat(shadowOf(activity).resultCode).isEqualTo(VoiceCaptureActivity.RESULT_USE_PROVIDER)
        assertThat(ShadowSpeechRecognizer.getLatestSpeechRecognizer()).isNull()
    }

    @Test fun grantedMicrophoneStartsListening() {
        open(granted = false)
        val request = shadowOf(activity).lastRequestedPermission
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        @Suppress("DEPRECATION")
        activity.onRequestPermissionsResult(request.requestCode, arrayOf(Manifest.permission.RECORD_AUDIO),
            intArrayOf(PackageManager.PERMISSION_GRANTED))
        assertThat(lastIntent().action).isEqualTo(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        recognizer().triggerOnReadyForSpeech(Bundle())
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_listening))
    }

    @Test fun recreationKeepsTheWordsButDoesNotRecordAgain() {
        open()
        heard("odometer 45000")
        val before = lastIntent()
        controller!!.recreate()
        idle()
        assertThat(lastIntent()).isSameInstanceAs(before)
        assertThat(text(R.id.tvCaptureTranscript)).isEqualTo("odometer 45000")
        assertThat(text(R.id.tvCaptureTitle)).isEqualTo(activity.getString(R.string.voice_capture_paused_title))
        view(R.id.btnCaptureDone).performClick()
        assertThat(delivered()).containsExactly("odometer 45000")
    }

    @Test fun overlongSpeechStopsAtTheLimit() {
        open()
        val chunk = "a".repeat(VoiceNormalizer.MAX_TRANSCRIPT_LENGTH / 2)
        heard(chunk)
        heard(chunk + "bb")
        assertThat(activity.isFinishing).isFalse()
        assertThat(text(R.id.tvCaptureStatus)).isEqualTo(activity.getString(R.string.voice_truncated))
        view(R.id.btnCaptureDone).performClick()
        val result = delivered()
        assertThat(result).isNotNull()
        assertThat(result!![0].length).isAtMost(VoiceNormalizer.MAX_TRANSCRIPT_LENGTH)
        assertThat(result[0]).startsWith(chunk)
        assertThat(shadowOf(activity).resultIntent.getBooleanExtra(VoiceCaptureActivity.EXTRA_TRUNCATED, false)).isTrue()
    }

    @Test fun truncatedWarningSurvivesRecreation() {
        open()
        val chunk = "a".repeat(VoiceNormalizer.MAX_TRANSCRIPT_LENGTH / 2)
        heard(chunk)
        heard(chunk + "bb")
        controller!!.recreate()
        idle()
        assertThat(text(R.id.tvCaptureStatus)).isEqualTo(activity.getString(R.string.voice_truncated))
        view(R.id.btnCaptureDone).performClick()
        delivered()
        assertThat(shadowOf(activity).resultIntent.getBooleanExtra(VoiceCaptureActivity.EXTRA_TRUNCATED, false)).isTrue()
    }

    @Test fun segmentsCombineIntoBoundedWholeRequestHypotheses() {
        assertThat(VoiceCaptureActivity.combine(emptyList())).isEmpty()
        assertThat(VoiceCaptureActivity.combine(listOf(listOf("add 5000", "add 500"), listOf("for fuel"),
            listOf("for Etios", "for atEOS", "for Etio"))))
            .containsExactly("add 5000 for fuel for Etios", "add 500 for fuel for atEOS",
                "add 5000 for fuel for Etio").inOrder()
        assertThat(VoiceCaptureActivity.combine(listOf(listOf("same", "same")))).containsExactly("same")
    }
}
