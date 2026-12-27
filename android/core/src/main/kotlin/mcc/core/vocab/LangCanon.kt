package mcc.core.vocab

/** This distribution offers the English vocabulary pack only. */
object LangCanon {
    val TEN: List<Pair<String, String>> = listOf("en" to "English")
    val CODES: List<String> = TEN.map { it.first }

    /** Keep supported language codes once each, in display order. */
    fun ordered(langs: Collection<String>): List<String> = CODES.filter { it in langs }
}
