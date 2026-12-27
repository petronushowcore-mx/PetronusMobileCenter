package mcc.core.mcc

/**
 * Read-back state machine. Ask with Yes, No and Edit. After No offer editing, recording again or moving to
 * trash. A positive reply sets readback_ok only and never changes task status.
 */
object AnswerCard {
    enum class Phase { ASK, SAID_NO, SAID_YES, FINAL, CLOSED }
    enum class Button(val ru: String) {
        YES("Yes"), NO("No"), FIX("Edit"), UNDO_YES("Undo approval"), REOPEN("Reopen question"),
        TRASH("Move to holding area"), RESTORE("Restore from holding area")
    }
    sealed class Effect {
        data object None : Effect()
        /** MCC `--ok=<id>` */
        data class Ok(val id: String) : Effect()
        /** bridge `readback-undo --id=` */
        data class UndoYes(val id: String) : Effect()
        data class MarkNo(val id: String) : Effect()
        data class ClearNo(val id: String) : Effect()
        data class OpenEditor(val id: String) : Effect()
        data class Trash(val id: String) : Effect()
        data class Restore(val id: String) : Effect()
    }
    data class Step(val effect: Effect, val message: String?)

    /** [saidNo] is a local marker. The service has no corresponding field. */
    fun phase(item: CaptureItem, saidNo: Boolean): Phase = when {
        item.isTrashed || item.isSuperseded -> Phase.CLOSED
        item.status == "pushed" || item.pushedAt != null || item.promotedAt != null || item.revision?.receipt != null -> Phase.FINAL
        item.readbackOk -> Phase.SAID_YES
        item.isCancelled -> Phase.CLOSED
        saidNo -> Phase.SAID_NO
        else -> Phase.ASK
    }

    fun buttons(phase: Phase, item: CaptureItem, bridgeCmds: Set<String>): List<Button> {
        val canTrash = "trash" in bridgeCmds
        val canFix = "correct" in bridgeCmds
        return when (phase) {
            Phase.ASK -> listOfNotNull(Button.YES.takeIf { item.isTask }, Button.NO, Button.FIX.takeIf { canFix })
            Phase.SAID_NO -> listOfNotNull(Button.FIX.takeIf { canFix }, Button.REOPEN, Button.TRASH.takeIf { canTrash })
            Phase.SAID_YES -> listOfNotNull(Button.UNDO_YES.takeIf { "readback-undo" in bridgeCmds && item.onPhoneOnly })
            Phase.FINAL -> emptyList()
            Phase.CLOSED -> listOfNotNull(Button.RESTORE.takeIf { item.isTrashed && "restore" in bridgeCmds })
        }
    }

    /** What a tap does. Taps that are not offered in [phase] do nothing (a stale button never changes MCC). */
    fun reduce(phase: Phase, item: CaptureItem, tap: Button, bridgeCmds: Set<String>): Step {
        if (tap !in buttons(phase, item, bridgeCmds)) return Step(Effect.None, null)
        return when (tap) {
            Button.YES -> Step(Effect.Ok(item.id), null)
            Button.NO -> Step(Effect.MarkNo(item.id), Wording.NO_SAID)
            Button.FIX -> Step(Effect.OpenEditor(item.id), null)
            Button.UNDO_YES -> Step(Effect.UndoYes(item.id), null)
            Button.REOPEN -> Step(Effect.ClearNo(item.id), Wording.ASK_AGAIN)
            Button.TRASH -> Step(Effect.Trash(item.id), null)
            Button.RESTORE -> Step(Effect.Restore(item.id), null)
        }
    }

    /** Show a phase-specific status without claiming task confirmation. */
    fun banner(phase: Phase, item: CaptureItem): String? = when (phase) {
        Phase.ASK -> if (item.isTask) "Is this correct? Answer yes or no" else null
        Phase.SAID_NO -> Wording.NO_SAID
        Phase.SAID_YES -> if (item.onPhoneOnly) Wording.YES_SENT + ". You can undo approval before sending" else Wording.YES_SENT
        Phase.FINAL -> when {
            item.promotedAt != null -> "Work has started. You can no longer undo it on the phone."
            else -> "Already sent. You can no longer undo it on the phone."
        }
        Phase.CLOSED -> when {
            item.isTrashed -> "Move to holding area" + (item.trashUntil?.let { " until ${it.take(10)}" } ?: "")
            item.isSuperseded -> "Replaced by a corrected version" + (item.supersededBy?.let { " ($it)" } ?: "")
            else -> "Cancelled"
        }
    }
}
