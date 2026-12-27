package mcc.core.mcc

/**
 * Strict yes/no parser matching MCC 3.1.5 mcc_voice.parse_confirm_answer.
 * After removing <think>...</think> and surrounding whitespace the WHOLE rest must be exactly one JSON object with
 * exactly one key "answer" whose value is the string "yes", "no" or "unclear". Text around it, extra keys, duplicate
 * keys, a non-string value, a list, code fences: UNCLEAR, never YES. The app never turns UNCLEAR into a yes.
 */
enum class ConfirmAnswer(val raw: String) {
    YES("yes"), NO("no"), UNCLEAR("unclear");

    companion object {
        private val THINK = Regex("<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

        fun parse(content: String?): ConfirmAnswer {
            if (content == null) return UNCLEAR
            val t = THINK.replace(content, "").trim()
            if (!(t.startsWith("{") && t.endsWith("}"))) return UNCLEAR
            val v = OneKeyObject(t).answer() ?: return UNCLEAR
            return entries.firstOrNull { it.raw == v } ?: UNCLEAR
        }
    }
}

/** Grammar: { ws STRING ws : ws STRING ws } and nothing else; key must decode to "answer". */
private class OneKeyObject(private val s: String) {
    private var i = 0

    fun answer(): String? = try {
        expect('{'); ws()
        val key = string(); ws(); expect(':'); ws()
        val value = string(); ws(); expect('}')
        if (i != s.length || key != "answer") null else value
    } catch (_: IllegalStateException) { null }

    private fun ws() { while (i < s.length && s[i] in " \t\n\r") i++ }
    private fun expect(c: Char) { check(i < s.length && s[i] == c); i++ }

    private fun string(): String {
        expect('"')
        val b = StringBuilder()
        while (true) {
            check(i < s.length)
            val c = s[i++]
            when {
                c == '"' -> return b.toString()
                c < ' ' -> error("control char")
                c == '\\' -> {
                    check(i < s.length)
                    when (val e = s[i++]) {
                        '"', '\\', '/' -> b.append(e)
                        'b' -> b.append('\b')
                        'f' -> b.append('\u000c')
                        'n' -> b.append('\n')
                        'r' -> b.append('\r')
                        't' -> b.append('\t')
                        'u' -> {
                            check(i + 4 <= s.length)
                            val h = s.substring(i, i + 4)
                            check(h.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' })
                            b.append(h.toInt(16).toChar()); i += 4
                        }
                        else -> error("bad escape")
                    }
                }
                else -> b.append(c)
            }
        }
    }
}
