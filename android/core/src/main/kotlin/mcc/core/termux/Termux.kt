package mcc.core.termux

/** Fixed Termux locations (com.termux, the F-Droid/GitHub build). The app only ever runs absolute paths. */
object TermuxPaths {
    const val PACKAGE = "com.termux"
    const val FILES = "/data/data/com.termux/files"
    const val PREFIX = "$FILES/usr"
    const val HOME = "$FILES/home"
    const val BASH = "$PREFIX/bin/bash"
    const val SH = "$PREFIX/bin/sh"
    const val PYTHON = "$PREFIX/bin/python3"
    const val ECHO = "$PREFIX/bin/echo"
}

/**
 * One RUN_COMMAND call: an executable plus argv (no shell parsing of user text, ever).
 * [stdin] is passed as RUN_COMMAND_STDIN (used only by the bridge installer).
 * [kind] is a local tag so the result receiver knows what came back (e.g. "capture").
 */
data class TermuxCommand(
    val path: String,
    val args: List<String>,
    val workdir: String = TermuxPaths.HOME,
    val stdin: String? = null,
    val label: String,
    val kind: String = "plain",
    val mutating: Boolean,
    val timeoutMs: Long = 90_000,
)

/** The "result" bundle of Termux RUN_COMMAND (TermuxConstants.TERMUX_SERVICE.EXTRA_PLUGIN_RESULT_BUNDLE_*). */
data class TermuxResult(
    val stdout: String,
    val stderr: String,
    val exitCode: Int?,
    /** Termux internal error code; -1 (Errno.ERRNO_SUCCESS) means "the command ran". */
    val err: Int = -1,
    val errmsg: String? = null,
    val stdoutOriginalLength: Int? = null,
) {
    val ran: Boolean get() = err == -1 || err == 0
    val truncated: Boolean get() = stdoutOriginalLength != null && stdoutOriginalLength > stdout.length
}

sealed class RunOutcome {
    data class Completed(val result: TermuxResult) : RunOutcome()
    /** Intent could not be delivered: Termux missing, permission not granted, allow-external-apps off... */
    data class NotDelivered(val reason: String, val kind: TermuxSetup.State = TermuxSetup.State.UNKNOWN) : RunOutcome()
    data object TimedOut : RunOutcome()
}

/** Abstraction over "run this in Termux". Android: RUN_COMMAND intent. Tests: FakeTermuxRunner. */
interface TermuxRunner {
    suspend fun run(command: TermuxCommand): RunOutcome
}
