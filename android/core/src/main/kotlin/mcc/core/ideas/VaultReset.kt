package mcc.core.ideas

import java.io.File

/**
 * Reset by moving vault records and idea folders into quarantine, removing the keys and then clearing
 * quarantine. Resume unfinished cleanup at launch.
 */
object VaultReset {
    const val QUARANTINE = "vault-quarantine"

    /** Remove keys even after partial quarantine. Return true only if everything was removed. */
    fun run(targets: List<File>, quarantineRoot: File, deleteKeys: () -> Unit): Boolean {
        quarantineRoot.mkdirs()
        var ok = true
        targets.filter { it.exists() }.forEachIndexed { i, f ->
            val q = File(quarantineRoot, "${System.nanoTime()}-$i-${f.name}")
            if (!f.renameTo(q)) { ok = false; f.deleteRecursively() }
        }
        val keys = runCatching { deleteKeys() }.isSuccess
        return finish(quarantineRoot) && ok && keys && targets.none { it.exists() }
    }

    /** Finish interrupted quarantine cleanup. */
    fun finish(quarantineRoot: File): Boolean = !quarantineRoot.exists() || quarantineRoot.deleteRecursively()
}
