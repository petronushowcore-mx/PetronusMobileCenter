package mcc.app.vault

import android.content.Context
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.net.Uri
import java.io.File
import mcc.core.ideas.IdeaAudioVault
import mcc.core.ideas.TaskMediaSink
import mcc.core.ideas.VaultGate

/** Transfer idea audio from shared downloads to the encrypted vault without logging contents. */
object IdeaAudioIntake {
    fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "idea-audio")

    /** Return true only after recording both parts and removing the shared copy. */
    fun store(ctx: Context, vault: IdeaAudioVault, ideaId: String, uri: String, rawText: String): Boolean {
        val u = Uri.parse(uri)
        val bytes = ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } ?: return false
        vault.save(ideaId, bytes, rawText)
        if (vault.audio(ideaId)?.contentEquals(bytes) != true) return false   // Verify before removing the plaintext copy.
        return runCatching { ctx.contentResolver.delete(u, null, null) > 0 }.getOrDefault(false)
    }
}

/** Play in memory without plaintext temporary files. */
class ByteArrayMediaDataSource(private val data: ByteArray) : MediaDataSource() {
    private var closed = false

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (closed || position >= data.size) return -1
        val n = minOf(size.toLong(), data.size - position).toInt()
        System.arraycopy(data, position.toInt(), buffer, offset, n)
        return n
    }

    @Synchronized
    override fun getSize() = if (closed) 0L else data.size.toLong()

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        data.fill(0)
    }
}

object IdeaPlayer {
    private class Playback(
        val player: MediaPlayer,
        val source: ByteArrayMediaDataSource,
        val session: VaultGate.Session,
        val epoch: Long,
    )

    private var playback: Playback? = null
    private const val OPEN_VAULT = "Open the vault to play the recording"

    fun play(vault: IdeaAudioVault, ideaId: String, session: VaultGate.Session): String =
        play(session, "No recording for this idea in the vault") { vault.audio(ideaId) }

    fun play(session: VaultGate.Session, load: () -> ByteArray?): String =
        play(session, "Recording changed or unavailable", load)

    @Synchronized
    private fun play(session: VaultGate.Session, missing: String, load: () -> ByteArray?): String {
        val epoch = session.withOpenKey { session.accessEpoch.value } ?: return OPEN_VAULT
        stop()
        val bytes = load() ?: return missing
        val source = ByteArrayMediaDataSource(bytes)
        var starting: MediaPlayer? = null
        return try {
            val player = MediaPlayer().also { starting = it }
            player.setDataSource(source)
            player.setOnCompletionListener { stopIfCurrent(it) }
            player.setOnErrorListener { failed, _, _ ->
                stopIfCurrent(failed)
                true
            }
            player.prepare()
            val started = session.withOpenKey {
                if (session.accessEpoch.value != epoch) return@withOpenKey false
                playback = Playback(player, source, session, epoch)
                player.start()
                true
            }
            if (started == true) {
                "Playing idea recording"
            } else {
                release(player, source)
                OPEN_VAULT
            }
        } catch (e: Exception) {
            playback = null
            release(starting, source)
            "Playback failed · " + e.javaClass.simpleName
        }
    }

    @Synchronized
    fun stopRetiredSession(session: VaultGate.Session) {
        val active = playback ?: return
        if (active.session === session && session.withOpenKey { session.accessEpoch.value == active.epoch } != true) {
            stop()
        }
    }

    @Synchronized
    private fun stopIfCurrent(player: MediaPlayer) {
        if (playback?.player === player) stop()
    }

    @Synchronized
    fun stop() {
        val active = playback ?: return
        playback = null
        release(active.player, active.source)
    }

    private fun release(player: MediaPlayer?, source: ByteArrayMediaDataSource) {
        try {
            player?.release()
        } catch (_: RuntimeException) {
            // A platform release failure cannot keep the app-owned bytes alive.
        } finally {
            source.close()
        }
    }
}

/** Keep promoted task audio and raw text under files/task-media for verification. */
class AppTaskMediaSink(private val root: File) : TaskMediaSink {
    override fun put(taskId: String, opus: ByteArray, rawText: String): Boolean = runCatching {
        require(Regex("^[A-Za-z0-9][A-Za-z0-9_.:-]{2,80}$").matches(taskId))
        val d = File(root, taskId.replace(':', '_')).apply { mkdirs() }
        File(d, "raw.opus").writeBytes(opus); File(d, "raw.txt").writeText(rawText, Charsets.UTF_8)
        true
    }.getOrDefault(false)
}
