package mcc.app

import android.app.Application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import mcc.app.capture.CaptureController
import mcc.app.data.MccRepository
import mcc.app.data.Settings
import mcc.app.notify.Notifier
import mcc.app.termux.TermuxIntentRunner
import mcc.app.tts.Speaker
import mcc.app.speech.SpeechInput
import mcc.core.ideas.IdeaStore
import mcc.core.tasks.TaskEventLog
import mcc.core.mcc.MccClient
import java.io.File
import java.time.Instant
import java.time.ZonedDateTime
import mcc.core.mcc.MccPaths
import mcc.core.ports.Ports

/** Wire dependencies directly. At startup, purge expired trash once and process pending vault alerts. */
open class MccApp : Application() {
    /** Only tests without Android Keystore override the idea journal cipher. */
    protected open fun vaultCipher(): mcc.core.ideas.LineCipher = mcc.app.vault.KeystoreLineCipher()
    /** Store raw idea text and Opus audio encrypted in noBackupFilesDir. */
    protected open fun blobCipher(): mcc.core.ideas.BlobCipher = mcc.app.vault.KeystoreLineCipher()
    lateinit var ideaAudio: mcc.core.ideas.IdeaAudioVault; private set
    lateinit var secretInbox: mcc.core.ideas.SecretInbox; private set
    val taskMedia by lazy { mcc.app.vault.AppTaskMediaSink(File(filesDir, "task-media")) }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var settings: Settings; private set
    /** the look (theme, mode, background) kept between launches; the user's own themes are files in files/themes */
    val look by lazy { mcc.app.ui.theme.LookStore(settings, mcc.core.ui.ThemeShelf(File(filesDir, "themes"))) }
    lateinit var runner: TermuxIntentRunner; private set
    lateinit var client: MccClient; private set
    lateinit var notifier: Notifier; private set
    lateinit var speaker: Speaker; private set
    lateinit var repo: MccRepository; private set
    lateinit var capture: CaptureController; private set
    /** mcc-exec (MCC 3.1.8.1) reads and the user's taps */
    lateinit var exec: mcc.app.data.ExecRepository; private set
    val agendaVerdictEnrollment by lazy { mcc.app.vault.AgendaVerdictEnrollment(this) }
    val agendaMessageEnrollment by lazy { mcc.app.vault.AgendaMessageEnrollment(this) }
    val agendaCloseEnrollment by lazy { mcc.app.vault.AgendaCloseEnrollment(this) }
    val board by lazy {
        mcc.app.data.OurAgendaRepository(this, scope, runner,
            verdictEnrollment = agendaVerdictEnrollment, messageEnrollment = agendaMessageEnrollment,
            closeAuthority = agendaCloseEnrollment) {
            fun asset(name: String) = assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() }
            mcc.core.agenda.OurAgendaTransport.Bundle(asset("mcc_install_agenda_board.py"), asset("mcc_agenda_board.py"))
        }
    }
    /** push buttons: the plan question answered from the notification (its store on disk, the four answers, the postpone alarms) */
    lateinit var questions: mcc.app.notify.QuestionCenter; private set
    /** push buttons: answer buttons only with a secure lock screen (finger, face, PIN, pattern): there the system unlocks before
     *  an answer; without one every question stays as the other notices (hidden on the lock screen, the tap opens the task) */
    fun keyguardSecure(): Boolean = runCatching { getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure }.getOrDefault(false)
    /** one Android notification per fresh mcc-notify-1 item; only a plan question bound to its plan gets the answer buttons */
    fun postNotice(n: mcc.core.exec.Notice): Boolean = n.let { if (it.answerable && keyguardSecure()) questions.post(it) else notifier.execNotice(it) }
    /** app-local idea metadata (titles, horizon, type, source): files/ideas/<id>.jsonl, append-only, phone only */
    lateinit var ideas: IdeaStore; private set
    /** Keep task status and assignee events in an append-only log on this phone. */
    lateinit var taskEvents: TaskEventLog; private set
    /** Help, cloud access, models, file organization and task tools. */
    lateinit var v080: mcc.app.v080.V080Repository; private set
    /** Coura, Meta-Coura and Ledger connections. */
    val ports = Ports()

    /** Keep the unlocked vault in memory. Persist only the salt and verification tag. */
    val vault = mcc.core.ideas.VaultGate.Session(onClose = ::onVaultClosed, unlock = { p, r -> vaultUnlock(p, r) })

    internal val localVoiceThoughtJournal by lazy { mcc.app.data.LocalVoiceThoughtJournal(this) }

    private fun onVaultClosed() {
        layer?.clearCache()
        mcc.app.vault.IdeaPlayer.stopRetiredSession(vault)
    }
    /** Tests may replace key derivation to exercise memory pressure and contention. */
    protected open fun vaultUnlock(pw: CharArray, record: String?): java.security.PrivateKey? = mcc.core.ideas.VaultKeys.unlock(pw, record)
    /** the widget asked to record; set only by the non-exported ActionTrampoline, consumed by MainActivity.onResume */
    val recordRequest = java.util.concurrent.atomic.AtomicBoolean(false)
    /** Keep task quadrants outside the vault so viewing tasks never reads locked ideas. */
    val quadrantCacheFile: java.io.File get() = java.io.File(noBackupFilesDir, "task-quadrants.v1")
    val taskQuadrants by lazy {
        mcc.core.ideas.TaskQuadrants(mcc.core.ideas.QuadrantCache(quadrantCacheFile), { vault.isOpen },
            { ideas.get(it).quadrant }, { id, q -> ideas.setQuadrant(id, q) })
    }
    val vaultGateFile: java.io.File get() = java.io.File(noBackupFilesDir, "vault-gate.v1")
    /** Reject legacy records after vg4 setup or migration. A rollback requires reset. */
    fun vaultRecord(): String? = runCatching { vaultGateFile.takeIf { it.isFile }?.readText() }.getOrNull()
        ?.let { mcc.core.ideas.VaultKeys.acceptRecord(it, vaultV4OnlyFile.exists()) }
    /** Write the vg4 marker after migration and successful opening. Clear it on reset. */
    val vaultV4OnlyFile: java.io.File get() = java.io.File(noBackupFilesDir, "vault-gate.v4only")
    /** Replace vault records atomically using temporary files and rename. */
    fun vaultEnroll(pw: CharArray) {
        // Never enroll over existing idea, audio or gate data.
        check(mcc.core.ideas.VaultGate.allowEnroll(vaultState())) { "Set a vault password only during FIRST_SETUP with an empty vault" }
        mcc.core.ideas.VaultKeys.writeAtomic(vaultGateFile, mcc.core.ideas.VaultGate.enroll(pw)); pubCache = null; vaultAttempts.onSuccess()
    }
    /** After a valid legacy password, migrate PBKDF2 records to Argon2id vg4, retain the key pair and mark vg4. */
    fun vaultUpgradeKdf(pw: CharArray): Boolean {
        val k = vault.key ?: return false
        val next = mcc.core.ideas.VaultKeys.upgrade(pw, vaultRecord(), k) ?: return false
        mcc.core.ideas.VaultKeys.writeAtomic(vaultGateFile, next); pubCache = null
        vaultMarkV4Only()
        return true
    }
    private fun vaultMarkV4Only() {
        if (!vaultV4OnlyFile.exists() && mcc.core.ideas.VaultKeys.kdfOf(vaultRecord()) != null) runCatching { mcc.core.ideas.VaultKeys.writeAtomic(vaultV4OnlyFile, "vg4") }
    }
    /** Accept approval only through the app UI and keep voice captures separate. */
    val uiYes by lazy {
        java.io.File(noBackupFilesDir, "app-accept-ui.key").delete(); java.io.File(noBackupFilesDir, "app-accept-ui.key.tmp").delete()
        mcc.core.accept.UiYesService(runner, MccPaths().bridge, ::uiYesSigner, ::uiYesId, System::currentTimeMillis)
    }
    private val uiSigner by lazy { mcc.app.vault.KeystoreUiSigner() }
    /** Signs confirmations with the Android Keystore. */
    open fun uiYesSigner(): mcc.core.accept.UiSigner = uiSigner
    private fun uiYesId(): String = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
    /** Persist failed attempt counts without deleting user data. */
    // Use elapsed time and boot count for cooldown. A missing counter with an existing password means maximum delay.
    val vaultAttempts by lazy { mcc.core.ideas.VaultAttempts(java.io.File(noBackupFilesDir, "vault-fails.v1"), mcc.app.vault.AndroidVaultClock(this)) { vaultGateFile.exists() } }
    /** Journal every failed attempt and retain undelivered alerts for retry. */
    val vaultFailJournal by lazy { mcc.core.vaultfail.VaultFailJournal(java.io.File(noBackupFilesDir, mcc.core.vaultfail.VaultFailJournal.FILE)) }
    val vaultFail by lazy { mcc.core.vaultfail.VaultFailChannels(vaultFailJournal, mcc.app.notify.AndroidVaultFailSink { notifier }, vaultFailExtraSink()) }
    /** Termux and automatic push maintain separate cursors outside backups. */
    val vaultFailExtra by lazy {
        val ready = { when { !runner.termuxInstalled() -> "Termux is not installed"; !runner.permissionGranted() -> "Missing RUN_COMMAND permission"; else -> null } }
        fun box(t: mcc.core.vaultfail.VaultFailTransport) = mcc.core.vaultfail.VaultFailOutbox(vaultFailJournal,
            mcc.core.vaultfail.VaultFailCursor(java.io.File(noBackupFilesDir, "vault-fail-${t.name}.cursor")), t)
        val install = { vaultFailInstall.id() }
        mcc.core.vaultfail.VaultFailExtraSink(listOf(box(mcc.core.vaultfail.BridgeTransport(runner, ready, install)), box(mcc.core.vaultfail.PushTransport(runner, ready, install))), scope)
    }
    /** Deduplicate on installation ID and sequence. Clearing app data generates a new ID. */
    val vaultFailInstall by lazy { mcc.core.vaultfail.VaultFailInstall(java.io.File(noBackupFilesDir, mcc.core.vaultfail.VaultFailInstall.FILE)) }
    /** Report undelivered alerts as degraded vault status. */
    fun vaultAlertUndelivered(): List<String> = runCatching { vaultFailExtra.undelivered() }.getOrElse { listOf("Cannot read the alert queue") }
    /** Retry queued alerts in the background when opening the vault screen. */
    fun vaultAlertRetry() { scope.launch { runCatching { vaultFailExtra.flushAll() } } }
    /** Keep this method final to prevent disabling the secondary channel. */
    private fun vaultFailExtraSink(): mcc.core.vaultfail.VaultFailSink = vaultFailExtra
    /** Journal and notify both channels at the same failure point. Surface delivery failures in the UI. */
    fun vaultWrongPassword(): mcc.core.vaultfail.VaultFailChannels.Report = vaultFail.emit()

    /** The UI displays the result of the vault action. */
    sealed class VaultSubmit {
        data class Refused(val msg: String) : VaultSubmit()
        object NotFirstSetup : VaultSubmit()
        data class Opened(val marked: Boolean) : VaultSubmit()
        data class Wrong(val msg: String, val report: mcc.core.vaultfail.VaultFailChannels.Report) : VaultSubmit()
        object EnrollFailed : VaultSubmit()
        /** Another password check is running. Avoid concurrent key derivation. */
        object Busy : VaultSubmit()
        /** Out-of-memory errors cause neither an invalid-password penalty nor an alert. */
        object NoMemory : VaultSubmit()
        companion object {
            const val BUSY_TEXT = "Still checking your password. Wait a few seconds."
            const val NO_MEMORY_TEXT = "Too little memory to check your password. This attempt does not count. Close other apps and try again."
        }
    }
    /** Allow one key derivation per process across rotations and repeated taps. */
    private val vaultKdfBusy = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Run in application scope so rotating or leaving the screen cannot interrupt the check. */
    fun vaultSubmitAsync(a: CharArray, b: CharArray, wrote: Boolean, enrolled: Boolean): kotlinx.coroutines.Deferred<VaultSubmit> =
        scope.async(kotlinx.coroutines.NonCancellable) { try { vaultSubmit(a, b, wrote, enrolled) } finally { mcc.core.ideas.VaultGate.wipe(a, b) } }

    /** Blocking vault action. Use a background dispatcher and report password failures consistently. */
    fun vaultSubmit(a: CharArray, b: CharArray, wrote: Boolean, enrolled: Boolean): VaultSubmit {
        if (!enrolled) mcc.core.ideas.VaultGate.checkNew(a, b, wrote)?.let { return VaultSubmit.Refused(it) }
        if (!vaultKdfBusy.compareAndSet(false, true)) return VaultSubmit.Busy   // Reject overlapping key derivations.
        try { return vaultSubmitLocked(a, enrolled) } finally { vaultKdfBusy.set(false) }
    }

    private fun vaultSubmitLocked(a: CharArray, enrolled: Boolean): VaultSubmit {
        vaultAttempts.waitLeftMs().takeIf { enrolled && it > 0 }?.let { return VaultSubmit.Refused(mcc.core.ideas.VaultAttempts.waitText(it)) }
        // Refresh the state and refuse enrollment if data has appeared (RESET_ONLY).
        if (!enrolled && vaultState() != mcc.core.ideas.VaultGate.State.FIRST_SETUP) return VaultSubmit.NotFirstSetup
        if (!enrolled) {
            try { vaultEnroll(a) } catch (e: mcc.core.ideas.VaultKeys.KdfOutOfMemory) { return VaultSubmit.NoMemory } catch (e: Exception) { return VaultSubmit.EnrollFailed }
            val opened = try { vault.tryOpen(a, vaultRecord()) } catch (e: mcc.core.ideas.VaultKeys.KdfOutOfMemory) { return VaultSubmit.NoMemory }
            if (!opened) { vaultEnrollRollback(); return VaultSubmit.EnrollFailed }   // Never leave an unusable locked vault.
            return vaultOpened()
        }
        // Persist the attempt before slow key derivation and reset the counter on success.
        val charge = vaultAttempts.charge()
        val ok = try { vault.tryOpen(a, vaultRecord()) } catch (e: mcc.core.ideas.VaultKeys.KdfOutOfMemory) {
            vaultAttempts.refund(charge); return VaultSubmit.NoMemory   // Refund failed allocation without a password penalty or alert.
        }
        if (ok) { runCatching { vaultUpgradeKdf(a) }; return vaultOpened() }   // Migrate the legacy key derivation to Argon2id.
        // Record the failure, retain all data and notify both channels.
        val rep = vaultWrongPassword()
        val msg = mcc.core.ideas.VaultAttempts.NOTICE + " " + mcc.core.ideas.VaultAttempts.waitText(vaultAttempts.waitLeftMs()) +
            (if (rep.ok) "" else " " + mcc.core.vaultfail.VaultFailChannels.DEGRADED)   // Surface notification failures.
        return VaultSubmit.Wrong(msg, rep)
    }

    private fun vaultOpened(): VaultSubmit {
        vaultAttempts.onSuccess()
        vaultMarkV4Only()
        runCatching { mcc.core.ideas.VaultAlert.Unseen(java.io.File(noBackupFilesDir, mcc.app.notify.Notifier.UNSEEN_FILE)).seen() }
        val rewrap = vaultRewrap()
        runCatching { v080.purgeIdeasAfterVaultOpen(ideas) }   // Read idea trash retention only after unlocking.
        return VaultSubmit.Opened(rewrap)
    }

    /** Roll back incomplete enrollment before any data is written under it. */
    private fun vaultEnrollRollback() {
        val anyData = runCatching { ideas.hasPasswordData() || ideaAudio.hasPasswordData() || ideas.hasAnyData() || ideaAudio.hasAnyData() || secretInbox.hasAnyData() }.getOrDefault(true)
        if (anyData) return
        vault.close(); runCatching { vaultGateFile.delete() }; vaultAttempts.forget(); pubCache = null
    }
    @Volatile private var pubCache: Pair<String, java.security.PublicKey?>? = null
    /** Public vault key for capturing new ideas without a password. */
    private fun vaultPub(): java.security.PublicKey? {
        val r = vaultRecord() ?: return null
        pubCache?.let { if (it.first == r) return it.second }
        return mcc.core.ideas.VaultKeys.publicKey(r).also { pubCache = r to it }
    }
    private var layer: mcc.core.ideas.PasswordLayer? = null
    /** A missing or corrupt record is not a fresh setup. Leave voice routing unchanged. */
    fun textCaptureRefusal(): String? = when (vaultState()) {
        mcc.core.ideas.VaultGate.State.RESET_ONLY -> "Idea not saved. A vault record is missing or damaged. Open the Vault screen. Your text remains on screen."
        mcc.core.ideas.VaultGate.State.LOCKED -> layer?.captureRefusal() ?: if (layer == null) mcc.core.ideas.PasswordLayer.OPEN_FOR_CAPTURE else null
        // Allow the inner layer only for a clean first setup. Never allow it during reset-only recovery.
        mcc.core.ideas.VaultGate.State.FIRST_SETUP -> null
    }
    /** Pin the recipient immediately after admission to prevent fallback during sealing. */
    fun storeTypedIdea(text: String, openedAt: ZonedDateTime? = null): String =
        withTypedWrite { ideas.addLocalIdea(text, openedAt) }

    /** Accept only synchronous UI text events here. Completed voice sources use a separate path. */
    fun <T> withTypedWrite(write: () -> T): T {
        val refusal = textCaptureRefusal()
        if (refusal != null) throw mcc.core.ideas.PasswordLayer.CaptureRefused()
        val pl = layer ?: throw mcc.core.ideas.PasswordLayer.CaptureRefused()
        return pl.withTextRecipient(vaultState() != mcc.core.ideas.VaultGate.State.FIRST_SETUP, write)
    }

    /** Choose the vault entry screen. */
    fun vaultState(): mcc.core.ideas.VaultGate.State = mcc.core.ideas.VaultGate.state(vaultRecord(), vaultGateFile.exists(),
        ideas.hasPasswordData() || ideaAudio.hasPasswordData(), ideas.hasAnyData() || ideaAudio.hasAnyData() || secretInbox.hasAnyData())
    /** Reset removes all ideas, vault records and keys. */
    // Quarantine by rename, remove Keystore keys and then remove quarantined data.
    fun vaultReset() {
        vault.close()
        mcc.core.ideas.VaultReset.run(listOf(File(filesDir, "ideas"), mcc.app.vault.IdeaAudioIntake.dir(this), java.io.File(noBackupFilesDir, "secret-inbox"), vaultGateFile, quadrantCacheFile,
            mcc.app.data.LocalVoiceThoughtJournal.directory(this),
            java.io.File(noBackupFilesDir, "vault-gate.v1.part"), pubMacFile, java.io.File(noBackupFilesDir, mcc.app.vault.KeystorePubTrust.FILE + ".part"), vaultV4OnlyFile), vaultQuarantine) { vaultDeleteKeys() }
        runCatching { pubTrust.clear() }
        vaultAttempts.forget(); pubCache = null; layer?.clearCache()
    }
    private val vaultQuarantine: java.io.File get() = java.io.File(noBackupFilesDir, mcc.core.ideas.VaultReset.QUARANTINE)
    /** Delete vault keys on reset. A later write creates a fresh key. */
    // Include the public-key marker key.
    protected open fun vaultDeleteKeys() { mcc.app.vault.KeystoreLineCipher.deleteKey(); runCatching { mcc.app.vault.KeystorePubTrust.deleteKey() } }
    /** The Keystore marker authenticates the public key for password-layer writes while locked. */
    private val pubMacFile: java.io.File get() = java.io.File(noBackupFilesDir, mcc.app.vault.KeystorePubTrust.FILE)
    private val pubTrust by lazy { mcc.app.vault.KeystorePubTrust(pubMacFile) }
    /** Migrate Keystore-only records to the password layer after unlocking. */
    fun vaultRewrap(): Boolean {
        val marked = layer?.rememberIfOpen() == true   // Mark the public key after setup or unlock.
        runCatching { ideas.migrateLegacy() }
        runCatching { ideaAudio.rewrapAll() }
        return marked
    }

    override fun onCreate() {
        super.onCreate()
        // recovery of the file manager's journals never puts a file into the app's own data folder
        com.explorer.fileexplorer.core.storage.FileOperationStaging.forbiddenRoots = setOf(dataDir)
        settings = Settings(this)
        // the look chosen last time, before the first screen is drawn; a look that cannot be read is not a
        // reason to fail the start (the default theme stays)
        runCatching { look.load() }.onFailure { android.util.Log.w("MCC", "look: " + it.javaClass.simpleName) }
        // Lock the vault on phone lock or app backgrounding.
        runCatching { androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            override fun onStop(owner: androidx.lifecycle.LifecycleOwner) { vault.close() } }) }
        // Remove orphaned Opus cache files before recording in this process.
        runCatching { mcc.app.audio.OpusRecorder.sweepOrphanTemps(cacheDir) }
        mcc.app.ui.RestoreGate.noConfirm = { settings.restoreNoConfirm }   // Use the saved restore confirmation setting.
        runner = TermuxIntentRunner(this)
        client = MccClient(runner, MccPaths())
        notifier = Notifier(this).also { it.createChannels() }
        // Retry pending alerts once per process startup without a persistent service.
        scope.launch { runCatching { vaultFailExtra.flushAll() } }
        speaker = Speaker(this)
        repo = MccRepository(scope, client, settings)
        exec = mcc.app.data.ExecRepository(scope, mcc.core.exec.ExecClient(runner, MccPaths()), settings.seenNotices)
        questions = mcc.app.notify.QuestionCenter(this, notifier, exec,
            mcc.app.notify.QuestionStore(java.io.File(noBackupFilesDir, mcc.app.notify.QuestionStore.FILE)))
        exec.onPlanAnswered = { id, state, qid -> questions.closeFor(id, state, qid) }   // answered in the app: its notification question closes
        exec.onNoticesRead = { questions.reconcile() }
        // Encrypt idea journals with Android Keystore and migrate legacy plaintext journals.
        val pl = mcc.core.ideas.PasswordLayer(vaultCipher(), runCatching { blobCipher() }.getOrNull(), { vaultPub() }, { vault.key }, pubTrust)
        layer = pl
        runCatching { mcc.core.ideas.VaultReset.finish(vaultQuarantine) }   // Finish an interrupted reset.
        ideas = IdeaStore(File(filesDir, "ideas"), pl) { Instant.now().toString() }
        ideaAudio = mcc.core.ideas.IdeaAudioVault(mcc.app.vault.IdeaAudioIntake.dir(this), pl)
        // Require enrollment and the password layer before storing secret inbox records.
        secretInbox = mcc.core.ideas.SecretInbox(
            java.io.File(noBackupFilesDir, "secret-inbox"),
            { vaultPub() },
            { pl.sealBytes(it) },
            { 1L },
        )
        runCatching { ideas.migrateLegacy() }.onFailure { android.util.Log.w("MCC", "Could not migrate vault idea logs · " + it.javaClass.simpleName) }
        // Expire recording trash only when file trash automatic cleanup is enabled.
        runCatching { mcc.app.audio.RecordingTrashAndroid.purgeAtStart(this) }
        // Clean rec-keep at launch and on a timer as well as before recording.
        mcc.core.audio.RecKeep.sweepLoop(scope, File(filesDir, mcc.core.audio.RecKeep.DIR))
        taskEvents = TaskEventLog(File(filesDir, "task_events")) { Instant.now().toString() }
        exec.localWiki = runCatching { mcc.core.exec.WikiLocal(assets.open(mcc.core.exec.WikiLocal.ASSET).use { it.readBytes().toString(Charsets.UTF_8) }) }.getOrNull()  // Read the local Wiki packaged with the app.
        exec.onTaskTrashChanged = { repo.refreshItemsSoon() }
        exec.onFreshNotice = ::postNotice
        v080 = mcc.app.v080.V080Repository(this, scope, mcc.core.exec.ExecClient(runner, MccPaths()), settings) { exec.messages.tryEmit(it) }
        scope.launch { if (settings.automateAll) v080.runAutomatedStart(ideas) else { v080.autoPurgeAppTrash(ideas).join(); v080.checkPendingTrash(ideas) } }  // With automation off, prompt for a decision.
        capture = CaptureController(this, scope, client, settings, notifier, speaker, repo, ideas, SpeechInput(this))
        // Move legacy WAV files to trash once and report counts only.
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { mcc.app.audio.LegacyWavRunner.runOnce(this@MccApp) }.getOrNull()?.let { capture.messages.tryEmit(it) }
        }
    }

    fun bridgeScript(): String = assets.open("mcc_app_bridge.py").use { it.readBytes().toString(Charsets.UTF_8) }
}
