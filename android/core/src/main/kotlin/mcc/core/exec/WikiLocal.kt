package mcc.core.exec

/** Read MCC-WIKI-EN.md from APK assets. Match service page and section IDs so help works offline without Termux. */
class WikiLocal(val text: String) {
    val sections: List<WikiSection>
    val index: WikiIndex

    init {
        val pages = ArrayList<Pair<WikiPage, List<WikiSection>>>()
        var file: String? = null; var title = ""; val lines = ArrayList<String>()
        fun flush() { val f = file ?: return; val s = sectionsOf(f, title, lines.joinToString("\n").trim())
            pages += WikiPage(f, title, s.map { WikiSectionRef(it.id, it.title) }) to s }
        for (l in text.lines()) {
            val m = PAGE_RX.matchEntire(l)
            if (m != null) { flush(); file = m.groupValues[1]; title = m.groupValues[2].trim(); lines.clear() }
            else if (file != null) lines += l
        }
        flush()
        sections = pages.flatMap { it.second }
        index = WikiIndex(pages.map { it.first }, sections.size, RELEASE_RX.find(text)?.groupValues?.get(1))
    }

    fun section(id: String): WikiSection? = sections.firstOrNull { it.id == id }
    /** Find a section by the title stored on a help card. */
    fun byTitle(title: String): WikiSection? = sections.firstOrNull { it.title == title.trim() }

    companion object {
        const val ASSET = "MCC-WIKI-EN.md"
        private val PAGE_RX = Regex("""^<!-- page: ([a-z0-9-]+\.md) \| (.+?) -->\s*$""")
        private val RELEASE_RX = Regex("""Installation and updates? (\d+\.\d+\.\d+)""", RegexOption.IGNORE_CASE)
        fun slug(s: String): String = s.lowercase().replace(Regex("[^0-9a-z]+"), "-").trim('-').take(60).ifEmpty { "section" }

        private fun sectionsOf(file: String, pageTitle: String, text: String): List<WikiSection> {
            val raw = ArrayList<Pair<String, MutableList<String>>>(); var cur = pageTitle to mutableListOf<String>()
            for (l in text.lines()) {
                if (l.startsWith("## ")) { if (cur.second.joinToString("").isNotBlank()) raw += cur; cur = l.substring(3).trim() to mutableListOf(l) }
                else cur.second += l
            }
            if (cur.second.joinToString("").isNotBlank()) raw += cur
            val seen = HashSet<String>()
            return raw.map { (t, ls) ->
                var id = "$file#" + slug(t); var n = 2
                while (id in seen) { id = "$file#" + slug(t) + "-$n"; n++ }
                seen += id; WikiSection(id, file, t, ls.joinToString("\n").trim())
            }
        }
    }
}
