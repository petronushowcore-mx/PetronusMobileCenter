package mcc.app.data

import java.security.MessageDigest
import java.security.PublicKey
import java.time.Instant
import mcc.core.ideas.IdeaAudioVault
import mcc.core.ideas.IdeaStore
import mcc.core.ideas.VaultGate
import mcc.core.ideas.VaultKeys

/** Resolves a selected local recording without copying its audio into the observation database. */
internal class LocalVoiceThoughtSource(
    private val session: VaultGate.Session,
    private val publicKey: () -> PublicKey?,
    private val ideas: IdeaStore,
    private val audio: IdeaAudioVault,
) {
    data class Reference(
        val owner: String,
        val ideaId: String,
        val capturedAt: Instant,
        val audioSha256: String,
        val audioBytes: Int,
    )

    fun ownerAt(epoch: Long): String? = withOwner(epoch) { it }

    fun select(ideaId: String, epoch: Long): Reference? = withOwner(epoch) { owner ->
        if (!IdeaStore.isLocal(ideaId)) return@withOwner null
        val idea = ideas.get(ideaId)
        if (idea.inLocalTrash || idea.source != IdeaStore.SOURCE_VOICE) return@withOwner null
        val firstText = idea.revisions.firstOrNull { it.field == "text" } ?: return@withOwner null
        val original = audio.audio(ideaId) ?: return@withOwner null
        try {
            Reference(owner, ideaId, Instant.parse(firstText.ts), digest(original), original.size)
        } finally {
            original.fill(0)
        }
    }

    fun <T : Any> withAvailable(reference: Reference, epoch: Long, consume: (String?) -> T): T? =
        withOwner(epoch) { owner ->
            val idea = linkedIdea(reference, owner) ?: return@withOwner null
            if (audio.has(reference.ideaId)) consume(idea.title) else null
        }

    /** The consumer uses the verified bytes during the call. The source clears its buffer afterwards. */
    fun <T : Any> withOriginal(reference: Reference, epoch: Long, consume: (ByteArray) -> T): T? =
        withOwner(epoch) { owner ->
            linkedIdea(reference, owner) ?: return@withOwner null
            val original = audio.audio(reference.ideaId) ?: return@withOwner null
            try {
                if (original.size == reference.audioBytes && digest(original) == reference.audioSha256) {
                    consume(original)
                } else null
            } finally {
                original.fill(0)
            }
        }

    private fun linkedIdea(reference: Reference, owner: String): mcc.core.ideas.IdeaLocal? {
        if (owner != reference.owner || !IdeaStore.isLocal(reference.ideaId)) return null
        val idea = ideas.get(reference.ideaId)
        if (idea.inLocalTrash || idea.source != IdeaStore.SOURCE_VOICE) return null
        val firstText = idea.revisions.firstOrNull { it.field == "text" } ?: return null
        return idea.takeIf { Instant.parse(firstText.ts) == reference.capturedAt }
    }

    private fun <T : Any> withOwner(epoch: Long, action: (String) -> T?): T? =
        session.withOpenKey { key ->
            runCatching {
                val public = publicKey()
                if (session.accessEpoch.value != epoch || public == null || !VaultKeys.isPair(public, key)) {
                    null
                } else action(digest(public.encoded))
            }
        }?.getOrNull()

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}

