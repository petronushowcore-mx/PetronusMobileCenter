package mcc.core.ideas

/**
 * The idea-processing API blocks network access and external tools. The host app retains its internet
 * permission and remains part of the trusted computing base. This API limits calls made through it,
 * without isolating the host process.
 */
object IdeasModelBoundary {
    const val REFUSE_EGRESS = "Network access and external tools are disabled for ideas."

    /** Any ideas-local LLM / classifier step must call this before I/O that could leave the phone. */
    fun refuseEgress(target: String): Nothing =
        throw SecurityException("$REFUSE_EGRESS ($target).")

    fun allowsNetwork(): Boolean = false
    fun allowsTermux(): Boolean = false
    fun allowsBridge(): Boolean = false
    fun allowsDownloadExport(): Boolean = false
}
