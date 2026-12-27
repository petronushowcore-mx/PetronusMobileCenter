package mcc.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import mcc.core.mcc.SvcState
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

/**
 * Read-only localhost probes (127.0.0.1 only), the same checks as bridge 0.4 stack-status:
 * 8080 GET /health; 8765 POST /mcp {"method":"ping"} (a JSON-RPC ping changes nothing on the server).
 * No token is ever sent: 401/403 only means "runs, protected by the user's own token".
 */
object StatusProbe {
    suspend fun llmUp(): Boolean = llm() == SvcState.UP

    suspend fun llm(): SvcState = withContext(Dispatchers.IO) {
        val code = http("http://127.0.0.1:8080/health", null).first
        when {
            code == 200 -> SvcState.UP
            code != null || portOpen(8080) -> SvcState.BUSY
            else -> SvcState.DOWN
        }
    }

    suspend fun mcp(): SvcState = withContext(Dispatchers.IO) {
        val (code, body) = http("http://127.0.0.1:8765/mcp", """{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        when {
            code == 200 && body.contains("\"result\"") -> SvcState.UP
            code == 401 || code == 403 -> SvcState.TOKEN
            code != null || portOpen(8765) -> SvcState.OTHER
            else -> SvcState.DOWN
        }
    }

    private fun portOpen(port: Int): Boolean =
        try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 1000); true } } catch (_: Exception) { false }

    private fun http(url: String, json: String?): Pair<Int?, String> = try {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 1500; c.readTimeout = 2500
        try {
            if (json != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.setRequestProperty("Accept", "application/json, text/event-stream")
                c.outputStream.use { it.write(json.toByteArray()) }
            } else c.requestMethod = "GET"
            val code = c.responseCode
            val body = if (code in 200..299) c.inputStream.use { it.readNBytes(4000).decodeToString() } else ""
            code to body
        } finally { c.disconnect() }
    } catch (_: Exception) { null to "" }
}
