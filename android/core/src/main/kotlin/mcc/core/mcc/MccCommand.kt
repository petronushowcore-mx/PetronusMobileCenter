package mcc.core.mcc

import mcc.core.termux.TermuxCommand
import mcc.core.termux.TermuxPaths
import mcc.core.vocab.VocabRules

/** MCC and bridge locations in Termux. */
data class MccPaths(
    val mccHome: String = TermuxPaths.HOME + "/mcc",
) {
    val captureSh: String get() = "$mccHome/mcc-capture.sh"
    val bridgeDir: String get() = "$mccHome/app-bridge"
    val bridge: String get() = "$bridgeDir/mcc_app_bridge.py"
}

class InvalidCommandArgument(msg: String) : IllegalArgumentException(msg)

/**
 * The complete whitelist of what the app may ask MCC to do. Every value goes as one argv element in the
 * `--option=value` form, so a text that starts with "-" can never become an option. Nothing here pushes,
 * signs, or sets a task to "confirmed": those belong to Coura / Meta-Coura / Ledger. The app never talks to
 * Coura: MCC 3.1.5 hands a promoted task to its local Coura inbox itself (`--promote`), and `--coura` is MCC's
 * own safe retry (a held receipt of the same revision is never re-sent, OUTCOME_UNKNOWN is never repeated).
 */
sealed class MccCommand {
    abstract val label: String
    abstract val mutating: Boolean
    open val kind: String = "plain"
    open val timeoutMs: Long = 90_000
    /** CLI flag that must exist in `mcc-capture.sh --help` (caps) before the UI offers the command. */
    open val requiresFlag: String? = null
    /** bridge command that the installed bridge must list in `doctor` (bridge 0.3+) */
    open val requiresBridge: String? = null

    // ---- read-only -----------------------------------------------------------------------------------------
    /** Proves RUN_COMMAND works at all (Settings checker). */
    data object Ping : MccCommand() { override val label = "MCC connection check"; override val mutating = false; override val timeoutMs = 30_000L }
    data object Doctor : MccCommand() { override val label = "MCC check"; override val mutating = false; override val timeoutMs = 120_000L }
    data class Items(val limit: Int = 150) : MccCommand() {
        init { if (limit !in 1..1000) throw InvalidCommandArgument("limit 1..1000") }
        override val label = "MCC recordings"; override val mutating = false
    }
    data object Vocab : MccCommand() { override val label = "MCC vocabulary"; override val mutating = false }
    /** Move legacy WAV recordings from ~/mcc/capture into trash once. Return counts only. */

    // The service saves captures without confirmation when there is no stdin reply.
    data class CaptureAudio(val audioPath: String, val autostart: Boolean) : MccCommand() {
        init { Validate.audioPath(audioPath) }
        override val label = "MCC voice recording"; override val mutating = true
        override val kind = "capture"; override val timeoutMs = 600_000L
    }
    /** [source] (bridge 0.4, MCC 3.1.6 `--source`): voice-android for the Android recognizer, keyboard for typed text */
    data class CaptureText(val text: String, val autostart: Boolean, val source: String? = null) : MccCommand() {
        init { Validate.text(text); source?.let { Validate.source(it) } }
        override val label = "MCC text entry"; override val mutating = true
        override val kind = "capture"; override val timeoutMs = 600_000L
    }

    // ---- explicit taps, existing MCC 3.1.5 CLI -------------------------------------------------------------
    /** Approve the read-back with --ok. Task status stays unchanged. */
    data class Ok(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "MCC approval"; override val mutating = true
    }
    /**
     * Promote an idea with --promote. Exit 0 means accepted, 1 declined and 2 missing or ambiguous. The service
     * hands the result to the local Coura inbox.
     */
    data class Promote(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Start work in MCC"; override val mutating = true; override val timeoutMs = 180_000L
    }
    /** MCC's own `--coura <id>` retry, offered only for REFUSED / NOT_CONNECTED / ERROR or a changed revision.
     *  MCC refuses to repeat a held key (OUTCOME_UNKNOWN included). Exit 0 held, 1 not handed, 2 no such id. */
    data class CouraRetry(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Retry MCC handoff to Coura"; override val mutating = true
        override val timeoutMs = 180_000L; override val requiresFlag = "--coura"
    }
    /** `--vocab-add 'heard=correct'` or a bare term. */
    data class VocabAdd(val correct: String, val heard: String? = null) : MccCommand() {
        init { Validate.vocab(correct, heard) }
        override val label = "Add to MCC vocabulary"; override val mutating = true
    }
    /** `--vocab-del WORD`: MCC moves it to ~/mcc/trash/vocab/ (a delete that goes to trash). */
    data class VocabDel(val word: String) : MccCommand() {
        init { Validate.vocabWord(word) }
        override val label = "Move vocabulary entry to trash"; override val mutating = true
    }

