package mcc.core.v080

/** Restoration requires a user action and asks for confirmation by default. */
object RestoreConfirm {
    const val KEY = "restore_no_confirm"
    const val DEFAULT_NO_CONFIRM = false
    const val YES = "Restore"
    const val NO = "Cancel"
    fun title(what: String): String = "Restore $what from trash?"
    const val NOTE = "Restoring requires your confirmation."
    /** Determine whether the restore prompt is needed from [noConfirmTick]. */
    fun needed(noConfirmTick: Boolean): Boolean = !noConfirmTick
    /** Route restoration through [ask] and call [restore] on explicit acceptance. */
    fun gate(noConfirmTick: Boolean, what: String, ask: (String, () -> Unit) -> Unit, restore: () -> Unit) {
        if (needed(noConfirmTick)) ask(title(what), restore) else restore()
    }
}
