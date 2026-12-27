package mcc.core.exec

import mcc.core.mcc.InvalidCommandArgument
import mcc.core.mcc.Validate
import mcc.core.mcc.Whitelist

/**
 * Send each MCC 3.1.11 bridge request as one allowlisted command. Each option occupies a single
 * argument in --key=value form. Allow only known keys and commands, single-line values and files in Download/MCC.
 * `--by=user` is added only for the commands that change something and only from the user's tap.
 */
object Bridge3111 {
    val READ = setOf("append-preview", "append-history", "nocall-ask", "help-list", "help-read", "help-walk",
        "help-check", "errors", "chain", "context-task", "card-prompt", "models", "models-search", "model-slots",
        "files-plan", "start-check", "errwatch")
    /** Allow trash-auto so the app can save automatic cleanup settings on the server. */
    val WRITE = setOf("append-apply", "append-undo", "append-mode", "nocall-choose", "nocall-tone", "help-import",
        "help-cutter", "chain-export", "context-mode", "context-unload", "context-compress", "card-ingest", "model-install",
        "cut-fetch", "trash-days",
        "trash-kinds", "trash-clean", "trash-auto", "logs")
    /** read commands that take a setting value as positional (shown without --by=user) */
    val SETTING_READ = setOf("append-mode", "nocall-tone", "context-mode", "trash-days", "trash-kinds")
    val OPTS = setOf("text", "target", "rev", "source", "choice", "depth", "slot", "sha256", "repo", "license", "file",
        "dst", "plan", "online", "llm", "kind", "upload")
    val FILE_OPTS = setOf("file")
    const val MAX_VALUE = 2000
}

/** one call of a 3.1.11 bridge command; [id] is the positional (capture id, #N, help id or a setting value) */
data class Exec3111(val cmd: String, val id: String? = null, val opts: Map<String, String> = emptyMap(),
                    val byUser: Boolean = false) {
    init {
        if (cmd !in Bridge3111.READ && cmd !in Bridge3111.WRITE) throw InvalidCommandArgument("Unknown command $cmd")
        id?.let { if (!ID_RX.matches(it)) throw InvalidCommandArgument("Invalid ID $it") }
        opts.forEach { (k, v) ->
            if (k !in Bridge3111.OPTS) throw InvalidCommandArgument("Unknown parameter $k")
            if (v.length > Bridge3111.MAX_VALUE || v.any { it == '\n' || it == '\r' || it == '\u0000' })
                throw InvalidCommandArgument("$k must fit on one line of up to ${Bridge3111.MAX_VALUE} characters")
            if (k in Bridge3111.FILE_OPTS && !(v.startsWith(ExecCommand.SHARED_DIR + "/") && ".." !in v.split('/')))
                throw InvalidCommandArgument("The file for $k must be in ${ExecCommand.SHARED_DIR}")
        }
        if (cmd in Bridge3111.READ && byUser) throw InvalidCommandArgument("$cmd is read-only and does not need --by=user")
    }
    val mutating get() = cmd in Bridge3111.WRITE && !(cmd in Bridge3111.SETTING_READ && id == null)
    val label get() = LABELS[cmd] ?: cmd
    fun argv(execSh: String): List<String> = buildList {
        add(execSh); add(cmd); id?.let { add(it) }
        opts.toSortedMap().forEach { (k, v) -> add(if (k == "online" || k == "upload") "--$k" else "--$k=$v") }
        if (byUser) add("--by=user")
        add(WHITELIST_SHA_ARG)   // RUN_COMMAND has no environment. Supply the app allowlist hash as an argument or the service refuses the record.
        add("--json")
    }

    companion object {
        val WHITELIST_SHA_ARG = "--whitelist-sha=" + Whitelist.SHA256
        val ID_RX = Regex("^#?[A-Za-z0-9][A-Za-z0-9._:-]{0,120}$")
        val LABELS = mapOf(
            "append-preview" to "Preview addition", "append-apply" to "Apply addition",
            "append-undo" to "Undo addition", "append-history" to "Addition history",
            "append-mode" to "Task additions", "nocall-ask" to "Recording without a wake word", "nocall-choose" to "Choose wake word behavior",
            "nocall-tone" to "Follow-up tone", "help-list" to "Help map",
            "help-read" to "Help card", "help-walk" to "Help links", "help-check" to "Check help",
            "help-import" to "Load help map", "help-cutter" to "Splitter help cards",
            "errors" to "Error log", "errwatch" to "Check error log", "chain" to "Witness chain",
            "chain-export" to "Export chain", "context-mode" to "Context mode", "context-task" to "Task context",
            "context-unload" to "Export context", "context-compress" to "Compress context",
            "card-prompt" to "Card prompt for model",
            "card-ingest" to "Accept model reply", "models" to "Models", "models-search" to "Search models",
            "model-install" to "Assign model to slot", "model-slots" to "Model slots", "files-plan" to "File distribution plan",
            "start-check" to "Check execution readiness", "cut-fetch" to "Fetch split results", "trash-days" to "Trash retention",
            "trash-kinds" to "Trash retention periods", "trash-clean" to "Empty trash", "trash-auto" to "Automatically empty trash")
    }
}
