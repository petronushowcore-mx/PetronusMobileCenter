package mcc.core.logs

import java.util.Base64

/** Upload logs to the user’s GitHub repository only when enabled. */
object GitHubLogs {
    const val BRANCH = "logs"
    const val DIR = "mcc-logs"
    const val MAX_UPLOAD_BYTES = 50 * 1024 * 1024
    const val REPO_PLACEHOLDER = "owner/repo"
    private val REPO = Regex("""^(?:https?://github\.com/|git@github\.com:)?([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\.git)?/?$""")

    fun ownerRepo(s: String?): String? = s?.trim()?.let { REPO.matchEntire(it) }?.let { "${it.groupValues[1]}/${it.groupValues[2]}" }

    /** Replaceable HTTP transport taking method, URL and optional JSON body and returning status and body. */
    fun interface Http { fun call(method: String, url: String, body: String?): Pair<Int, String> }

    /** Require gateOn, repository and token before any network call. */
    fun upload(gateOn: Boolean, repo: String?, token: String?, name: String, bytes: ByteArray, http: Http): Pair<Boolean, String> {
        if (!gateOn) return false to "Cloud upload is off. Logs are still on your phone. To upload, enable Send logs to my GitHub. You are responsible for the uploaded content."
        val r = ownerRepo(repo) ?: return false to "Set a repository (owner/repo) in Settings - Connect GitHub. Logs are still on your phone."
        if (token.isNullOrBlank()) return false to "Set a GitHub token in Settings - Connect GitHub. Logs are still on your phone."
        if (bytes.size > MAX_UPLOAD_BYTES) return false to "Logs exceed $MAX_UPLOAD_BYTES bytes and remain on your phone."
        val b = "https://api.github.com/repos/$r"
        var (st, _) = http.call("GET", "$b/git/ref/heads/$BRANCH", null)
        if (st == 404) {
            val (s1, info) = http.call("GET", b, null)
            if (s1 != 200) return false to "GitHub repository $r unavailable (code $s1)"
            val def = Regex("\"default_branch\"\\s*:\\s*\"([^\"]+)\"").find(info)?.groupValues?.get(1) ?: "main"
            val (s2, ref) = http.call("GET", "$b/git/ref/heads/$def", null)
            val sha = Regex("\"sha\"\\s*:\\s*\"([0-9a-f]+)\"").find(ref)?.groupValues?.get(1)
                ?: return false to "No default branch in GitHub repository $r (code $s2)"
            st = http.call("POST", "$b/git/refs", "{\"ref\":\"refs/heads/$BRANCH\",\"sha\":\"$sha\"}").first
            if (st !in listOf(200, 201)) return false to "GitHub could not create branch $BRANCH (code $st)"
        } else if (st != 200) return false to "GitHub branch $BRANCH in $r unavailable (code $st)"
        val c = Base64.getEncoder().encodeToString(bytes)
        val (s3, _) = http.call("PUT", "$b/contents/$DIR/$name", "{\"message\":\"mcc logs $name\",\"content\":\"$c\",\"branch\":\"$BRANCH\"}")
        return if (s3 in listOf(200, 201)) true to "Sent to $r, branch $BRANCH, $DIR/$name" else false to "GitHub error $s3. Logs remain on your phone."
    }
}
