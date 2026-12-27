package mcc.app.capture

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mcc.app.audio.RecordedAudio
import mcc.app.audio.RecordingService
import mcc.app.data.MccRepository
import mcc.app.data.Settings
import mcc.app.notify.Notifier
import mcc.app.tts.Speaker
import mcc.core.mcc.BridgeParser
import mcc.core.mcc.CaptureItem
import mcc.core.mcc.CaptureOutcome
import mcc.core.mcc.InvalidCommandArgument
import mcc.core.mcc.MccClient
import mcc.core.mcc.MccCommand
import mcc.core.mcc.MccResult
import mcc.core.mcc.Readback
import mcc.core.mcc.Wording
import mcc.core.mcc.ItemChange
import mcc.core.mcc.Correction
import mcc.core.ideas.IdeaStore
import mcc.core.termux.TermuxResult
import mcc.app.speech.SpeechInput
import mcc.core.mcc.StackWords
import mcc.core.speech.Engine
import mcc.core.speech.RecognizerInfo
import mcc.core.speech.SpeechMode
import mcc.core.speech.SpeechPlan
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.time.ZonedDateTime

data class UndoMessage(val text: String, val actionLabel: String, val action: () -> Unit)

sealed class CaptureState {
    data object Idle : CaptureState()
    /** [autoStop] = the user set "Stop recording automatically"; otherwise [limitMs] is only the 60 min safety cap (not shown) */
    data class Recording(val startedAt: Long, val limitMs: Long, val autoStop: Boolean = false,
                         val mode: mcc.core.mcc.RecordMode? = null) : CaptureState()
    /** the Android recognizer is listening; [partial] = live words so far (no audio file is recorded).
     *  [vault] = dictated inside the open vault (VaultVoice): on the phone only, the words go to the vault */
    data class Listening(val startedAt: Long, val limitMs: Long, val partial: String = "", val onDevice: Boolean = true, val autoStop: Boolean = false,
                         val vault: Boolean = false) : CaptureState()
    data object Saving : CaptureState()
    /** MCC processing stage for recognition, analysis or saving. Null until known. */
    data class Processing(val what: String, val startedAt: Long, val stage: String? = null) : CaptureState()
    data class Done(val outcome: CaptureOutcome) : CaptureState()
    /** [vault] = the failure of a dictation inside the vault; the vault shows it too */
    data class Failed(val message: String, val detail: String? = null, val retainedText: String? = null, val vault: Boolean = false) : CaptureState()
}

/**
 * The capture flow: record -> Opus in Download/MCC -> bridge capture-audio (whisper + MCC) -> result, read-back,
 * notifications -> the user's explicit answers. Every MCC change is one tap = one whitelisted command.
 */