    /** `--vocab-add=section:heard=term` / `--vocab-add=section:term` (MCC parse_add): the CLI fallback of a vocab
     *  edit when the bridge has no `vocab-edit`. MCC stores a CLI alias as a mishearing ("~"). */
    data class VocabAddIn(val section: String, val term: String, val heard: String? = null) : MccCommand() {
        init { VocabRules.section(section); VocabRules.term(term); heard?.let { VocabRules.term(it.removePrefix("~")) } }
        override val label = "Add to MCC vocabulary"; override val mutating = true
    }

    // ---- bridge 0.3 vocab (MCC's own mcc_vocab functions) ----------------------------------------------------
    data object VocabList : MccCommand() {
        override val label = "MCC vocabulary"; override val mutating = false; override val requiresBridge = "vocab-list"
    }
    data class VocabSearch(val q: String) : MccCommand() {
        init { if (q.isBlank() || q.length > 80 || q.any { it == '\n' || it == '\u0000' }) throw InvalidCommandArgument("Invalid query") }
        override val label = "Search MCC vocabulary"; override val mutating = false; override val requiresBridge = "vocab-search"
    }
    /** one term edited in ONE MCC save; the old line goes to MCC's vocab trash; refused = nothing written */
    data class VocabEdit(val old: String, val term: String, val aliases: List<String>, val section: String) : MccCommand() {
        init {
            VocabRules.term(old); VocabRules.term(term); VocabRules.section(section)
            aliases.forEach { VocabRules.term(it.removePrefix("~")) }
            if (aliases.size > VocabRules.ALIASES_MAX) throw InvalidCommandArgument("More than ${VocabRules.ALIASES_MAX} alternatives")
        }
        override val label = "Edit MCC vocabulary"; override val mutating = true; override val requiresBridge = "vocab-edit"
    }

    // Offer these commands only when the installed service advertises the corresponding flag.
    data class Correct(val id: String, val text: String) : MccCommand() {
        init { Validate.id(id); Validate.text(text) }
        override val label = "Correct text"; override val mutating = true; override val requiresFlag = "--correct"
    }
    data class WordFix(val id: String, val heard: String, val correct: String) : MccCommand() {
        init { Validate.id(id); Validate.vocab(correct, heard) }
        override val label = "Correct word"; override val mutating = true; override val requiresFlag = "--word-fix"
    }
    data class Cancel(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Cancel recording"; override val mutating = true; override val requiresFlag = "--cancel"
    }

    // ---- bridge 0.3: item-level changes, only via MCC's own item functions; offered only when the installed
    //      bridge lists the command in `doctor` (requiresBridge). Nothing is deleted, raw_text is never changed.
    /** Full texts of one item (for the correction editor and the idea card). */
    data class ItemFull(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Full text"; override val mutating = false; override val requiresBridge = "item"
    }
    /**
     * A correction creates a new revision awaiting separate approval. Keep the superseded record and its
     * replacement ID.
     */
    data class Revise(val id: String, val text: String, val autostart: Boolean = false) : MccCommand() {
        init { Validate.id(id); Validate.text(text) }
        override val label = "Corrected version"; override val mutating = true
        override val kind = "capture"; override val timeoutMs = 600_000L; override val requiresBridge = "correct"
    }
    /** Withdraw read-back approval while the record remains on this phone. */
    data class ReadbackUndo(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Undo approval"; override val mutating = true; override val requiresBridge = "readback-undo"
    }
    /** Mark cancelled and set trash_until under TrashPeriod. Keep the file available for restoration. */
    data class Trash(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Move to holding area"; override val mutating = true; override val requiresBridge = "trash"
    }
    data class Restore(val id: String) : MccCommand() {
        init { Validate.id(id) }
        override val label = "Restore from holding area"; override val mutating = true; override val requiresBridge = "restore"
    }

