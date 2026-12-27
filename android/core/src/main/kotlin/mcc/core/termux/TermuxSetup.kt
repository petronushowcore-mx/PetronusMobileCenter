package mcc.core.termux

/** Probe Termux with a harmless echo through RUN_COMMAND. Show setup steps after permission or configuration loss. */
object TermuxSetup {
    enum class State(val ok: Boolean) {
        UNKNOWN(false), CHECKING(false), OK(true),
        NOT_INSTALLED(false), NO_PERMISSION(false), NOT_ALLOWED(false), NO_ANSWER(false), TERMUX_ERROR(false), BAD_REPLY(false)
    }

    /** v0.5: why the setup can come back */
    const val REINSTALL_NOTE = "Uninstalling and reinstalling the app revokes RUN_COMMAND. " +
        "Tap Grant permission again. Updating the app with the same signature preserves the permission and Termux settings. " +
        "If you reinstall Termux, run the allow-external-apps command again."
    /** One-time allow-external-apps command for the Copy button. */
    const val ONE_TIME_LINE =
        "mkdir -p ~/.termux && (grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null || echo 'allow-external-apps = true' >> ~/.termux/termux.properties) && termux-reload-settings"

    /** python for the bridge (also one-time; a fresh Termux has no python) */
    const val PYTHON_LINE = "pkg install -y python"

    data class Status(val state: State, val title: String, val fix: String? = null, val detail: String? = null) {
        val ok get() = state.ok
        /** the copyable Termux line is shown only for the case it actually fixes */
        val showLine get() = state == State.NOT_ALLOWED || state == State.NO_ANSWER || state == State.TERMUX_ERROR || state == State.BAD_REPLY
    }

    val CHECKING = Status(State.CHECKING, "Checking Termux connection…")
    val OK = Status(State.OK, "Termux connected")

    fun status(state: State, detail: String? = null): Status = when (state) {
        State.OK -> OK
        State.CHECKING -> CHECKING
        State.UNKNOWN -> Status(state, "Termux connection not checked yet", "Tap Check again", detail)
        State.NOT_INSTALLED -> Status(state, "Termux is not installed",
            "Install Termux from F-Droid or GitHub and open it once. The Google Play version is incompatible.", detail)
        State.NO_PERMISSION -> Status(state, "“Run commands in Termux environment” permission missing",
            "Tap Grant permission and allow the request. If no prompt appears, open Android settings → Apps → PetronusOperationalCentre → Permissions → Additional permissions", detail)
        State.NOT_ALLOWED -> Status(state, "Termux does not accept commands from other apps",
            "Open Termux, paste the command below using Copy, press Enter, then tap Check again", detail)
        State.NO_ANSWER -> Status(state, "Termux did not respond",
            "Open Termux to start it, then tap Check again. If that fails, use the command below", detail)
        State.TERMUX_ERROR -> Status(state, "Termux could not run the check",
            "Open Termux, wait for setup to finish, paste the command below and press Enter", detail)
        State.BAD_REPLY -> Status(state, "Unexpected Termux response", "Paste the command below in Termux and check again", detail)
    }

    /** classify one probe outcome ([token] must come back in stdout) */
    fun classify(o: RunOutcome, token: String): Status = when (o) {
        is RunOutcome.NotDelivered -> status(if (o.kind == State.UNKNOWN) guess(o.reason) else o.kind, o.reason)
        RunOutcome.TimedOut -> status(State.NO_ANSWER)
        is RunOutcome.Completed -> when {
            !o.result.ran && (o.result.errmsg ?: "").contains("allow-external-apps", ignoreCase = true) -> status(State.NOT_ALLOWED, o.result.errmsg)
            !o.result.ran -> status(State.TERMUX_ERROR, o.result.errmsg ?: "code ${o.result.err}")
            o.result.stdout.contains(token) -> OK
            else -> status(State.BAD_REPLY, (o.result.stderr.ifBlank { o.result.stdout }).take(300))
        }
    }

    private fun guess(reason: String): State = when {
        reason.contains("not installed") -> State.NOT_INSTALLED
        reason.contains("permission", ignoreCase = true) -> State.NO_PERMISSION
        reason.contains("allow-external-apps") || reason.contains("denied") -> State.NOT_ALLOWED
        else -> State.TERMUX_ERROR
    }
}
