package com.kdh.carculator.ui

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.Looper
import android.os.IBinder
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.menu.MenuBuilder
import com.google.common.truth.Truth.assertThat
import com.kdh.carculator.R
import com.kdh.carculator.VoiceTestDatabase
import com.kdh.carculator.util.VoiceExpenseParser
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowInstrumentation
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35, 36])
class MainActivityTest {
    private lateinit var fixture: VoiceTestDatabase
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()

    @Before fun setup() {
        fixture = VoiceTestDatabase()
        fixture.context.getSharedPreferences("voice_entry", Context.MODE_PRIVATE).edit().clear().commit()
        recognitionService(installed = true)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
    }
    @After fun close() {
        controller.pause().stop().destroy()
        fixture.close()
    }

    private fun tapMicrophone() {
        val menu = MenuBuilder(activity)
        activity.onCreateOptionsMenu(menu)
        activity.onOptionsItemSelected(menu.findItem(R.id.action_voice_expense))
    }

    private fun skipExplanation() {
        fixture.context.getSharedPreferences("voice_entry", Context.MODE_PRIVATE).edit()
            .putBoolean("listening_explained", true).commit()
    }

    /** A speech service lets Carculator's own listening screen run; without one, the system dialog is used. */
    private fun recognitionService(installed: Boolean) {
        val pm = shadowOf(fixture.context.packageManager)
        if (installed) {
            pm.addServiceIfNotPresent(SPEECH_SERVICE)
            pm.addIntentFilterForService(SPEECH_SERVICE, IntentFilter(RecognitionService.SERVICE_INTERFACE))
        } else {
            pm.removeService(SPEECH_SERVICE)
        }
    }

    /** The next capture request, which must open Carculator's listening screen. */
    private fun takeRequest(): org.robolectric.shadows.ShadowActivity.IntentForResult {
        val request = shadowOf(activity).nextStartedActivityForResult
        assertThat(shadowOf(activity).nextStartedActivity.component!!.className)
            .isEqualTo(VoiceCaptureActivity::class.java.name)
        return request
    }

