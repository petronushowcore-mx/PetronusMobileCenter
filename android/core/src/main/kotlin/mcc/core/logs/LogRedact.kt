package mcc.core.logs

/**
 * Before sending logs, redact tokens, passwords, API keys, secret fields and sensitive file paths using the
 * service patterns.
 */
object LogRedact {
    private val PATTERNS: List<Pair<Regex, String>> = listOf(
        Regex("""\b(gh[pousr]_[A-Za-z0-9]{8,}|github_pat_[A-Za-z0-9_]{8,})""") to "[hidden:github]",
        Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]{6,}""") to "Bearer [hidden]",
        Regex("""(?i)(authorization\s*[:=]\s*)\S.*""") to "$1[hidden]",
        Regex("""\b(sk|xai|pk|rk)-[A-Za-z0-9_-]{8,}""") to "[hidden:key]",
        Regex("""\bAIza[0-9A-Za-z_-]{20,}""") to "[hidden:key]",
        Regex("""(?i)\b(api[_-]?key|apikey|access[_-]?token|token|password|passwd|secret|client[_-]?secret)("?\s*[:=]\s*"?)[^\s",;&]+""") to "$1$2[redacted]",
        Regex("""(\S*/)?(\.secrets\S*|gh_token|mcc/token)\b""") to "[hidden:path]",
    )

    fun line(s: String): String = PATTERNS.fold(s) { acc, (rx, rep) -> rx.replace(acc, rep) }
    /** Remove exact user tokens even if no pattern matches. */
    fun text(s: String, own: List<String> = emptyList()): String =
        own.filter { it.length >= 6 }.fold(s) { acc, t -> acc.replace(t, "[hidden:own token]") }.lineSequence().joinToString("\n") { line(it) }
}
