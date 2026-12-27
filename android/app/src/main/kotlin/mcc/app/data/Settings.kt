package mcc.app.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Local app settings (private SharedPreferences, excluded from backup). No secrets are stored here. */
class Settings(ctx: Context) {
    private val p = ctx.getSharedPreferences("mcc_settings", Context.MODE_PRIVATE)

    /** bumps on every change, so every screen that shows a setting recomposes */
    private val _rev = MutableStateFlow(0)
    val rev: StateFlow<Int> = _rev
    private fun put(f: SharedPreferences.Editor.() -> Unit) { p.edit().apply(f).apply(); _rev.value++ }

    /** pass --autostart to MCC (start llama-server if down). Off by default: nothing starts unless the user wants it. */
    var autostartModel: Boolean
        get() = p.getBoolean("autostart", false)
        set(v) = put { putBoolean("autostart", v) }

    /** Choose mode before recording. Unknown values default to private ideas. */
    var recordMode: mcc.core.mcc.RecordMode
        get() = mcc.core.mcc.RecordMode.parse(p.getString("record_mode", null))
        set(v) = put { putString("record_mode", v.raw) }

    /** DoT settings select a white dot on black or the reverse, its size in dp and the timer in minutes. Zero means no time limit. */
    var dotWhiteOnBlack: Boolean
        get() = p.getBoolean("dot_white_on_black", true)
        set(v) = put { putBoolean("dot_white_on_black", v) }
    var dotSizeDp: Float
        get() = mcc.core.dot.DotLook.clampSize(p.getFloat("dot_size_dp", mcc.core.dot.DotLook.DEFAULT_DP))
        set(v) = put { putFloat("dot_size_dp", mcc.core.dot.DotLook.clampSize(v)) }
    var dotMinutes: Int
        get() = p.getInt("dot_minutes", 10).let { if (it in mcc.core.dot.DotTimer.PRESETS_MIN) it else 10 }
        set(v) = put { putInt("dot_minutes", if (v in mcc.core.dot.DotTimer.PRESETS_MIN) v else 10) }

    var speakReadback: Boolean
        get() = p.getBoolean("speak", true)
        set(v) = put { putBoolean("speak", v) }

    /**
     * "Stop recording automatically": 0 = off (default). Recording is strictly manual - only the user's stop tap ends it.
     * Ignore the old "max_seconds" setting. [HARD_CAP_SECONDS] protects storage during long recordings.
     */
    var maxSeconds: Int
        get() = p.getInt("auto_stop_seconds", 0).let { if (it in AUTO_STOP_CHOICES) it else 0 }
        set(v) = put { putInt("auto_stop_seconds", if (v in AUTO_STOP_CHOICES) v else 0) }

    /** limit in ms for the current recording: the user's auto-stop, else the safety cap */
    val recordLimitMs: Long get() = (if (maxSeconds > 0) maxSeconds else HARD_CAP_SECONDS) * 1000L

    companion object {
        val AUTO_STOP_CHOICES = listOf(0, 300, 600, 1800)
        /** Automatic foreground checks. Preserve explicit intervals and manual mode. */
        val BOARD_CHECK_CHOICES = listOf(0, 5, 15, 30, 60, 120, 300, 900)
        const val BOARD_CHECK_DEFAULT = 5
        /** 60 min of Opus (bitrate from paths.json) - a storage safety net; past this the recording is saved and sent, never dropped */
        const val HARD_CAP_SECONDS = 3600
        /** Request freshness threshold bounds and default in minutes. */
        const val REQUEST_FRESH_MIN = 1
        const val REQUEST_FRESH_MAX = 30
        const val REQUEST_FRESH_DEFAULT = 2
    }

    /** CLI flags found by the last doctor run determine the available commands. */
    var caps: Set<String>
        get() = p.getStringSet("caps", emptySet()) ?: emptySet()
        set(v) = put { putStringSet("caps", v) }

    /** commands the installed bridge listed in doctor (0.3+: item, correct, readback-undo, trash, restore) */
    var bridgeCmds: Set<String>
        get() = p.getStringSet("bridge_cmds", emptySet()) ?: emptySet()
        set(v) = put { putStringSet("bridge_cmds", v) }

    /** bridge version from the last doctor run (null = unknown / not installed) */
    var bridgeVersion: String?
        get() = p.getString("bridge_version", null)
        set(v) = put { putString("bridge_version", v) }

