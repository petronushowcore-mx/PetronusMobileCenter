package mcc.app.notify

import mcc.core.vaultfail.VaultFailEvent
import mcc.core.vaultfail.VaultFailSink

/** Use system notifications and the unread count as one vault alert channel. */
class AndroidVaultFailSink(private val notifier: () -> Notifier) : VaultFailSink {
    override val name = NAME
    /** Report failed posts or disabled notifications as undelivered. */
    override fun deliver(e: VaultFailEvent) { check(notifier().vaultWrongPassword()) { "Android did not show a notification" } }
    companion object { const val NAME = "android-notification" }
}
