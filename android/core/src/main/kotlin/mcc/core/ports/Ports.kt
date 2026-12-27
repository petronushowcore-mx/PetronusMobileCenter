package mcc.core.ports

/*
 * Extension points. MCC (and this app) must never invent their own signing, keys, confirm-key, second factor,
 * transport or completion records:
 *   delivery                      -> Coura
 *   signed one-use actions        -> Meta-Coura
 *   completion and confirmation   -> Ledger
 * The default adapters return NotConnected. Integrations supply clients for the corresponding
 * services through these interfaces.
 */

sealed class PortResult<out T> {
    data class Ok<T>(val value: T) : PortResult<T>()
    data class NotConnected(val system: String) : PortResult<Nothing>()
}

/** Delivery of an already-confirmed task to agents. Owned by Coura (MCC push/hand_to_coura today). */
interface DeliveryPort {
    val system: String get() = "Coura"
    suspend fun receipt(captureId: String): PortResult<String>
}

/** A signed one-use action (for example "promote and send now"). Owned by Meta-Coura. */
interface SignedActionPort {
    val system: String get() = "Meta-Coura"
    suspend fun request(actionKind: String, subjectId: String): PortResult<String>
}

/** Completion and confirmation records. The ONLY source of task status "confirmed". Owned by Ledger. */
interface CompletionLedgerPort {
    val system: String get() = "Ledger"
    /** Read-only: the recorded status for a task id, as Ledger has it. */
    suspend fun recordedStatus(taskId: String): PortResult<String>
}

object NotConnectedDelivery : DeliveryPort {
    override suspend fun receipt(captureId: String) = PortResult.NotConnected(system)
}

object NotConnectedSignedActions : SignedActionPort {
    override suspend fun request(actionKind: String, subjectId: String) = PortResult.NotConnected(system)
}

object NotConnectedLedger : CompletionLedgerPort {
    override suspend fun recordedStatus(taskId: String) = PortResult.NotConnected(system)
}

data class Ports(
    val delivery: DeliveryPort = NotConnectedDelivery,
    val signedActions: SignedActionPort = NotConnectedSignedActions,
    val ledger: CompletionLedgerPort = NotConnectedLedger,
)
