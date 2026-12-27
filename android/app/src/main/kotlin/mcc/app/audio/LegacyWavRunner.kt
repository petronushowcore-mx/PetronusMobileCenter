package mcc.app.audio

import java.io.File
import kotlinx.coroutines.runBlocking
import mcc.app.MccApp
import mcc.core.audio.LegacyAudioStore
import mcc.core.audio.LegacyWavMigration
import mcc.core.audio.MigrationMarker
import mcc.core.audio.RecordingStorage

/** Move legacy WAV recordings to local MCC trash once. Report only counts. */
object LegacyWavRunner {
    private class DownloadMccStore : LegacyAudioStore {
        private val dir = File(RecordingStorage.SHARED_DIR)
        private val ops = mcc.fm.FileOps { listOf("/storage/emulated/0") }
        override val label = "Download/MCC"
        override fun listNames(): List<String> = dir.listFiles()?.filter { it.isFile }?.map { it.name } ?: emptyList()
        override fun moveToTrash(name: String): Boolean = runBlocking { ops.toTrash(listOf(File(dir, name).path)).getOrNull() == 1 }
        override fun delete(name: String): Boolean = throw UnsupportedOperationException("migration keeps originals")
    }

    /** Return a numeric summary or null after migration. */
    suspend fun runOnce(app: MccApp): String? {
        if (app.settings.legacyWavMigrated) return null
        var local = false
        val res = LegacyWavMigration.run(listOf(DownloadMccStore()), object : MigrationMarker {
            override fun isDone() = false
            override fun markDone() { local = true }
        })
        if (local) app.settings.legacyWavMigrated = true
        val moved = res.moved; val failed = res.failed
        if (moved == 0 && failed == 0) return null
        return "Old WAV files moved to MCC Trash · $moved" + (if (failed > 0) ". Some files remain. The next launch will retry." else "")
    }
}
