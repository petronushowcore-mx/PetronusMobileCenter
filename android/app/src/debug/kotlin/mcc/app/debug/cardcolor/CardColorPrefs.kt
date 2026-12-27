package mcc.app.debug.cardcolor

import android.content.Context

/** Only this adapter touches SharedPreferences for card colors. Use applicationContext. */
class CardColorPrefs(context: Context) : CardColorKv {
    private val sp = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    override fun read(key: String): Any? = sp.all[key]
    override fun write(key: String, value: String?) { sp.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() }
    val repo = CardColorRepo(this)

    companion object { const val FILE = "mcc_debug_card_color" }
}