class CaptureController(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val client: MccClient,
    private val settings: Settings,
    private val notifier: Notifier,
    private val speaker: Speaker,
    private val repo: MccRepository,
    private val ideas: IdeaStore,
    private val speech: SpeechInput,
) {
    val state = MutableStateFlow<CaptureState>(CaptureState.Idle)
    val level = MutableStateFlow(0f)
    val last = MutableStateFlow(loadLast())
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val busy = MutableStateFlow(false)
    /** a message with an action button (e.g. "Cancel" after moving to the trash) */
    val undoMessages = MutableSharedFlow<UndoMessage>(extraBufferCapacity = 4)
    /** bumps when a local "no" mark changes, so cards re-read it */
    val marksTick = MutableStateFlow(0)
    private var pendingKeyboard = false
    /** Auto mode: the Android recognizer failed after speech began, so the next tap records Opus for whisper */
    private var whisperNextTap = false
    /** what the phone's recognizer offers (Doctor / Home show it); refreshed on start and from Settings */
    val recognizer = MutableStateFlow<RecognizerInfo?>(null)
    private var limitJob: kotlinx.coroutines.Job? = null

    fun refreshRecognizer() = scope.launch { recognizer.value = runCatching { speech.probe() }.getOrNull() }

    /** the "Check recognizer" tap: same probe, plus a visible result */
    fun recheckRecognizerByUser() = scope.launch {
        messages.tryEmit("Checking speech recognition…")
        val i = runCatching { speech.probe() }.getOrNull()
        recognizer.value = i
        messages.tryEmit(when {
            i == null || !i.available -> "No Android speech recognizer found"
            i.onDevice -> "On-device recognition available. English pack · ${i.ruPack.ru}"
            else -> "Only Android cloud speech recognition is available"
        })
    }

    fun downloadEnglish() = scope.launch(Dispatchers.Main) {
        messages.tryEmit(if (speech.downloadEnglish()) "Android is downloading the English pack. Tap Check in Settings afterwards"
            else "Download the English pack on Android 13 or later, or through Google settings")
    }

    /** the engine the next tap will use */
    fun nextEngine(): Engine =
        if (whisperNextTap) Engine.WHISPER_AUDIO
        else SpeechPlan.choose(SpeechMode.parse(settings.speechMode), recognizer.value, settings.speechCloud)

    private fun loadLast(): CaptureOutcome? {
        val o = settings.lastCaptureJson?.let { runCatching { BridgeParser.capture(it) }.getOrNull() }
        // Drop pre-0.7.2 cached ideas at startup.
        if (settings.lastCaptureJson != null && !mcc.core.mcc.LastCapture.persistable(o?.item)) { settings.lastCaptureJson = null; return null }
        return o
    }

    private fun foreground() = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)

    // ---- recording ----------------------------------------------------------------------------------------
    fun toggleRecording() {
        when (state.value) {
            is CaptureState.Recording -> ctx.startService(RecordingService.intent(ctx, RecordingService.ACTION_STOP))
            is CaptureState.Listening -> scope.launch(Dispatchers.Main) { speech.stop() }
            is CaptureState.Processing, CaptureState.Saving -> messages.tryEmit("Wait for the previous recording to finish processing")
            else -> {
                speaker.stop()
                when (nextEngine()) {
                    Engine.WHISPER_AUDIO -> { whisperNextTap = false; startRecording() }
                    Engine.ANDROID_ON_DEVICE -> listen(onDevice = true)
                    // Keep idea recognition on the device and save to the vault.
                    Engine.ANDROID_CLOUD -> if (settings.recordMode != mcc.core.mcc.RecordMode.EXEC) startRecording() else listen(onDevice = false)
                    Engine.NONE -> state.value = CaptureState.Failed("Android speech recognition unavailable",
                        "No on-device English pack. Cloud access is off. Choose Auto or Whisper in Settings → Speech recognition")
                }
            }
        }
    }

    fun startIdeaRecording() {
        when (state.value) {
            is CaptureState.Recording, is CaptureState.Listening, is CaptureState.Processing, CaptureState.Saving -> {
                messages.tryEmit("Finish the current recording first")
                return
            }
            else -> Unit
        }
        (ctx.applicationContext as mcc.app.MccApp).textCaptureRefusal()?.let {
            messages.tryEmit(it)
            return
        }
        speaker.stop()
        startRecording(RecordingService.ACTION_START_IDEA)
    }

    private fun startRecording(action: String = RecordingService.ACTION_START) =
        ctx.startForegroundService(RecordingService.intent(ctx, action))

    fun cancelRecording() {
        if (state.value is CaptureState.Listening) {
            limitJob?.cancel()
            scope.launch(Dispatchers.Main) { speech.cancel(); state.value = CaptureState.Idle; level.value = 0f }
        } else ctx.startService(RecordingService.intent(ctx, RecordingService.ACTION_CANCEL))
    }

    /**
     * Android SpeechRecognizer; the result goes to MCC as text with --source=voice-android.
     * strictly manual. Pauses never end the capture (the recognizer is restarted and the words appended);
     * only the user's stop tap ends it and sends the whole transcript to MCC exactly once.
     */
    private fun listen(onDevice: Boolean, vault: Boolean = false) = scope.launch(Dispatchers.Main) {
        val limitMs = settings.recordLimitMs
        // Capture the mode at the start. Vault dictation always creates an idea regardless of the current mode.
        val snap = if (vault) mcc.core.speech.VaultVoice.SNAPSHOT else settings.recordMode
        val bias = repo.vocabTerms.value.value.orEmpty().flatMap { listOf(it.term) + it.aliases }
        val ok = speech.startContinuous(onDevice, bias, object : SpeechInput.SessionListener {
            override fun onDisplay(text: String) {
                (state.value as? CaptureState.Listening)?.let { state.value = it.copy(partial = text) }
            }
            override fun onLevel(level: Float) { this@CaptureController.level.value = level }
            override fun onFinish(text: String, gaveUp: Boolean) {
                limitJob?.cancel(); level.value = 0f
                if (gaveUp) messages.tryEmit("Android speech recognition stopped responding. Sending the partial transcript")
                if (text.isBlank()) { state.value = CaptureState.Failed("No speech recognized", "Move closer to the phone and repeat", vault = vault); return }
                if (!mcc.core.mcc.RecordRouter.mayReachMcc(snap, settings.recordMode)) {   // Route both text and voice ideas exclusively to the app vault.
                    finishIdeaTranscript(text, vault)
                    return
                }
                run("Analyzing speech") { MccCommand.CaptureText(text, settings.autostartModel, SpeechPlan.SOURCE) }
            }
            override fun onFail(code: Int, speechBegan: Boolean) {
                limitJob?.cancel(); level.value = 0f
                val why = SpeechPlan.errorRu(code)
                // the vault has no fallback - not whisper in Termux, not an audio recording
                when (if (vault) SpeechPlan.Fallback.NONE else SpeechPlan.fallback(SpeechMode.parse(settings.speechMode), code, speechBegan)) {
                    SpeechPlan.Fallback.WHISPER_NOW -> {
                        messages.tryEmit("Android · $why. Recording with Whisper")
                        state.value = CaptureState.Idle
                        startRecording()
                    }
                    SpeechPlan.Fallback.NEXT_TAP_WHISPER -> {
                        whisperNextTap = true
                        state.value = CaptureState.Failed("Android speech recognition · $why", "Tap again to use Whisper for the next recording")
                    }
                    SpeechPlan.Fallback.NONE -> state.value = CaptureState.Failed("Speech recognition · $why", vault = vault)
                }
            }
        })
        if (!ok) {
            if (vault) state.value = CaptureState.Failed("The phone could not start speech recognition", vault = true)
            else if (SpeechMode.parse(settings.speechMode) == SpeechMode.AUTO) { messages.tryEmit("Android could not start speech recognition. Recording with Whisper"); startRecording() }
            else state.value = CaptureState.Failed("Android speech recognition could not start")
            return@launch
        }
        state.value = CaptureState.Listening(System.currentTimeMillis(), limitMs, onDevice = onDevice, autoStop = settings.maxSeconds > 0, vault = vault)
        limitJob = scope.launch(Dispatchers.Main) {
            delay(limitMs)
            if (state.value is CaptureState.Listening) {
                messages.tryEmit(if (settings.maxSeconds > 0) "Auto-stop after ${settings.maxSeconds / 60} min" else "Recording reached 60 minutes. Saving now")
                speech.stop()
            }
        }
    }

    fun onRecordingStarted(limitMs: Long, mode: mcc.core.mcc.RecordMode) {
        state.value = CaptureState.Recording(System.currentTimeMillis(), limitMs, autoStop = settings.maxSeconds > 0, mode = mode)
    }
    fun onSaving() { state.value = CaptureState.Saving; level.value = 0f }
    fun onRecordingCancelled() { state.value = CaptureState.Idle; level.value = 0f }
    fun onRecordingFailed(msg: String) { state.value = CaptureState.Failed(msg); level.value = 0f }

    /** Transfer ideas identified during processing to the encrypted vault. */
    private var pendingAudio: RecordedAudio? = null
    /** Persist only the path and URI for pending audio so process death is recoverable. */
    private val pendingStore = mcc.core.audio.PendingAudio(java.io.File(ctx.filesDir, "capture-pending.json"))

    /** Recover pending state for late replies that may require a vault transfer. */
    private fun resumePending(): RecordedAudio? {
        val e = pendingStore.load() ?: return null
        if (pendingStore.stale(e)) {
            pendingStore.clear()
            messages.tryEmit("No reply for the previous recording. It is still in Download/MCC")
            return null
        }
        return RecordedAudio(e.path, e.path.substringAfterLast('/'), 0, 0, e.uri, mcc.core.mcc.RecordMode.EXEC)   // Only submitAudio writes a pending execution recording.
    }
    private fun RecordedAudio.at(): Long = pendingStore.load()?.at ?: 0L
    init { scope.launch { resumePending() } }   // Clear stale in-progress entries on startup with a visible notice.

    /** Route the finished recording using the mode captured at its start. */
    fun finishRecording(rec: RecordedAudio) {
        val app = ctx.applicationContext as mcc.app.MccApp
        val route = mcc.core.mcc.RecordRouter.finish(rec.mode, current = settings.recordMode, ports = object : mcc.core.mcc.RecordPorts {
            override fun shareToDownloads(): String = rec.absolutePath          // EXEC: OpusRecorder already wrote Download/MCC
            override fun sendToMcc(sharedPath: String) { submitAudio(rec) }
            override fun saveIdea(): Boolean = runCatching {
                // Refuse capture without a trusted recipient after enrollment. Never fall back to a Keystore-only record.
                app.textCaptureRefusal()?.let { throw mcc.core.ideas.PasswordLayer.CaptureRefused() }
                val bytes = rec.ideaOpus ?: return@runCatching false
                ideas.addLocalVoiceIdea(
                    "voice idea (audio in Vault, no transcript)",
                    bytes,
                    app.ideaAudio,
                    rec.startedAtMs?.let { java.time.Instant.ofEpochMilli(it) },
                )
                marksTick.value++; true
            }.onFailure { e ->
                ideaSaveError = if (e is mcc.core.ideas.PasswordLayer.CaptureRefused) mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE
                    else ideaSaveError
            }.getOrDefault(false)
        })
        when (route) {
            mcc.core.mcc.RecordRouter.Route.IDEA_VAULT -> { state.value = CaptureState.Idle; messages.tryEmit("Idea recorded in the app vault") }
            mcc.core.mcc.RecordRouter.Route.IDEA_NOT_SAVED -> onRecordingFailed(ideaSaveError ?: mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE)
            mcc.core.mcc.RecordRouter.Route.EXEC_MCC -> Unit
        }
    }

    fun submitAudio(rec: RecordedAudio) = if (!mcc.core.mcc.RecordRouter.mayReachMcc(rec.mode, settings.recordMode))   // Use the same routing decision as typed input.
        onRecordingFailed("Idea mode keeps recordings out of MCC") else run("Transcribing and analyzing (${rec.durationMs / 1000} s)") {
        pendingAudio = rec
        runCatching { pendingStore.save(rec.absolutePath, rec.uri) }
        MccCommand.CaptureAudio(rec.absolutePath, settings.autostartModel)
    }

    /** typed text: the same MCC --text path as voice; the app remembers source=keyboard for this record */
    /** Route typed input by mode. submitIdea keeps ideas in the app vault without contacting Termux or MCC. */
    fun submitText(text: String, shown: mcc.core.mcc.RecordMode? = null, openedAt: ZonedDateTime? = null): Boolean {
        if (openedAt != null || mcc.core.mcc.RecordRouter.text(shown, settings.recordMode) != mcc.core.mcc.RecordRouter.TextRoute.EXEC_MCC) {
            val ok = submitIdea(text, openedAt)
            if (ok) messages.tryEmit("Idea recorded in the app vault")
            return ok
        }
        pendingKeyboard = true
        run("Analyzing text") { MccCommand.CaptureText(text, settings.autostartModel) }
        return true
    }

    /** Keep only the visible transcript in screen state without persisting retries. */
    fun finishIdeaTranscript(text: String, vault: Boolean = false) {
        if (submitIdea(text)) {
            state.value = CaptureState.Idle
            messages.tryEmit("Idea recorded in the app vault")
        } else state.value = CaptureState.Failed(ideaSaveError ?: mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE, retainedText = text, vault = vault)
    }

    /**
     * “Dictate” inside the open vault. Starts only when the phone recognises English by
     * itself (VaultVoice.decide); the words then go to the vault whatever the home screen's mode. A second tap ends it.
     * [onRefuse] gets the reason when it can not start; nothing else is tried (no cloud, no whisper, no audio).
     */
    fun dictateIdea(onRefuse: (mcc.core.speech.VaultVoice.Decision.Refuse) -> Unit) {
        when (val s = state.value) {
            is CaptureState.Listening -> {
                if (s.vault) scope.launch(Dispatchers.Main) { speech.stop() } else messages.tryEmit("A recording is in progress on the home screen")
                return
            }
            is CaptureState.Recording, is CaptureState.Processing, CaptureState.Saving -> { messages.tryEmit("Wait for the previous recording to finish processing"); return }
            else -> Unit
        }
        scope.launch(Dispatchers.Main) {
            val info = recognizer.value ?: runCatching { speech.probe() }.getOrNull()?.also { recognizer.value = it }
            when (val d = mcc.core.speech.VaultVoice.decide(android.os.Build.VERSION.SDK_INT, info)) {
                is mcc.core.speech.VaultVoice.Decision.Refuse -> onRefuse(d)
                mcc.core.speech.VaultVoice.Decision.Start -> { speaker.stop(); listen(onDevice = true, vault = true) }
            }
        }
    }

    var ideaSaveError: String? = null; private set

    /** Keep typed ideas entirely in the app. Route changes through the controller. */
    fun isLocalIdea(id: String): Boolean = mcc.core.ideas.IdeaStore.isLocal(id)

    /** A local idea consumes the action without invoking the bridge. */
    private fun localOnly(item: CaptureItem): Boolean {
        if (!isLocalIdea(item.id)) return false
        messages.tryEmit(mcc.core.ideas.IdeaStore.LOCAL_ONLY); return true
    }

    /** Write new ideas to the app vault without shared files or Termux. */
    fun submitIdea(text: String, openedAt: ZonedDateTime? = null): Boolean {
        val refusal = (ctx.applicationContext as mcc.app.MccApp).textCaptureRefusal()
        ideaSaveError = refusal
        if (refusal != null) { messages.tryEmit(refusal); return false }
        val id = runCatching { (ctx.applicationContext as mcc.app.MccApp).storeTypedIdea(text, openedAt) }.getOrElse { e ->
            // Keep exception details out of snackbars and log only the exception class.
            android.util.Log.w("MCC", "Cannot save idea to Vault · " + e.javaClass.simpleName)
            ideaSaveError = if (e is mcc.core.ideas.PasswordLayer.CaptureRefused || e is java.security.GeneralSecurityException || e is java.security.ProviderException) mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE
                else ctx.getString(mcc.app.R.string.idea_not_saved)
            messages.tryEmit(ideaSaveError!!)
            return false
        }
        android.util.Log.i("MCC", "Idea saved in the app vault, ID $id")
        marksTick.value++
        return true
    }

    private fun run(what: String, build: () -> MccCommand) {
        val cmd = try { build() } catch (e: InvalidCommandArgument) { fail(e.message ?: "invalid data", null); return }
        val started = System.currentTimeMillis()
        state.value = CaptureState.Processing(what, started)
        scope.launch {
            val poll = if ("stage" in settings.bridgeCmds) scope.launch { pollStage(started) } else null
            val res = try { client.raw(cmd) } finally { poll?.cancel() }
            when (val r = res) {
                is MccResult.Fail -> fail(r.message, r.detail)
                is MccResult.Ok -> when (val p = MccClient.parseResult(r.value) { BridgeParser.capture(it) }) {
                    is MccResult.Ok -> onOutcome(p.value, raw = r.value.stdout)
                    is MccResult.Fail -> fail(p.message, p.detail)
                }
            }
        }
    }

    /** MCC 3.1.6 stage marker via bridge `stage` (read-only), every 2 s while the capture runs */
    private suspend fun pollStage(started: Long) {
        while (kotlin.coroutines.coroutineContext.isActive) {
            delay(2000)
            val s = (client.stage(settings.bridgeCmds) as? MccResult.Ok)?.value ?: continue
            // a marker older than this capture belongs to the previous one
            if ((s.ts ?: 0.0) * 1000 < started - 3000) continue
            val text = StackWords.stage(s.stage) ?: continue
            (state.value as? CaptureState.Processing)?.let { if (it.startedAt == started) state.value = it.copy(stage = text) }
        }
    }

    private fun fail(msg: String, detail: String?) {
        state.value = CaptureState.Failed(msg, detail)
        if (!foreground()) notifier.failed(msg)
    }

    /** A capture reply that came back with nobody waiting (process restarted, or after the timeout). */
    fun onLateCaptureResult(res: TermuxResult) {
        when (val r = MccClient.parseResult(res) { BridgeParser.capture(it) }) {
            is MccResult.Ok -> onOutcome(r.value, raw = res.stdout)
            is MccResult.Fail -> fail(r.message, r.detail)
        }
    }

    private fun onOutcome(o: CaptureOutcome, raw: String? = null) {
        if (!o.ok && o.item == null) {
            fail(o.error ?: "Not saved", o.stdoutTail?.takeLast(400)); return
        }
        persist(o, raw)
        // After restart, restore pending audio from disk only for a matching reply.
        val rec = pendingAudio ?: resumePending()?.takeIf { r -> pendingStore.matches(r.absolutePath, r.at(), o.audio) }
        pendingAudio = null
        if (rec != null) pendingStore.clear()
        val item = o.item
        if (rec?.uri != null && item != null && item.kind.isIdeaLike) {
            val app = ctx.applicationContext as mcc.app.MccApp
            val ok = runCatching { mcc.app.vault.IdeaAudioIntake.store(ctx, app.ideaAudio, item.id, rec.uri, mcc.core.mcc.VaultText.ideaRaw(o, app.ideaAudio.rawText(item.id))) }.getOrDefault(false)
            messages.tryEmit(if (ok) "Idea recording encrypted in the app vault" else "Could not move the idea recording to Vault. It remains in Download/MCC")
        }
        if (pendingKeyboard) {
            pendingKeyboard = false
            o.item?.let { runCatching { ideas.markSource(it.id, IdeaStore.SOURCE_KEYBOARD) } }
        }
        state.value = CaptureState.Done(o)
        val speech = Readback.speech(o)
        if (foreground()) {
            if (settings.speakReadback) speaker.speak(speech)
        } else {
            notifier.captureSaved(o.item, speech)
            o.item?.takeIf { it.needsAnswer }?.let { notifier.needsAnswer(it, speech) }
        }
        repo.refreshItemsSoon()
        // push buttons: a task may start a local plan at once (auto_start): its question is posted now, not at the next app open
        if (o.item?.isTask == true) runCatching { (ctx.applicationContext as mcc.app.MccApp).exec.checkNotifications() }
    }

    private fun persist(o: CaptureOutcome, raw: String?) {
        last.value = o
        settings.lastCaptureAt = System.currentTimeMillis()
        settings.lastCaptureJson = mcc.core.mcc.LastCapture.toStore(o.item, raw)   // Skip this cache for ideas.
    }

    fun speakAgain() { last.value?.let { speaker.speak(Readback.speech(it)) } }

    fun dismissResult() { state.value = CaptureState.Idle }

    // ---- the user's answers (see mcc.core.mcc.AnswerCard for the state machine) ---------------------------------
    fun saidNo(item: CaptureItem) = item.id in settings.localMarks("no")

    /** "Yes": for a task = MCC --ok (read-back “yes”, goes out with the next push; undoable until then). */
    fun answerYes(item: CaptureItem) {
        if (!item.isTask) { messages.tryEmit(Wording.IDEA_STAYS); return }
        if (item.readbackOk) { messages.tryEmit(Wording.YES_ALREADY); return }
        if (item.promotedAt != null) { messages.tryEmit("Work already started. No approval needed"); return }
        settings.removeLocalMark("no", item.id); marksTick.value++
        action(readNotices = true) { client.ok(item.id) }
    }

    /** A negative answer changes only the local card. */
    fun answerNo(item: CaptureItem) {
        settings.addLocalMark("no", item.id); marksTick.value++
        notifier.clearAnswer()
        messages.tryEmit(Wording.NO_SAID + ". " + Wording.NO_HINT)
    }

    /** Reopen by clearing the local negative answer. */
    fun reopen(item: CaptureItem) {
        settings.removeLocalMark("no", item.id); marksTick.value++
        messages.tryEmit(Wording.ASK_AGAIN)
    }

    /** "Withdraw “yes”": bridge readback-undo (only while the record is still on the phone). */
    fun undoYes(item: CaptureItem) = if (localOnly(item)) Unit else itemAction({ Wording.YES_UNDONE }) { client.readbackUndo(item.id, settings.bridgeCmds) }

    /**
     * "Delete" = to the trash for the user-set period (default from trash_period.json), never a hard delete (mcc.core.mcc.DeletePlan):
     * bridge `trash --days=<TrashPeriod.days>` (MCC record cancelled + trash_until) or, for ideas without a bridge trash,
     * an append-only "trashed" event in the app's idea file. Undo snackbar "Restore".
     */
    fun trash(item: CaptureItem, onDone: () -> Unit = {}) {
        if (busy.value) { messages.tryEmit("Wait for the previous command to finish"); return }
        scope.launch {
            val cmds = repo.bridgeCmdsFor("trash")
            withContext(Dispatchers.Main) {
                when (val plan = mcc.core.mcc.DeletePlan.choose(item, cmds)) {
                    is mcc.core.mcc.DeletePlan.Refuse -> messages.tryEmit("Not deleted · ${plan.reason}")
                    mcc.core.mcc.DeletePlan.Local -> {
                        val until = runCatching { (ctx.applicationContext as mcc.app.MccApp).withTypedWrite { ideas.trash(item.id) } }.getOrElse { messages.tryEmit("Not deleted · ${it.message}"); return@withContext }
                        marksTick.value++
                        undoMessages.tryEmit(UndoMessage(Wording.trashed(until), "Restore") { restore(item) })
                        onDone()
                    }
                    mcc.core.mcc.DeletePlan.Bridge -> itemAction({ null }, onOk = {
                        val v = settings.bridgeVersion
                        val note = if (MccClient.bridgeOutdated(v)) ". Bridge ${v ?: "old"} keeps data for 30 days. Update the bridge in Settings" else ""
                        undoMessages.tryEmit(UndoMessage(Wording.TRASHED + note, "Restore") { restore(item) })
                        onDone()
                    }) { client.trash(item.id, cmds) }
                }
            }
        }
    }

    /** "Restore": the app's own idea trash first, else the bridge restore */
    fun restore(item: CaptureItem) {
        if (runCatching { ideas.get(item.id).inLocalTrash }.getOrDefault(false)) {
            runCatching { (ctx.applicationContext as mcc.app.MccApp).withTypedWrite { ideas.restore(item.id) } }
                .getOrElse { messages.tryEmit(mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE); return }
            marksTick.value++
            messages.tryEmit(Wording.RESTORED)
            return
        }
        if (localOnly(item)) return
        itemAction({ Wording.RESTORED }) { client.restore(item.id, settings.bridgeCmds) }
    }

    /** items in the app's own trash with their keep-until date (Storage) */
    fun localTrash(items: List<CaptureItem>): List<Pair<CaptureItem, String?>> = runCatching {
        val byId = ideas.trashedAmong(items.map { it.id }).associateBy { it.id }
        items.filter { it.id in byId }.map { it to byId[it.id]?.trashUntil }
    }.getOrDefault(emptyList())

    /** ids of ideas in the app's own trash (hidden from lists, shown in Storage) */
    fun localTrashIds(ids: Collection<String>): Set<String> = runCatching { ideas.trashedAmong(ids).map { it.id }.toSet() }.getOrDefault(emptySet())

    /** full raw text for the correction editor / idea card (null with an old bridge) */
    suspend fun fullItem(item: CaptureItem): MccResult<CaptureItem> {
        // The vault is the sole source of full idea text since bridge 0.7.2.
        if (!item.isTask && item.kind.isIdeaLike) {
            if (isLocalIdea(item.id)) return MccResult.Ok(item)
            val app = ctx.applicationContext as mcc.app.MccApp
            val raw = runCatching { app.ideaAudio.rawText(item.id) }.getOrNull()
                ?: return MccResult.Fail("Idea text missing from Vault")
            return MccResult.Ok(item.copy(text = raw, rawText = raw, textLen = raw.length))
        }
        return client.itemFull(item.id, settings.bridgeCmds)
    }

    /**
     * A local idea appends a private revision under the same ID. MCC records use the bridge's correct command,
     * which produces a new record and keeps the previous text.
     */
    fun revise(
        item: CaptureItem,
        text: String,
        onLocalSaved: () -> Unit = {},
        onDone: (Correction) -> Unit = {},
    ) {
        if (busy.value) { messages.tryEmit("Wait for the previous command to finish"); return }
        if (isLocalIdea(item.id)) {   // Record local edits in the idea journal without invoking the bridge.
            runCatching { (ctx.applicationContext as mcc.app.MccApp).withTypedWrite { ideas.reviseLocal(item.id, text) } }
                .onSuccess {
                    marksTick.value++
                    messages.tryEmit("Saved in app")
                    onLocalSaved()
                }
                .onFailure { messages.tryEmit("Not saved · ${it.message}") }
            return
        }
        busy.value = true
        scope.launch {
            val r = try { client.revise(item.id, text, settings.bridgeCmds, settings.autostartModel) }
                catch (e: InvalidCommandArgument) { MccResult.Fail(e.message ?: "invalid data") }
            withContext(Dispatchers.Main) {
                when (r) {
                    is MccResult.Fail -> messages.tryEmit(r.message)
                    is MccResult.Ok -> {
                        val n = r.value.outcome.item
                        if (!r.value.outcome.ok || n == null) messages.tryEmit(r.value.outcome.error ?: "Not saved")
                        else {
                            runCatching { ideas.carry(item.id, n.id) }
                            settings.removeLocalMark("no", item.id); marksTick.value++
                            last.value = r.value.outcome
                            messages.tryEmit("Saved as a new revision. The original text is unchanged" +
                                if (n.isTask) ". Answer yes to the new revision" else "")
                            onDone(r.value)
                        }
                    }
                }
            }
            repo.refreshItems()
            busy.value = false
        }
    }

    /** "Add to dictionary": MCC --vocab-add=heard=correct (future records). */
    fun vocabAdd(heard: String, correct: String) = action(suffix = "") { client.vocabAdd(correct, heard) }

    fun cancelItem(item: CaptureItem) = if (localOnly(item)) Unit else action { client.gated(MccCommand.Cancel(item.id), settings.caps) }

    /** Unclear word: with MCC --word-fix fix this record; without it teach the vocab (future records). */
    fun fixWord(item: CaptureItem, heard: String, correct: String) {
        if (localOnly(item)) return
        if (settings.caps.contains("--word-fix")) action { client.gated(MccCommand.WordFix(item.id, heard, correct), settings.caps) }
        else action(suffix = " This record is read only. Use Correct text.") { client.vocabAdd(correct, heard) }
    }

    fun wordOk(item: CaptureItem, word: String) {
        settings.addLocalMark("word_ok", item.id + "|" + word)
        messages.tryEmit("Marked “$word” as correctly recognized on this phone")
    }

    /** MCC 3.1.5: --promote makes it a task AND MCC hands it to its local Coura inbox at once (its own receipt). */
    fun promote(item: CaptureItem) = if (localOnly(item)) Unit else action(readNotices = true) {
        val r = client.promote(item.id)
        // When promoting an idea, transfer its audio and raw text to task storage and verify the move.
        if (r is MccResult.Ok) {
            val app = ctx.applicationContext as mcc.app.MccApp
            if (app.ideaAudio.has(item.id)) messages.tryEmit(
                if (app.ideaAudio.promoteToTask(item.id, item.id, app.taskMedia)) "Recording and raw idea text moved to task"
                else "Could not move the recording to the task. It remains in Vault")
        }
        r
    }

    /** MCC's own --coura retry (only offered for REFUSED / NOT_CONNECTED / ERROR or a new revision). MCC never
     *  re-sends a held key of the same revision and never repeats OUTCOME_UNKNOWN. */
    fun couraRetry(item: CaptureItem) = if (localOnly(item)) Unit else action { client.couraRetry(item.id, settings.caps) }

    /** [readNotices]: MCC may start the task's local plan at once (--ok, --promote: auto_start), so its plan
     *  question is read right after the yes, as after a new task capture (onOutcome), not at the next open of the app */
    private fun action(suffix: String = "", readNotices: Boolean = false, call: suspend () -> MccResult<mcc.core.mcc.CliReply>) {
        if (busy.value) { messages.tryEmit("Wait for the previous command to finish"); return }
        busy.value = true
        scope.launch {
            val r = call()
            withContext(Dispatchers.Main) {
                messages.tryEmit(when (r) {
                    is MccResult.Ok -> r.value.message + suffix +
                        (r.value.couraLine?.let { "\n" + it.substringBefore(" (local inbox") + " (Coura inbox on this phone, not sent)" } ?: "")
                    is MccResult.Fail -> r.message
                })
            }
            if (r is MccResult.Ok) {
                notifier.clearAnswer()
                refreshLastItem()
                if (readNotices) runCatching { (ctx.applicationContext as mcc.app.MccApp).exec.checkNotifications() }
            }
            busy.value = false
        }
    }

    private fun itemAction(okText: (ItemChange) -> String?, onOk: (ItemChange) -> Unit = {},
                           call: suspend () -> MccResult<ItemChange>) {
        if (busy.value) { messages.tryEmit("Wait for the previous command to finish"); return }
        busy.value = true
        scope.launch {
            val r = call()
            withContext(Dispatchers.Main) {
                when (r) {
                    is MccResult.Ok -> { okText(r.value)?.let { messages.tryEmit(it) }; onOk(r.value) }
                    is MccResult.Fail -> messages.tryEmit(r.message)
                }
            }
            if (r is MccResult.Ok) { notifier.clearAnswer(); refreshLastItem() }
            busy.value = false
        }
    }

    /** After an answer: re-read the record from MCC (never patched locally). */
    private suspend fun refreshLastItem() {
        val page = repo.refreshItems() ?: return
        val cur = last.value ?: return
        val fresh = page.items.firstOrNull { it.id == cur.item?.id } ?: return
        val upd = cur.copy(item = fresh)
        last.value = upd
        (state.value as? CaptureState.Done)?.let { state.value = CaptureState.Done(upd) }
    }
}
