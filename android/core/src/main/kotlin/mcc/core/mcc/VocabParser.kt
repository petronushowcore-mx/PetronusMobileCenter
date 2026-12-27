package mcc.core.mcc

data class VocabEntry(val term: String, val aliases: List<String>, val meta: String?)
data class VocabSection(val title: String, val entries: List<VocabEntry>)

/** Parses the human output of `mcc-capture.sh --vocab` (3.1.4+): "file.tsv: N" headers and "  Term: a, b  [meta]" rows. */
object VocabParser {
    private val row = Regex("^\\s{2,}(.+?):\\s*(.*?)(?:\\s{2,}\\[(.*)])?\\s*$")

    fun parse(lines: List<String>): List<VocabSection> {
        val out = mutableListOf<VocabSection>()
        var title = "vocabulary"
        var cur = mutableListOf<VocabEntry>()
        fun flush() { if (cur.isNotEmpty()) out += VocabSection(title, cur); cur = mutableListOf() }
        for (l in lines) {
            val m = row.find(l)
            if (m != null && l.startsWith("  ")) {
                val aliases = m.groupValues[2].split(",").map { it.trim() }.filter { it.isNotEmpty() }
                cur += VocabEntry(m.groupValues[1].trim(), aliases, m.groupValues[3].ifBlank { null })
            } else if (l.isNotBlank() && !l.startsWith("vocabulary:")) {
                flush(); title = l.trim().removeSuffix(":")
            }
        }
        flush()
        return out
    }
}
