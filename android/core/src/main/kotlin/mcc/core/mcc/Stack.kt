package mcc.core.mcc

/** v0.4: one service as the bridge measured it (8080 GET /health, 8765 POST /mcp ping). */
enum class SvcState(val raw: String) {
    UP("up"), BUSY("busy"), TOKEN("token"), OTHER("other"), DOWN("down"), UNKNOWN("?");

    val running: Boolean get() = this == UP || this == TOKEN

    companion object { fun parse(s: String?) = entries.firstOrNull { it.raw == s } ?: UNKNOWN }
}

/** bridge 0.4 `stack-status`: model 8080 and the optional tool server 8765 (mcc_mcp.py). */
data class StackStatus(val llm: SvcState, val mcp: SvcState, val mcpByApp: Boolean, val mcpMode: String?)

/** reply of stack-status / model-start / model-stop / mcp-start / mcp-stop / stack-up */
data class StackReply(
    val ok: Boolean,
    val cmd: String?,
    val error: String?,
    val stack: StackStatus?,
    val started: Boolean = false,
    val already: Boolean = false,
    val stopped: Boolean = false,
    val said: String? = null,
    /** model-start / mcp-start: the real health answered before the bridge returned */
    val healthy: Boolean? = null,
    val steps: Map<String, StackReply> = emptyMap(),
)

/** MCC 3.1.6 stage marker (MCC_CAPTURE_STAGE_FILE) as read by bridge `stage` */
data class CaptureStage(val stage: String, val ts: Double?, val id: String?, val pid: Int?)

/** English words for the stack and the stage progress (one place, so the screens and tests agree). */
object StackWords {
    const val LLM_TITLE = "Model (llama-server 8080)"
    const val MCP_TITLE = "Chat tool server (8765)"
    const val MCP_EXPLAIN = "Only needed when a chat model in the llama-server web interface or another client needs tools " +
        "to read MCC recordings. Voice, tasks and ideas work without it. Start it manually. " +
        "It is read-only, needs no token and listens only on 127.0.0.1."
    const val UP_ALL = "Start all"
    // Check and configure available components, then report results.
    const val UP_ALL_HINT = "Check all components. Install or update the bundled bridge, install Whisper if needed " +
        "(up to 30 minutes), check MCC in Termux (use the computer package for updates) and start the model using " +
        "mcc-model.sh if port 8080 is unresponsive. Server 8765 starts only if selected. Each component gets a status report. " +
        "Runs only when you tap the button."
    const val WITH_MCP = "Include tool server 8765"

    fun llm(s: SvcState?): String = when (s) {
        SvcState.UP -> "running"
        SvcState.BUSY -> "loading or busy (port open, no response from /health)"
        SvcState.DOWN -> "off"
        else -> "?"
    }

    fun mcp(s: SvcState?, byApp: Boolean = false): String = when (s) {
        SvcState.UP -> "on" + if (byApp) " (started by the app, read-only)" else ""
        SvcState.TOKEN -> "on, token required (started outside the app)"
        SvcState.OTHER -> "port in use by another application"
        SvcState.DOWN -> "off"
        else -> "?"
    }

    /** one English line for the result of a stack command (Home / Settings show it under the buttons) */
    fun summary(r: StackReply): String {
        fun model(x: StackReply): String = when {
            !x.ok -> "Model failed to start. " + (x.error ?: "error")
            x.already -> "Model was already running"
            x.healthy == false -> "Model starting. No reply from /health yet. Large models can take a minute to load."
            else -> "Model started"
        }
        fun mcpUp(x: StackReply): String = when {
            !x.ok -> "Server 8765 failed to start. " + (x.error ?: "error") +
                (x.said?.takeIf { it.isNotBlank() && x.error?.contains(it.trim().lines().last()) != true }?.let { "\nLog · " + it.trim().takeLast(300) } ?: "")
            x.already -> "Server 8765 was already running"
            else -> "Server 8765 started (read-only)"
        }
        return when (r.cmd) {
            "model-start" -> model(r)
            "mcp-start" -> mcpUp(r)
            "model-stop" -> if (r.ok) "Model stopped" else "Model failed to stop. " + (r.error ?: "error")
            "mcp-stop" -> when {
                !r.ok -> "Server 8765 failed to stop. " + (r.error ?: "error")
                r.already && !r.stopped -> "Server 8765 was already off"
                else -> "Server 8765 stopped"
            }
            "stack-up" -> if (r.steps.isEmpty()) "Failed. " + (r.error ?: "bridge error")
                else listOfNotNull(r.steps["model"]?.let(::model), r.steps["mcp"]?.let(::mcpUp)).joinToString(". ")
            else -> if (r.ok) "Done" else "Failed. " + (r.error ?: "bridge error")
        }
    }

    /** null = no marker / unknown stage: the screen keeps its own text */
    fun stage(code: String?): String? = when (code) {
        "recognizing" -> "Recognizing speech"
        "classifying" -> "Analyzing meaning"
        "saving" -> "Saving"
        "done" -> "Done"
        "failed" -> "Failed"
        else -> null
    }
}