    // ---- bridge 0.4: stage progress, model 8080 and the optional tool server 8765. Only on a user tap. -----
    /** read-only: MCC's stage marker of the running capture */
    data object Stage : MccCommand() {
        override val label = "MCC stage"; override val mutating = false; override val timeoutMs = 20_000L
        override val requiresBridge = "stage"
    }
    data object StackStatusCmd : MccCommand() {
        override val label = "Model and server"; override val mutating = false; override val timeoutMs = 30_000L
        override val requiresBridge = "stack-status"
    }
    /** MCC's own `mcc-model.sh <alias> --bg`, only when 8080 does not answer /health */
    data class ModelStart(val alias: String = "fast") : MccCommand() {
        init { Validate.alias(alias) }
        override val label = "Start model"; override val mutating = true; override val timeoutMs = 180_000L
        override val requiresBridge = "model-start"
    }
    data object ModelStop : MccCommand() {
        override val label = "Stop model"; override val mutating = true; override val timeoutMs = 60_000L
        override val requiresBridge = "model-stop"
    }
    /** `mcc_mcp.py --read-only` on 127.0.0.1:8765, no token, file control off */
    data object McpStart : MccCommand() {
        override val label = "Start server 8765"; override val mutating = true; override val timeoutMs = 60_000L
        override val requiresBridge = "mcp-start"
    }
    /** stops only the server the app started (its pid file); a foreign server is refused */
    data object McpStop : MccCommand() {
        override val label = "Stop server 8765"; override val mutating = true; override val timeoutMs = 30_000L
        override val requiresBridge = "mcp-stop"
    }
    /** Start the model when port 8080 is down. Start the tool server only when [mcp] is enabled. */
    data class StackUp(val mcp: Boolean, val alias: String = "fast") : MccCommand() {
        init { Validate.alias(alias) }
        override val label = "Start all"; override val mutating = true; override val timeoutMs = 240_000L
        override val requiresBridge = "stack-up"
    }

    // ---- v0.5: the same actions without the bridge (fixed scripts, see Direct) ---------------------------------
    data object McpStartDirect : MccCommand() {
        override val label = "Start server 8765"; override val mutating = true; override val timeoutMs = 60_000L
    }
    data class ModelStartDirect(val alias: String = "fast") : MccCommand() {
        init { Validate.alias(alias) }
        override val label = "Start model"; override val mutating = true; override val timeoutMs = 180_000L
    }
    /** mcc-whisper-setup.sh: packages, whisper.cpp build and the ggml model; can take many minutes */
    data object WhisperInstall : MccCommand() {
        override val label = "Install Whisper model"; override val mutating = true; override val timeoutMs = 45 * 60_000L
    }

    /** Writes the bundled bridge to ~/mcc/app-bridge/ (stdin); an older different copy goes to ~/mcc/trash/app-bridge/. */
    data class InstallBridge(val script: String) : MccCommand() {
        init { if (script.isBlank() || !script.startsWith("#!")) throw InvalidCommandArgument("bridge script") }
        override val label = "Install bridge"; override val mutating = true
    }

    /** The bridge requires this mode for capture commands. Ideas never reach MCC. */
    val MODE_EXEC: String get() = "--mode=exec"

    fun toTermux(paths: MccPaths = MccPaths()): TermuxCommand {
        val (exe, argv, stdin) = when (this) {
            Ping -> Triple(TermuxPaths.ECHO, listOf(PING_TOKEN), null)
            Doctor -> bridge(paths, "doctor")
            is Items -> bridge(paths, "items", "--limit=$limit")
            Vocab -> bridge(paths, "vocab")
            is CaptureAudio -> bridge(paths, *(listOf("capture-audio", MODE_EXEC, "--audio=$audioPath") + autoArg(autostart)).toTypedArray())
            is CaptureText -> bridge(paths, *(listOf("capture-text", MODE_EXEC, "--text=" + Validate.oneLine(text)) + autoArg(autostart) +
                listOfNotNull(source?.let { "--source=$it" })).toTypedArray())
            Stage -> bridge(paths, "stage")
            StackStatusCmd -> bridge(paths, "stack-status")
            is ModelStart -> bridge(paths, "model-start", "--alias=$alias")
            ModelStop -> bridge(paths, "model-stop")
            McpStart -> bridge(paths, "mcp-start")
            McpStop -> bridge(paths, "mcp-stop")
            is StackUp -> bridge(paths, *(listOf("stack-up", "--alias=$alias") + (if (mcp) listOf("--mcp") else emptyList())).toTypedArray())
            is ItemFull -> bridge(paths, "item", "--id=$id")
            is Revise -> bridge(paths, *(listOf("correct", "--id=$id", "--text=" + Validate.oneLine(text)) + autoArg(autostart)).toTypedArray())
            is ReadbackUndo -> bridge(paths, "readback-undo", "--id=$id")
            is Trash -> bridge(paths, "trash", "--id=$id", "--days=${DeletePlan.DAYS}")
            is Restore -> bridge(paths, "restore", "--id=$id")
            is Ok -> cli(paths, "--ok=$id")
            is Promote -> cli(paths, "--promote=$id")
            is CouraRetry -> cli(paths, "--coura=$id")
            is VocabAdd -> cli(paths, "--vocab-add=" + (if (heard.isNullOrBlank()) correct.trim() else "${heard.trim()}=${correct.trim()}"))
            is VocabDel -> cli(paths, "--vocab-del=${word.trim()}")
            is VocabAddIn -> cli(paths, "--vocab-add=$section:" + (if (heard.isNullOrBlank()) term.trim() else "${heard.trim().removePrefix("~")}=${term.trim()}"))
            VocabList -> bridge(paths, "vocab-list")
            is VocabSearch -> bridge(paths, "vocab-search", "--q=" + Validate.oneLine(q))
            is VocabEdit -> bridge(paths, "vocab-edit", "--old=${old.trim()}", "--term=${term.trim()}",
                "--aliases=" + aliases.joinToString(",") { it.trim() }, "--section=$section")
            is Correct -> cli(paths, "--correct=$id", "--text=" + Validate.oneLine(text))
            is WordFix -> cli(paths, "--word-fix=$id", "--fix=${heard.trim()}=${correct.trim()}")
            is Cancel -> cli(paths, "--cancel=$id")
            is InstallBridge -> Triple(TermuxPaths.SH, listOf("-c", INSTALL_SCRIPT), script)
            McpStartDirect -> Triple(TermuxPaths.BASH, listOf("-c", Direct.MCP_START), null)
            is ModelStartDirect -> Triple(TermuxPaths.BASH, listOf("-c", Direct.MODEL_START, "mcc-model", alias), null)
            WhisperInstall -> Triple(TermuxPaths.BASH, listOf("-c", Direct.WHISPER_INSTALL), null)
        }
        return TermuxCommand(path = exe, args = argv, stdin = stdin, label = label, kind = kind,
            mutating = mutating, timeoutMs = timeoutMs)
    }

