package mcc.core.mcc

/** Home mode button state. Keep the current mode bright, filled and selected even when it is already active. */
data class ModeButtonState(val mode: RecordMode, val label: String, val selected: Boolean, val clickable: Boolean, val stateDescription: String)

object ModeChoice {
    /** Send the recording to Execution or Vault. */
    fun label(m: RecordMode) = if (m == RecordMode.IDEA) "Vault" else "Execution"

    fun states(current: RecordMode, busy: Boolean): List<ModeButtonState> = RecordMode.entries.map { m ->
        val sel = m == current
        ModeButtonState(m, label(m), selected = sel, clickable = !busy && !sel,
            stateDescription = if (sel) "selected" else "not selected")
    }
}
