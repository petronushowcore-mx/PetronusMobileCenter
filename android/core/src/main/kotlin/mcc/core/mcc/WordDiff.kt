package mcc.core.mcc

/** Suggest one-to-one word corrections. Each vocabulary addition requires an explicit user action. */
object WordDiff {
    private val SPLIT = Regex("[\\s,.;:!?“”\"()]+")

    fun words(s: String) = s.split(SPLIT).filter { it.isNotEmpty() }

    fun replacements(old: String, new: String, max: Int = 5): List<Pair<String, String>> {
        val a = words(old); val b = words(new)
        // longest common subsequence on lowercase words, then pair up 1:1 replaced runs
        val n = a.size; val m = b.size
        val dp = Array(n + 1) { IntArray(m + 1) }
        for (i in n - 1 downTo 0) for (j in m - 1 downTo 0)
            dp[i][j] = if (a[i].equals(b[j], true)) dp[i + 1][j + 1] + 1 else maxOf(dp[i + 1][j], dp[i][j + 1])
        val out = mutableListOf<Pair<String, String>>()
        var i = 0; var j = 0
        val ra = mutableListOf<String>(); val rb = mutableListOf<String>()
        fun flush() {
            if (ra.size == rb.size) ra.indices.forEach { k -> out += ra[k] to rb[k] }
            else if (ra.isNotEmpty() && rb.isNotEmpty()) out += ra.joinToString(" ") to rb.joinToString(" ")
            ra.clear(); rb.clear()
        }
        while (i < n || j < m) {
            when {
                i < n && j < m && a[i].equals(b[j], true) -> { flush(); i++; j++ }
                j < m && (i == n || dp[i][j + 1] >= dp[i + 1][j]) -> rb += b[j++]
                else -> ra += a[i++]
            }
        }
        flush()
        return out.filter { (h, c) -> h.isNotBlank() && c.isNotBlank() && !h.equals(c, true) && '=' !in h && '=' !in c &&
            h.length <= 80 && c.length <= 80 }.distinct().take(max)
    }
}
