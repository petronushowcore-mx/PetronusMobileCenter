package mcc.app.vault

import android.content.Context
import android.os.SystemClock
import android.provider.Settings

/** Use elapsedRealtime and boot count for vault cooldown, independent of wall time. */
class AndroidVaultClock(private val ctx: Context) : mcc.core.ideas.VaultClock {
    override fun elapsedMs(): Long = SystemClock.elapsedRealtime()
    override fun bootCount(): Long? = runCatching { Settings.Global.getInt(ctx.contentResolver, Settings.Global.BOOT_COUNT).toLong() }.getOrNull()
}