    /**
     * the zone the app SHOWS times in (IANA, default Europe/Warsaw). Storage stays UTC; MCC gets the same zone
     * through `tz-set` when the user picks one (if that fails, the app still shows the picked zone).
     */
    var timezone: String
        get() = p.getString("timezone", null)?.takeIf { mcc.core.time.MccTime.isValidZone(it) } ?: mcc.core.time.MccTime.DEFAULT_ZONE
        set(v) = put { putString("timezone", if (mcc.core.time.MccTime.isValidZone(v)) v else mcc.core.time.MccTime.DEFAULT_ZONE) }

    /** Minutes in one stage before Agenda flags a task as stalled.
     * Preserve the previous whole-hour setting until a new value is saved. */
    var stuckMinutes: Int
        get() = p.getInt("stuck_minutes", -1).takeIf { mcc.core.exec.StuckThreshold.valid(it) }
            ?: p.getInt("stuck_hours", -1).takeIf { it in mcc.core.exec.StuckThreshold.PRESET_HOURS }?.times(60)
            ?: mcc.core.exec.Pipeline.DEFAULT_STUCK_MINUTES
        set(v) = put { putInt("stuck_minutes", if (mcc.core.exec.StuckThreshold.valid(v)) v else mcc.core.exec.Pipeline.DEFAULT_STUCK_MINUTES) }

    /** the step of the board's own check while “Agenda” is on screen; 0 = by hand only (entering, “Refresh”) */
    var boardCheckSeconds: Int
        get() = p.getInt("board_check_seconds", BOARD_CHECK_DEFAULT).let { if (it in BOARD_CHECK_CHOICES) it else BOARD_CHECK_DEFAULT }
        set(v) = put { putInt("board_check_seconds", if (v in BOARD_CHECK_CHOICES) v else BOARD_CHECK_DEFAULT) }

    /** Epoch milliseconds until deletion prompts resume. Zero always asks. */
    var deleteNoAskUntil: Long
        get() = p.getLong("delete_no_ask_until", 0L)
        set(v) = put { putLong("delete_no_ask_until", v.coerceAtLeast(0L)) }

    /** short vibration when recording starts/stops */
    var haptics: Boolean
        get() = p.getBoolean("haptics", true)
        set(v) = put { putBoolean("haptics", v) }

    /** The default location for execution recordings is Download/MCC. */
    var recordingStorage: String
        get() = mcc.core.audio.RecordingStorage.parse(p.getString("recording_storage", null)).code
        set(v) = put { putString("recording_storage", mcc.core.audio.RecordingStorage.parse(v).code) }

    /** Skip repeated WAV migration once this flag is set. */
    var legacyWavMigrated: Boolean
        get() = p.getBoolean("legacy_wav_migrated", false)
        set(v) = put { putBoolean("legacy_wav_migrated", v) }

    /** Speech recognition: auto (Android on-device, else whisper) / android / whisper */
    var speechMode: String
        get() = p.getString("speech_mode", "auto") ?: "auto"
        set(v) = put { putString("speech_mode", v) }

    /** Android recognizer may use the network (Google cloud). Off by default: speech stays on the phone. */
    var speechCloud: Boolean
        get() = p.getBoolean("speech_cloud", false)
        set(v) = put { putBoolean("speech_cloud", v) }

    /** "Start all" also starts the tool server 8765. Off by default. */
    var mcpWithStack: Boolean
        get() = p.getBoolean("mcp_with_stack", false)
        set(v) = put { putBoolean("mcp_with_stack", v) }

    var lastCaptureJson: String?
        get() = p.getString("last_capture", null)
        set(v) = put { putString("last_capture", v) }

    var lastCaptureAt: Long
        get() = p.getLong("last_capture_at", 0)
        set(v) = put { putLong("last_capture_at", v) }

    /** ids the user answered "no" to locally / words he marked as heard right (UI only, MCC is not changed) */
    fun localMarks(key: String): Set<String> = p.getStringSet("marks_$key", emptySet()) ?: emptySet()
    fun addLocalMark(key: String, v: String) {
        put { putStringSet("marks_$key", (localMarks(key) + v).toList().takeLast(500).toSet()) }
    }
    fun removeLocalMark(key: String, v: String) {
        put { putStringSet("marks_$key", localMarks(key) - v) }
    }