    companion object {
        const val PING_TOKEN = "mcc-app-ping-ok"
        private fun autoArg(a: Boolean) = if (a) listOf("--autostart") else emptyList()
        private fun bridge(p: MccPaths, vararg a: String) = Triple(TermuxPaths.PYTHON, listOf(p.bridge) + a, null as String?)
        // Pass the app allowlist hash on every direct call to mcc-capture.sh.
        private fun cli(p: MccPaths, vararg a: String) = Triple(TermuxPaths.BASH, listOf(p.captureSh) + a + mcc.core.exec.Exec3111.WHITELIST_SHA_ARG, null as String?)

        /** Fixed script, no user data inside; the bridge body arrives on stdin. */
        val INSTALL_SCRIPT = """
            set -e
            d="${'$'}HOME/mcc/app-bridge"; f="${'$'}d/mcc_app_bridge.py"; t="${'$'}f.new.${'$'}${'$'}"
            mkdir -p "${'$'}d"
            cat > "${'$'}t"
            head -c 2 "${'$'}t" | grep -q '#!' || { rm -f "${'$'}t"; echo "bad input" >&2; exit 2; }
            if [ -f "${'$'}f" ] && ! cmp -s "${'$'}t" "${'$'}f"; then
              mkdir -p "${'$'}HOME/mcc/trash/app-bridge"
              mv "${'$'}f" "${'$'}HOME/mcc/trash/app-bridge/mcc_app_bridge.py.${'$'}(date +%Y%m%dT%H%M%S)"
              echo "old copy -> ~/mcc/trash/app-bridge/"
            fi
            mv "${'$'}t" "${'$'}f"; chmod 700 "${'$'}d"; chmod 600 "${'$'}f"
            echo "installed ${'$'}f"
        """.trimIndent()
    }
}

object Validate {
    private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$")
    /** Use the folder and extension from RecordingStorage. */
    private val AUDIO = mcc.core.audio.RecordingStorage.pathRegex
    /** Match the 16,000-character limits of the service journal and bridge so long dictations survive. */
    const val MAX_TEXT = 16000

    fun id(id: String) { if (!ID.matches(id)) throw InvalidCommandArgument("Invalid ID $id") }
    fun audioPath(p: String) { if (!AUDIO.matches(p) || p.contains("..")) throw InvalidCommandArgument("Invalid recording path $p") }
    fun text(t: String) {
        if (t.isBlank()) throw InvalidCommandArgument("Empty text")
        if (t.length > MAX_TEXT) throw InvalidCommandArgument("Text exceeds $MAX_TEXT characters")
        if (t.any { it == '\u0000' }) throw InvalidCommandArgument("NUL character in text")
    }
    /** MCC 3.1.6 --source values the app may send (bridge SOURCES) */
    val SOURCES = setOf("voice-android", "voice-whisper", "keyboard")
    val ALIASES = setOf("fast", "medium")
    fun source(s: String) { if (s !in SOURCES) throw InvalidCommandArgument("Invalid source $s") }
    fun alias(a: String) { if (a !in ALIASES) throw InvalidCommandArgument("Unknown model $a") }
    fun oneLine(t: String) = t.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    fun vocabWord(w: String) {
        val s = w.trim()
        if (s.isEmpty() || s.length > 80 || s.any { it == '\n' || it == '\r' || it == '\u0000' || it == '=' })
            throw InvalidCommandArgument("Invalid word $w")
    }
    fun vocab(correct: String, heard: String?) {
        vocabWord(correct)
        if (heard != null && heard.isNotBlank()) vocabWord(heard)
    }
}
