package mcc.core.v080

/** Explain an unavailable local Ollama service without exposing the raw socket error. */
object OllamaExplain {
    const val NOT_RUNNING = "Ollama is offline on this phone, so its model list is unavailable. " +
        "Ollama is optional. Your own GGUF models and the built-in models work without it. " +
        "To use Ollama, open Termux, run ollama serve and tap the button again."
    const val TIMEOUT = "Ollama took too long to respond. It may still be starting. Wait a moment and tap the button again."
    const val BAD_REPLY = "Unexpected Ollama response. Check that Ollama is running at 127.0.0.1:11434."

    fun explain(e: Throwable): String {
        val name = e.javaClass.simpleName
        val msg = e.message.orEmpty()
        return when {
            name == "SocketTimeoutException" -> TIMEOUT
            name == "ConnectException" || name == "NoRouteToHostException" ||
                "ECONNREFUSED" in msg || "Failed to connect" in msg || "Connection refused" in msg -> NOT_RUNNING
            else -> BAD_REPLY
        }
    }
}