    /** keys of mcc-notify-1 items already shown as an Android notification (question_id, else file name) */
    val seenNotices = object : mcc.app.data.ExecRepository.SeenStore {
        override fun seen(): Set<String> = p.getStringSet("seen_notices", emptySet()) ?: emptySet()
        override fun add(keys: List<String>) { put { putStringSet("seen_notices", (seen() + keys).toList().takeLast(2000).toSet()) } }
    }

    // Automatic startup and cloud settings.
    /** “Remember auto-start”: after a reboot the app raises everything and keeps the service. Off by default. */
    var rememberAutostart: Boolean
        get() = p.getBoolean("autostart_all", false)
        set(v) = put { putBoolean("autostart_all", v) }
    /** cloud gateway: base URL and model (NOT the key: the key lives encrypted with an Android Keystore key) */
    var cloudUrl: String
        get() = p.getString("cloud_url", "") ?: ""
        set(v) = put { putString("cloud_url", v.trim()) }
    var cloudModel: String
        get() = p.getString("cloud_model", "") ?: ""
        set(v) = put { putString("cloud_model", v.trim()) }
    var cloudStages: Set<String>
        get() = p.getStringSet("cloud_stages", emptySet()) ?: emptySet()
        set(v) = put { putStringSet("cloud_stages", v) }
    /** consent to send text to the cloud: asked once per stage switch-on, can be withdrawn */
    var cloudConsent: Boolean
        get() = p.getBoolean("cloud_consent", false)
        set(v) = put { putBoolean("cloud_consent", v) }
    /** encrypted key blob (base64 iv + ciphertext); the AES key never leaves the Android Keystore */
    var cloudKeyBlob: String?
        get() = p.getString("cloud_key_blob", null)
        set(v) = put { if (v == null) remove("cloud_key_blob") else putString("cloud_key_blob", v) }
    /** Remember the selected model in the numbered list. */
    var modelChoice: String?
        get() = p.getString("model_choice", null)
        set(v) = put { putString("model_choice", v) }
    var nocallTone: String
        get() = p.getString("nocall_tone", "mixed") ?: "mixed"
        set(v) = put { putString("nocall_tone", v) }
    var contextMode: String
        get() = p.getString("context_mode", "task") ?: "task"
        set(v) = put { putString("context_mode", v) }
    var appendMode: String
        get() = p.getString("append_mode", "ask") ?: "ask"
        set(v) = put { putString("append_mode", v) }
    /** Ledger key fingerprint for the receipt check (empty = receipts are UNVERIFIED references) */
    var ledgerFpr: String
        get() = p.getString("ledger_fpr", "") ?: ""
        set(v) = put { putString("ledger_fpr", v.trim()) }
    /** User-selected trash retention in days. Keep TrashPeriod synchronized. */
    var trashDays: Int
        get() = p.getInt("trash_days", mcc.core.v080.TrashPeriod.DEFAULT)
            .coerceIn(mcc.core.v080.TrashPeriod.MIN, mcc.core.v080.TrashPeriod.MAX)
        set(v) { val d = mcc.core.v080.TrashPeriod.set(v); if (!p.contains("trash_days_files")) mcc.fm.FileOps.trashDays = d; put { putInt("trash_days", d) } }  // Preserve an explicit file retention period.

    /** Use the general retention period unless a specific folder overrides it. */
    fun trashKindDays(kind: String): Int = p.getInt("trash_days_$kind", trashDays).coerceIn(mcc.core.v080.TrashPeriod.MIN, mcc.core.v080.TrashPeriod.MAX)
    /** the basket's own period, or null when it follows the storage period */
    fun trashKindOwn(kind: String): Int? = if (p.contains("trash_days_$kind")) trashKindDays(kind) else null
    fun setTrashKindDays(kind: String, d: Int) {
        require(d in mcc.core.v080.TrashPeriod.MIN..mcc.core.v080.TrashPeriod.MAX) { "period $d outside ${mcc.core.v080.TrashPeriod.MIN}..${mcc.core.v080.TrashPeriod.MAX}" }
        if (kind in mcc.core.v080.TrashPeriod.APP_KINDS) mcc.core.v080.TrashPeriod.setKind(kind, d)
        if (kind == "files") mcc.fm.FileOps.trashDays = d
        put { putInt("trash_days_$kind", d) }
    }

