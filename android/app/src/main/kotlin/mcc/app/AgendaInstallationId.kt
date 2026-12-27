package mcc.app

import android.content.Context
import java.util.UUID

internal object AgendaInstallationId {
    private const val PREFS = "our-agenda-device"
    private const val KEY = "id"

    fun existing(context: Context): String? = preferences(context).getString(KEY, null)

    fun existingOrCreate(context: Context): String {
        val prefs = preferences(context)
        return prefs.getString(KEY, null) ?: "mcc-${UUID.randomUUID()}".also {
            check(prefs.edit().putString(KEY, it).commit()) { "Installation ID could not be saved" }
        }
    }

    private fun preferences(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
