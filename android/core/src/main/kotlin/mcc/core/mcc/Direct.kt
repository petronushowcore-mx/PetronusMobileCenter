package mcc.core.mcc

/**
 * v0.5: stack actions that work WITHOUT the app bridge (bridge missing, old, or doctor failing). Each one is a
 * fixed shell script (no user text inside, arguments are fixed whitelisted values) that calls the real MCC 3.1.6
 * entry points from ~/mcc:
 *   tool server 8765:  python ~/mcc/mcc_mcp.py --read-only   (MCC 3.1.6; read-only, no token)
 *   model 8080:        bash ~/mcc/mcc-model.sh <alias> --bg   (MCC's own start path, it stops an old one first)
 *   Whisper model:     bash ~/mcc/mcc-whisper-setup.sh --no-test  (whisper.cpp + ggml model, only ~/mcc-whisper)
 * Every script prints one line "MCC_DIRECT <code> <detail>" last, so the app can say the real reason in English.
 * The pid file is the same as the bridge's (~/mcc/state/mcc_mcp.pid), so bridge mcp-stop still works.
 */
object Direct {
    const val MARK = "MCC_DIRECT"

    val MCP_START = """
        s="${'$'}HOME/mcc/state"; f="${'$'}HOME/mcc/mcc_mcp.py"
        [ -f "${'$'}f" ] || { echo "$MARK MISSING ~/mcc/mcc_mcp.py"; exit 3; }
        command -v python >/dev/null 2>&1 || { echo "$MARK NOPYTHON python"; exit 4; }
        mkdir -p "${'$'}s"
        if [ -f "${'$'}s/mcc_mcp.pid" ]; then
          p0=${'$'}(cat "${'$'}s/mcc_mcp.pid" 2>/dev/null)
          if [ -n "${'$'}p0" ] && tr '\0' ' ' < "/proc/${'$'}p0/cmdline" 2>/dev/null | grep -q mcc_mcp.py; then echo "$MARK ALREADY ${'$'}p0"; exit 0; fi
        fi
        cd "${'$'}HOME/mcc" || exit 3
        if command -v setsid >/dev/null 2>&1; then
          setsid nohup python "${'$'}f" --read-only >> "${'$'}s/mcc_mcp.log" 2>&1 < /dev/null &
        else
          nohup python "${'$'}f" --read-only >> "${'$'}s/mcc_mcp.log" 2>&1 < /dev/null &
        fi
        p=${'$'}!; echo "${'$'}p" > "${'$'}s/mcc_mcp.pid"
        command -v termux-wake-lock >/dev/null 2>&1 && { termux-wake-lock >/dev/null 2>&1 & }
        sleep 3
        if kill -0 "${'$'}p" 2>/dev/null; then echo "$MARK STARTED ${'$'}p"; exit 0; fi
        tail -n 5 "${'$'}s/mcc_mcp.log" 2>/dev/null
        echo "$MARK EXITED ${'$'}p"; exit 5
    """.trimIndent()

    /** ${'$'}1 = alias (fast|medium) */
    val MODEL_START = """
        m="${'$'}HOME/mcc/mcc-model.sh"
        [ -f "${'$'}m" ] || { echo "$MARK MISSING ~/mcc/mcc-model.sh"; exit 3; }
        bash "${'$'}m" "${'$'}1" --bg 2>&1 | tail -n 12
        c=${'$'}{PIPESTATUS[0]:-0}
        command -v termux-wake-lock >/dev/null 2>&1 && { termux-wake-lock >/dev/null 2>&1 & }
        if [ "${'$'}c" = 0 ]; then echo "$MARK STARTED model"; exit 0; fi
        echo "$MARK FAILED ${'$'}c"; exit 6
    """.trimIndent()

    val WHISPER_INSTALL = """
        w="${'$'}HOME/mcc/mcc-whisper-setup.sh"; s="${'$'}HOME/mcc/state"
        [ -f "${'$'}w" ] || { echo "$MARK MISSING ~/mcc/mcc-whisper-setup.sh"; exit 3; }
        mkdir -p "${'$'}s"
        command -v termux-wake-lock >/dev/null 2>&1 && { termux-wake-lock >/dev/null 2>&1 & }
        bash "${'$'}w" --no-test > "${'$'}s/whisper-setup.log" 2>&1
        c=${'$'}?
        tail -n 8 "${'$'}s/whisper-setup.log"
        if [ "${'$'}c" = 0 ]; then echo "$MARK DONE whisper"; exit 0; fi
        echo "$MARK FAILED ${'$'}c"; exit 6
    """.trimIndent()

    /** how long the app keeps probing 127.0.0.1:8765 after the start script returned */
    const val MCP_PROBE_SECONDS = 20
    const val LLM_PROBE_SECONDS = 90

    data class Reply(val code: String, val detail: String, val exit: Int?, val tail: String) {
        val ok: Boolean get() = code in setOf("STARTED", "ALREADY", "DONE")
    }

    fun parse(stdout: String, stderr: String, exit: Int?): Reply {
        val lines = stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val mark = lines.lastOrNull { it.startsWith("$MARK ") }
        val parts = mark?.removePrefix("$MARK ")?.split(" ", limit = 2)
        val tail = (lines.filterNot { it.startsWith(MARK) } + stderr.lines().map { it.trim() }.filter { it.isNotEmpty() })
            .takeLast(6).joinToString("\n")
        return Reply(parts?.getOrNull(0) ?: "NOREPLY", parts?.getOrNull(1) ?: "", exit, tail)
    }

    /** the real reason in English (no dashes other than ASCII hyphen) */
    fun explain(what: String, r: Reply): String = when (r.code) {
        "STARTED" -> "$what started in Termux"
        "ALREADY" -> "$what is already running"
        "DONE" -> "$what is ready"
        "MISSING" -> "$what - file ${r.detail} missing from Termux. Follow INSTALL to install or update MCC."
        "NOPYTHON" -> "$what - Python missing from Termux. Run pkg install python in Termux."
        "EXITED" -> "$what exited immediately. See ~/mcc/state/mcc_mcp.log" + tailText(r)
        "FAILED" -> "$what exited with code ${r.detail}" + tailText(r)
        else -> "$what - unexpected response after Termux ran the command (code ${r.exit ?: "?"})" + tailText(r)
    }

    private fun tailText(r: Reply) = if (r.tail.isBlank()) "" else "\n" + r.tail.takeLast(400)

    fun mcpNoAnswer(seconds: Int) = "Server process started but 127.0.0.1:8765 did not respond within $seconds s. " +
        "See ~/mcc/state/mcc_mcp.log (run tail ~/mcc/state/mcc_mcp.log in Termux)"
    fun llmNoAnswer(seconds: Int) = "mcc-model.sh started but /health on port 8080 did not respond within $seconds s. " +
        "Large models take time to load. Try again later. See ~/mcc/state/llama.log"
}