    /** The next capture request, which must open the system speech dialog. */
    private fun takeProviderRequest(): org.robolectric.shadows.ShadowActivity.IntentForResult {
        val request = shadowOf(activity).nextStartedActivityForResult
        assertThat(shadowOf(activity).nextStartedActivity.action).isEqualTo(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        assertThat(request.intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE)).isEqualTo("en-IN")
        assertThat(request.intent.getStringExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL))
            .isEqualTo(RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        assertThat(request.intent.getIntExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 0)).isEqualTo(5)
        return request
    }

    @Test fun explanationRequiresContinueAndCaptureNeverStartsOnResume() {
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
        tapMicrophone()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertThat(shadowOf(activity).nextStartedActivityForResult).isNull()
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        tapMicrophone()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val request = takeRequest()
        assertThat(request.intent.extras).isNull()
        tapMicrophone()
        assertThat(shadowOf(activity).nextStartedActivityForResult).isNull()
    }

    @Test fun restoredPendingCaptureLaunchesOnlyOnePrivateSanitizedDraft() {
        skipExplanation()
        tapMicrophone()
        val request = takeRequest()
        controller.recreate()
        tapMicrophone()
        assertThat(shadowOf(activity).nextStartedActivityForResult).isNull()
        val result = Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS,
            arrayListOf("add 5000 as fuel cost for Etios", "ignored"))
            .putExtra("expenseId", "untrusted").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result)
        val form = awaitStarted()
        assertThat(form.component!!.className).isEqualTo(AddExpenseActivity::class.java.name)
        assertThat(form.extras!!.keySet()).containsExactly("voiceCreate", "voiceDraftId", "voiceText", "voiceHypotheses")
        assertThat(form.flags).isEqualTo(0)
        assertThat(form.getStringExtra("voiceText")).isEqualTo("add 5000 as fuel cost for Etios")
        assertThat(form.getStringArrayListExtra("voiceHypotheses"))
            .containsExactly("add 5000 as fuel cost for Etios", "ignored").inOrder()
        activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result)
        settle()
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
    }

    private fun awaitStarted(): Intent {
        fixture.await { shadowOf(activity).peekNextStartedActivity() != null }
        return shadowOf(activity).nextStartedActivity
    }

    private fun settle() = repeat(20) {
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(10)
    }

    private fun speak(vararg results: String) {
        tapMicrophone()
        val request = takeRequest()
        activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
            Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf(*results)))
    }

    private fun awaitDialog(previous: android.app.Dialog? = null): AlertDialog {
        fixture.await {
            val latest = ShadowDialog.getLatestDialog()
            latest is AlertDialog && latest !== previous && latest.isShowing
        }
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun savedVoiceDraft(): String? = Bundle().also { controller.saveInstanceState(it) }.getString("voiceDraftId")

    @Test fun odometerSpeechRoutesStraightToTheOdometerScreenWithBoundedHypotheses() {
        skipExplanation()
        speak("odometer 45000 for Etios", "", "x".repeat(VoiceExpenseParser.MAX_TRANSCRIPT_LENGTH + 1),
            "a", "b", "c", "d", "e")
        val form = awaitStarted()
        assertThat(form.component!!.className).isEqualTo(AddOdometerActivity::class.java.name)
        assertThat(form.extras!!.keySet()).containsExactly("voiceCreate", "voiceDraftId", "voiceHypotheses")
        assertThat(form.getStringArrayListExtra("voiceHypotheses"))
            .containsExactly("odometer 45000 for Etios", "a", "b", "c", "d").inOrder()
        assertThat(savedVoiceDraft()).isNull()
    }

    @Test fun chooserSurvivesRecreationAndOpensOnlyThePickedAction() {
        skipExplanation()
        speak("add 5000 for my Etios car")
        val first = awaitDialog()
        val draftId = savedVoiceDraft()
        assertThat(draftId).isNotNull()
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
        controller.recreate()
        val chooser = awaitDialog(first)
        assertThat(chooser.listView.adapter.count).isEqualTo(2)
        tapMicrophone()
        assertThat(shadowOf(activity).nextStartedActivityForResult).isNull()
        chooser.listView.performItemClick(null, 1, 1)
        val form = awaitStarted()
        assertThat(form.component!!.className).isEqualTo(AddOdometerActivity::class.java.name)
        assertThat(form.getStringExtra("voiceDraftId")).isEqualTo(draftId)
        assertThat(savedVoiceDraft()).isNull()
        settle()
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
    }

    @Test fun unsupportedSpeechExplainsAndOffersManualEntryOrCancel() {
        skipExplanation()
        speak("delete the fuel expense")
        val explanation = awaitDialog()
        val unsupportedMessage = explanation.findViewById<android.widget.TextView>(android.R.id.message)!!.text.toString()
        assertThat(unsupportedMessage).contains("Try:")
        assertThat(unsupportedMessage).contains("delete the fuel expense")
        assertThat(explanation.getButton(DialogInterface.BUTTON_NEUTRAL).text.toString())
            .isEqualTo(activity.getString(R.string.voice_try_again))
        explanation.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        val form = awaitStarted()
        assertThat(form.component!!.className).isEqualTo(AddExpenseActivity::class.java.name)
        speak("hello there")
        val second = awaitDialog(explanation)
        second.getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        settle()
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
        assertThat(savedVoiceDraft()).isNull()
    }

    @Test fun cancelledEmptyAndOverlongResultsDoNotOpenFormsOrWrite() {
        skipExplanation()
        val results = listOf(null, Intent(), Intent().putIntegerArrayListExtra(RecognizerIntent.EXTRA_RESULTS,
            arrayListOf(1)), Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS,
            arrayListOf("", "valid second result")))
        for (result in results) {
            tapMicrophone()
            val request = takeRequest()
            activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK, result)
            assertThat(shadowOf(activity).nextStartedActivity).isNull()
        }
        tapMicrophone()
        val overlong = takeRequest()
        activity.activityResultRegistry.dispatchResult(overlong.requestCode, Activity.RESULT_OK,
            Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS,
                arrayListOf("add 5000 as fuel cost for Etios " + "x".repeat(VoiceExpenseParser.MAX_TRANSCRIPT_LENGTH))))
        val clipped = awaitStarted()
        assertThat(clipped.getStringExtra("voiceText")!!.length).isEqualTo(VoiceExpenseParser.MAX_TRANSCRIPT_LENGTH)
        assertThat(clipped.getBooleanExtra("voiceTruncated", false)).isTrue()
        tapMicrophone()
        val request = shadowOf(activity).nextStartedActivityForResult
        activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_CANCELED, null)
        val saved = Bundle()
        controller.saveInstanceState(saved)
        assertThat(saved.getString("pendingVoiceId")).isNull()
        assertThat(fixture.db.openHelper.readableDatabase.query("SELECT COUNT(*) FROM expense").use {
            it.moveToFirst(); it.getInt(0)
        }).isEqualTo(0)
    }

    @Test fun withoutASpeechServiceTheSystemDialogListensAndRoutesTheSameWay() {
        skipExplanation()
        recognitionService(installed = false)
        tapMicrophone()
        val request = takeProviderRequest()
        activity.activityResultRegistry.dispatchResult(request.requestCode, Activity.RESULT_OK,
            Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("odometer 45000 for Etios")))
        assertThat(awaitStarted().component!!.className).isEqualTo(AddOdometerActivity::class.java.name)
    }

    @Test fun deniedMicrophoneFallsBackToTheSystemDialogWithOneDraft() {
        skipExplanation()
        tapMicrophone()
        val capture = takeRequest()
        activity.activityResultRegistry.dispatchResult(capture.requestCode, VoiceCaptureActivity.RESULT_USE_PROVIDER, null)
        assertThat(ShadowToast.getTextOfLatestToast().toString()).contains("speech dialog")
        val provider = takeProviderRequest()
        tapMicrophone()
        assertThat(shadowOf(activity).nextStartedActivityForResult).isNull()
        activity.activityResultRegistry.dispatchResult(provider.requestCode, Activity.RESULT_OK,
            Intent().putStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS, arrayListOf("add 5000 as fuel cost for Etios")))
        assertThat(awaitStarted().component!!.className).isEqualTo(AddExpenseActivity::class.java.name)
    }

    @Test fun missingProviderReleasesPendingCaptureAndKeepsManualEntryUsable() {
        skipExplanation()
        recognitionService(installed = false)
        shadowOf(fixture.context as Application).checkActivities(true)
        tapMicrophone()
        assertThat(ShadowToast.getTextOfLatestToast().toString()).contains("unavailable")
        val saved = Bundle()
        controller.saveInstanceState(saved)
        assertThat(saved.getString("pendingVoiceId")).isNull()
        shadowOf(fixture.context as Application).checkActivities(false)
        tapMicrophone()
        takeProviderRequest()
    }

    @Test @Config(shadows = [DeniedSpeechInstrumentation::class])
    fun providerSecurityFailureDoesNotKeepCaptureBusy() {
        skipExplanation()
        tapMicrophone()
        assertThat(ShadowToast.getTextOfLatestToast().toString()).contains("unavailable")
        val saved = Bundle()
        controller.saveInstanceState(saved)
        assertThat(saved.getString("pendingVoiceId")).isNull()
        assertThat(shadowOf(activity).nextStartedActivity).isNull()
    }
}

private val SPEECH_SERVICE = ComponentName("com.example.speech", "com.example.speech.RecognitionService")

@Implements(Instrumentation::class)
class DeniedSpeechInstrumentation : ShadowInstrumentation() {
    @Implementation
    override fun execStartActivity(who: Context, contextThread: IBinder, token: IBinder, target: Activity,
        intent: Intent, requestCode: Int, options: Bundle?): Instrumentation.ActivityResult? {
        throw SecurityException("Recognition not permitted")
    }
}
