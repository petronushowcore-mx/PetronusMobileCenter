package mcc.core.agenda

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** The selected phone key and independently configured audience for planned close. */
data class AgendaCloseScope(val audience: String, val keyId: String)

/** Read the complete ordered grant list for a task. A malformed list grants no keys. */
internal fun readCloseKeyIds(field: JsonElement?): List<String> {
    val values = field as? JsonArray ?: return emptyList()
    val result = ArrayList<String>(values.size)
    for (element in values) {
        val id = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return emptyList()
        if (!SignedPlannedClose.validKeyId(id) || result.lastOrNull()?.let { it >= id } == true) return emptyList()
        result.add(id)
    }
    return result
}

/** Immutable request inputs. Confirming an old target cannot select a replacement card, route or binding. */
sealed interface AgendaCloseTarget {
    val anchor: String
    val sourceCommit: String
    val itemSha256: String

    data class Legacy(
        override val anchor: String, override val sourceCommit: String, override val itemSha256: String,
    ) : AgendaCloseTarget

    data class Signed(
        override val anchor: String, override val sourceCommit: String, override val itemSha256: String,
        val planRevision: Int, val closeBinding: String, val scope: AgendaCloseScope,
    ) : AgendaCloseTarget
}

/** [signedRoute] is available only when the active bridge supports signed close and the phone has its own close scope. */
fun OurAgendaSnapshot.closeTarget(anchor: String, legacyRoute: Boolean, signedRoute: AgendaCloseScope?): AgendaCloseTarget? {
    val item = items.singleOrNull { it.anchor == anchor } ?: return null
    if (!item.movable || item.closeProjectionUnavailable || item.trimmed) return null
    val plan = item.plan ?: return if (item.canLegacyClose && legacyRoute && supports(OurAgendaRequests.CLOSE)) {
        AgendaCloseTarget.Legacy(anchor, revision, item.sha256)
    } else null
    val accepted = item.finalization as? AgendaFinalization.Report ?: return null
    if (!item.showsFinalization || accepted.planRevision != plan.revision || !accepted.acceptanceCompleted ||
        !accepted.mapRecorded || accepted.witness != AgendaWitnessStage.VERDICT_AVAILABLE ||
        accepted.verdict != AgendaFinalVerdict.ACCEPTED) return null
    val binding = item.closeBinding ?: return null
    val scope = signedRoute ?: return null
    if (item.claimActive == false || plan.steps.isEmpty() || plan.steps.any { it.withheld } || !OurAgendaSnapshot.sha.matches(binding) ||
        revision.length != 40 || !supports(SignedPlannedClose.FORMAT) ||
        !SignedPlannedClose.validAudience(scope.audience) || !SignedPlannedClose.validKeyId(scope.keyId) ||
        scope.audience != signedCloseAudience || scope.keyId !in item.closeKeyIds) return null
    return AgendaCloseTarget.Signed(anchor, revision, item.sha256, plan.revision, binding, scope)
}
