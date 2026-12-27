package mcc.app.speech

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.MainThread
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import mcc.core.speech.ContinuousSession
import mcc.core.speech.RecognizerInfo
import mcc.core.speech.RuPack
import mcc.core.speech.SpeechPlan
import kotlin.coroutines.resume

/**
 * Android SpeechRecognizer: on-device first (API 31+), en-US, live partials, rms -> rings.
 * strictly manual - a pause never ends the recording (see [startContinuous] and core ContinuousSession).
 * Only one recognition at a time and never together with an Opus recording. The cloud recognizer is used only
 * when the user turned on the opt-in switch (Settings -> Speech recognition).
 */
class SpeechInput(private val ctx: Context) {
    private var rec: SpeechRecognizer? = null

    val listening: Boolean get() = rec != null

    /** what this phone offers; the English pack is only known on Android 13+ (checkRecognitionSupport) */
    suspend fun probe(): RecognizerInfo = withContext(Dispatchers.Main) {
        val available = SpeechRecognizer.isRecognitionAvailable(ctx)
        val onDevice = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)
        val pack = when {
            !onDevice -> RuPack.UNSUPPORTED
            Build.VERSION.SDK_INT >= 33 -> withTimeoutOrNull(4000) { englishPack33() } ?: RuPack.UNKNOWN
            else -> RuPack.UNKNOWN
        }
        RecognizerInfo(available, onDevice, pack)
    }

    @RequiresApi(33)
    private suspend fun englishPack33(): RuPack = suspendCancellableCoroutine { cont ->
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        fun done(p: RuPack) { r.destroy(); if (cont.isActive) cont.resume(p) }
        try {
            r.checkRecognitionSupport(intent(bias = emptyList()), ctx.mainExecutor, object : RecognitionSupportCallback {
                override fun onSupportResult(s: RecognitionSupport) {
                    fun has(l: List<String>) = l.any { SpeechPlan.supportsRequestedTag(it) }
                    done(when {
                        has(s.installedOnDeviceLanguages) -> RuPack.INSTALLED
                        has(s.pendingOnDeviceLanguages) -> RuPack.DOWNLOADING
                        has(s.supportedOnDeviceLanguages) -> RuPack.AVAILABLE
                        else -> RuPack.UNSUPPORTED
                    })
                }
                override fun onError(error: Int) = done(RuPack.UNKNOWN)
            })
        } catch (_: Exception) { done(RuPack.UNKNOWN) }
        cont.invokeOnCancellation { runCatching { r.destroy() } }
    }

    /** Android 13+: asks the system to download the English on-device model (the system shows its own UI). */
    @MainThread
    fun downloadEnglish(): Boolean {
        if (Build.VERSION.SDK_INT < 33 || !SpeechRecognizer.isOnDeviceRecognitionAvailable(ctx)) return false
        val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx)
        return try { r.triggerModelDownload(intent(emptyList())); true } catch (_: Exception) { false } finally { r.destroy() }
    }

    private fun intent(bias: List<String>, segmented: Boolean = false) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, SpeechPlan.LANG)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        // manual push-to-stop. Ask for long silences; recognizers that ignore this are restarted on their own end.
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, LONG_SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, LONG_SILENCE_MS)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SESSION_MS)
        if (Build.VERSION.SDK_INT >= 33 && segmented) {
            // one long session split into segments (onSegmentResults); it ends on stopListening or after SESSION_MS
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
        }
        if (Build.VERSION.SDK_INT >= 33 && bias.isNotEmpty()) {
            putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, SpeechPlan.biasing(bias))
        }
    }

    /** what a continuous (manual) recording reports */
    interface SessionListener {
        fun onBegin() {}
        /** all words so far, in order (finished segments + the live partial) */
        fun onDisplay(text: String) {}
        fun onLevel(level: Float) {}
        /** after the user's stop: the whole transcript, once. [gaveUp] = the recognizer kept failing */
        fun onFinish(text: String, gaveUp: Boolean)
        /** an engine error before any word was heard (the caller applies SpeechPlan.fallback) */
        fun onFail(code: Int, speechBegan: Boolean)
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    private var session: ContinuousSession? = null
    private var sessionListener: SessionListener? = null
    private var sessionOnDevice = true
    private var sessionBias: List<String> = emptyList()
    /** segmented sessions are tried on API 33+; switched off for this process if the recognizer refuses them */
    private var segmentedOk = Build.VERSION.SDK_INT >= 33
    private var segmentedNow = false

    /**
     * strictly manual recording. Starts listening and keeps listening through pauses (segmented session on
     * Android 13+, else an immediate restart whenever the recognizer ends by itself). Only [stop] ends it.
     * false if the recognizer could not be created (caller decides the fallback).
     */
    @MainThread
    fun startContinuous(onDevice: Boolean, bias: List<String>, l: SessionListener): Boolean {
        cancel()
        val s = ContinuousSession()
        session = s; sessionListener = l; sessionOnDevice = onDevice; sessionBias = bias
        segmentedNow = segmentedOk
        return launchEngine(s, l, reuse = false)
    }

    // “on the device” never turns into the cloud recognizer; below Android 12 there is none, so null
    private fun create(onDevice: Boolean): SpeechRecognizer? = try {
        if (onDevice) (if (Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(ctx) else null)
        else SpeechRecognizer.createSpeechRecognizer(ctx)
    } catch (_: Exception) { null }

    private fun launchEngine(s: ContinuousSession, l: SessionListener, reuse: Boolean): Boolean {
        if (session !== s || s.isFinished) return false
        var r = if (reuse) rec else null
        if (r == null) {
            release()
            r = create(sessionOnDevice) ?: return false
            r.setRecognitionListener(listenerFor(s, l))
            rec = r
        }
        return try { r.startListening(intent(sessionBias, segmentedNow)); s.onStarted(); true }
        catch (_: Exception) {
            if (reuse) launchEngine(s, l, reuse = false) else { release(); false }
        }
    }

    private fun listenerFor(s: ContinuousSession, l: SessionListener) = object : RecognitionListener {
        private fun mine() = session === s && !s.isFinished
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() { if (mine()) { s.onSpeechBegan(); l.onBegin() } }
        override fun onRmsChanged(rmsdB: Float) { if (mine()) l.onLevel(SpeechPlan.level(rmsdB)) }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { if (mine()) l.onLevel(0f) }
        override fun onPartialResults(partialResults: Bundle?) {
            if (!mine()) return
            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                ?.takeIf { it.isNotBlank() }?.let { s.onPartial(it); l.onDisplay(s.display) }
        }
        override fun onResults(results: Bundle?) {
            if (!mine()) return
            act(s, l, s.onSegment(first(results)))
        }
        override fun onSegmentResults(segmentResults: Bundle) {
            if (!mine()) return
            act(s, l, s.onSegment(first(segmentResults), sessionEnded = false)); l.onDisplay(s.display)
        }
        override fun onEndOfSegmentedSession() { if (mine()) act(s, l, s.onSessionEnd()) }
        override fun onError(error: Int) {
            if (!mine()) return
            // a recognizer that does not accept segmented sessions: retry once without them, keep the session
            if (segmentedNow && !s.everHeard && s.segmentCount == 0 && !s.isStopping && !ContinuousSession.isSilence(error)) {
                segmentedNow = false; segmentedOk = false
                main.post { if (!launchEngine(s, l, reuse = false)) act(s, l, s.onError(error, false)) }
                return
            }
            val silence = ContinuousSession.isSilence(error)
            // after a real engine error the instance is recreated; after a pause it is reused (fewer system sounds)
            if (!silence) release()
            act(s, l, s.onError(error, silence))
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    private fun first(b: Bundle?) = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()

    private fun act(s: ContinuousSession, l: SessionListener, a: ContinuousSession.Action) {
        when (a) {
            ContinuousSession.Action.None -> Unit
            ContinuousSession.Action.Restart -> main.post {
                l.onDisplay(s.display)
                if (!launchEngine(s, l, reuse = rec != null)) {
                    // could not listen again: keep the words; the user still decides (a stop finishes)
                    act(s, l, s.stop())
                }
            }
            ContinuousSession.Action.StopEngine -> {
                runCatching { rec?.stopListening() }
                // a recognizer that never answers stopListening must not hang the capture
                main.postDelayed({ if (session === s && !s.isFinished) act(s, l, s.onError(SpeechPlan.ERROR_CLIENT, false)) }, STOP_GRACE_MS)
            }
            is ContinuousSession.Action.Finish -> { endSession(s); l.onLevel(0f); l.onFinish(a.text, s.gaveUp) }
            is ContinuousSession.Action.Fail -> { endSession(s); l.onLevel(0f); l.onFail(a.code, a.speechBegan) }
        }
    }

    private fun endSession(s: ContinuousSession) {
        if (session === s) { session = null; sessionListener = null }
        release()
    }

    /** the user's stop tap: the last words arrive, then onFinish once */
    @MainThread
    fun stop() {
        val s = session; val l = sessionListener
        if (s != null && l != null) act(s, l, s.stop()) else rec?.stopListening()
    }

    /** the user's cancel: nothing is sent */
    @MainThread
    fun cancel() { session?.cancel(); session = null; sessionListener = null; rec?.let { runCatching { it.cancel() } }; release() }

    private fun release() { rec?.let { runCatching { it.destroy() } }; rec = null }

    companion object {
        const val LONG_SILENCE_MS = 60_000L
        const val SESSION_MS = 3_600_000L
        const val STOP_GRACE_MS = 4_000L
    }
}
