package mcc.core.ideas

import java.io.File

/**
 * Try the primary notification channel, then the fallback. Always retain an in-app alert until successful vault
 * access, even if system notifications are blocked.
 */
object VaultAlert {
    enum class Route { PRIMARY, FALLBACK, IN_APP_ONLY }

    /** Consider app permission, channel state and Do Not Disturb. */
    fun route(appOn: Boolean, primaryOn: Boolean, fallbackOn: Boolean, primaryBypassesDnd: Boolean, dndBlocks: Boolean): Route = when {
        !appOn -> Route.IN_APP_ONLY
        primaryOn && (!dndBlocks || primaryBypassesDnd) -> Route.PRIMARY
        fallbackOn -> Route.FALLBACK
        primaryOn -> Route.PRIMARY            // Do Not Disturb still leaves a visible notification.
        else -> Route.IN_APP_ONLY
    }

    /** Warn when the system has muted or disabled alerts. */
    fun degraded(r: Route, dndBlocks: Boolean, primaryBypassesDnd: Boolean) = r != Route.PRIMARY || (dndBlocks && !primaryBypassesDnd)

    const val DEGRADED_TEXT = "Android has disabled or muted vault notifications. This screen shows failed password attempts. To enable alerts, open Settings - Notifications - PetronusOperationalCentre - Vault."
    fun unseenText(n: Int) = "Failed password attempts while the vault was locked · $n."

    /** Treat a damaged unread count as one outstanding alert. */
    class Unseen(private val file: File) {
        fun count(): Int = if (!file.exists()) 0 else runCatching { file.readText().trim().toInt() }.getOrDefault(1).coerceAtLeast(1)
        fun add() { val n = runCatching { count() + 1 }.getOrDefault(1); runCatching { VaultKeys.writeAtomic(file, n.toString()) } }
        fun seen() { file.delete() }
    }
}