    /** Each trash folder has an automatic cleanup setting. Server flags live on MCC. */
    /** Treat MCC as the authoritative source for server cleanup flags. Keep no duplicate preference. */
    fun trashAuto(kind: String): Boolean = if (mcc.core.v080.TrashPeriod.ownerOf(kind) == "server") mcc.core.v080.TrashPeriod.autoOf(kind)
        else p.getBoolean("trash_auto_$kind", mcc.core.v080.TrashPeriodSource.AUTO_DEFAULT)
    fun setTrashAuto(kind: String, on: Boolean) { mcc.core.v080.TrashPeriod.setAuto(kind, on)
        if (mcc.core.v080.TrashPeriod.ownerOf(kind) == "app") put { putBoolean("trash_auto_$kind", on) } }
    /** Automate all defaults to off. */
    var automateAll: Boolean
        get() = p.getBoolean(mcc.core.v080.AutomateAll.KEY, false)
        set(v) = put { putBoolean(mcc.core.v080.AutomateAll.KEY, v) }
    /** Snapshot previous flags before enabling automation. Null means no snapshot. */
    var automatePrev: String?
        get() = p.getString(mcc.core.v080.AutomateAll.PREV_KEY, null)
        set(v) = put { if (v == null) remove(mcc.core.v080.AutomateAll.PREV_KEY) else putString(mcc.core.v080.AutomateAll.PREV_KEY, v) }
    /** Only app configuration controls whether restore requires confirmation. */
    val restoreNoConfirm: Boolean get() = p.getBoolean(mcc.core.v080.RestoreConfirm.KEY, mcc.core.v080.RestoreConfirm.DEFAULT_NO_CONFIRM)
    /** Preference keys for tests. */
    fun trashAutoKeys(): Set<String> = p.all.keys.filter { it.startsWith("trash_auto_") }.toSet()

    // ---- “Appearance” and the Agenda's threshold ---------------------------------------------------
    /** the chosen theme: a built-in one or the user's own file (mcc.core.ui.ThemeShelf); nothing chosen yet = the default theme */
    var themeId: String
        get() = p.getString("theme_id", null) ?: mcc.core.ui.ThemeFiles.DEFAULT_ID
        set(v) = put { putString("theme_id", v) }
    /** Theme choice. Unknown values follow the system. */
    var themeMode: mcc.core.ui.ThemeMode
        get() = mcc.core.ui.ThemeMode.parse(p.getString("theme_mode", null))
        set(v) = put { putString("theme_mode", v.code) }
    /** “Live background”: the theme's background is drawn (on by default); off = the theme on a plain page */
    var liveBackground: Boolean
        get() = p.getBoolean("live_background", true)
        set(v) = put { putBoolean("live_background", v) }
    /** “Reduce motion”: the background stands on one frame (off by default) */
    var lessMotion: Boolean
        get() = p.getBoolean("less_motion", false)
        set(v) = put { putBoolean("less_motion", v) }
    /** For older requests, Agenda verifies the task seal first. Use the default for invalid settings. */
    var requestFreshMinutes: Int
        get() = p.getInt("request_fresh_minutes", REQUEST_FRESH_DEFAULT).let { if (it in REQUEST_FRESH_MIN..REQUEST_FRESH_MAX) it else REQUEST_FRESH_DEFAULT }
        set(v) = put { putInt("request_fresh_minutes", v.coerceIn(REQUEST_FRESH_MIN, REQUEST_FRESH_MAX)) }

    // Restore the file retention override on startup or use the shared default.
    init { val TP = mcc.core.v080.TrashPeriod
        val general = if (p.contains("trash_days")) p.getInt("trash_days", TP.DEFAULT) else null
        TP.set(TP.filesDaysAtStart(general, null))
        TP.APP_KINDS.keys.forEach { k -> if (p.contains("trash_days_$k")) runCatching { TP.setKind(k, p.getInt("trash_days_$k", 0)) } }
        mcc.core.v080.TrashPeriodSource.AUTO_KINDS_APP.forEach { k -> if (p.contains("trash_auto_$k")) TP.setAuto(k, p.getBoolean("trash_auto_$k", true)) }
        // Clear duplicate MCC cleanup flags left by intermediate builds.
        mcc.core.v080.TrashPeriodSource.AUTO_KINDS_SERVER.filter { p.contains("trash_auto_$it") }.takeIf { it.isNotEmpty() }
            ?.let { ks -> p.edit().apply { ks.forEach { remove("trash_auto_$it") } }.apply() }
        mcc.fm.FileOps.trashDays = TP.filesDaysAtStart(general, if (p.contains("trash_days_files")) p.getInt("trash_days_files", 0) else null) }
}
