package mcc.core.agenda

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import mcc.core.accept.UiSigner

/** A close for one accepted plan and the exact binding published by its owner. */
object SignedPlannedClose {
    const val FORMAT = "mcc-agenda-signed-close-1"
    private val wire = SignedAgendaEnvelope(FORMAT, "close", ::checkClose)

    fun validAudience(value: String): Boolean = wire.validAudience(value)
    fun validKeyId(value: String): Boolean = wire.validKeyId(value)

    /** A structural readback. Authentication against the enrolled key is a separate check. */
    data class Stored(val wrapper: JsonObject, val request: JsonObject)

    fun sign(request: JsonObject, audience: String, signer: UiSigner): JsonObject =
        wire.sign(request, audience, signer)

    fun restore(bytes: ByteArray): Stored = wire.restore(bytes).let { Stored(it.wrapper, it.request) }

    internal fun preimage(audience: String, keyId: String, requestSha256: String): ByteArray =
        wire.preimage(audience, keyId, requestSha256)

    private fun checkClose(request: JsonObject): JsonObject {
        require(request["format"] == JsonPrimitive(OurAgendaRequests.CLOSE_V2)) { "Expected a v2 planned close" }
        return OurAgendaRequests.check(request)
    }
}
