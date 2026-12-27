package mcc.core.mcc

/**
 * Check and set up components that the phone controls. For components installed from a computer report whether
 * versions meet requirements.
 */
object RaiseAll {
    const val TITLE = "Start all results"

    /** one line of the summary; [failed] = something stays undone */
    data class Line(val text: String, val failed: Boolean = false)

    enum class Step { INSTALL, UPDATE, NONE, UNKNOWN }

    /** what MccClient.parseResult answers when Termux has no bridge file (the check itself runs through the bridge) */
    const val NO_BRIDGE = "Bridge not installed"

    /** the bridge: the APK carries [MccClient.BUNDLED_BRIDGE]. [report] null = the check did not answer, and its
     *  [error] then tells a missing or old bridge (installed from the APK) from a check that failed for another reason */
    fun bridgeStep(report: DoctorReport?, error: String? = null): Step = when {
        report == null -> when {
            error?.startsWith(NO_BRIDGE) == true -> Step.INSTALL
            error?.startsWith(Wording.BRIDGE_OLD) == true -> Step.UPDATE
            else -> Step.UNKNOWN
        }
        report.bridgeVersion.isNullOrBlank() -> Step.INSTALL
        MccClient.bridgeOutdated(report.bridgeVersion) -> Step.UPDATE
        else -> Step.NONE
    }

    /** Whisper for the whisper path: whisper-cli and the model; unknown when the check does not say */
    fun whisperStep(report: DoctorReport?): Step = when {
        report?.whisper == null -> Step.UNKNOWN
        report.whisper.bin && report.whisper.model -> Step.NONE
        else -> Step.INSTALL
    }

    /** Keep the first non-empty line of a reason or error. This gives each component
     *  one line in the summary even if the diagnostic includes additional detail. */
    private fun first(s: String?): String? = s?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }

    fun bridgeLine(step: Step, before: String?, error: String? = null, why: String? = null): Line = when {
        step == Step.UNKNOWN -> Line("Bridge unchecked" + (first(why)?.let { " - $it" } ?: ""), failed = true)
        error != null -> Line("Bridge failed - " + (first(error) ?: "error"), failed = true)
        step == Step.INSTALL -> Line("Bridge ${MccClient.BUNDLED_BRIDGE} installed")
        step == Step.UPDATE -> Line("Bridge updated " + (before?.let { "$it → " } ?: "to ") + MccClient.BUNDLED_BRIDGE)
        else -> Line("Bridge ready ($before)")
    }

    fun mccLine(report: DoctorReport?): Line = when {
        report?.mccRelease == null -> Line("Cannot read the MCC version in Termux", failed = true)
        report.releaseOk == false -> Line("MCC in Termux · ${report.mccRelease}, minimum ${report.minRelease ?: "?"} - " +
            "Use the package from the computer to update MCC", failed = true)
        else -> Line("MCC in Termux ready (${report.mccRelease})")
    }

    fun whisperLine(step: Step, error: String? = null, why: String? = null): Line = when {
        step == Step.UNKNOWN -> Line("Whisper unchecked" + (first(why)?.let { " - $it" } ?: ""), failed = true)
        error != null -> Line("Whisper failed - " + (first(error) ?: "error"), failed = true)
        step == Step.INSTALL -> Line("Whisper installed")
        else -> Line("Whisper ready")
    }

    /** Check vocabulary support before installing the English pack. Older servers may omit the selection source. */
    fun langsStep(packs: mcc.core.exec.LangPacks?): Step {
        if (packs == null) return Step.UNKNOWN
        val chosen = packs.chosen ?: return Step.UNKNOWN
        if (langsToEnable(packs).isEmpty()) return Step.UNKNOWN
        if (chosen) return Step.NONE
        return if (langsToEnable(packs).toSet() == packs.active.toSet()) Step.NONE else Step.INSTALL
    }

    /** Available English vocabulary pack. */
    fun langsToEnable(packs: mcc.core.exec.LangPacks): List<String> =
        mcc.core.vocab.LangCanon.ordered(packs.packs.filter { it.ok }.map { it.lang })

    fun langsLine(step: Step, active: List<String> = emptyList(), error: String? = null, why: String? = null): Line = when {
        step == Step.UNKNOWN -> Line("Vocabulary languages unchecked" + (first(why)?.let { " - $it" } ?: ""), failed = true)
        error != null -> Line("Vocabulary languages failed - " + (first(error) ?: "error"), failed = true)
        step == Step.INSTALL -> Line("Enabled vocabulary languages · " + active.joinToString(", "))
        else -> Line("Vocabulary languages ready (" + active.joinToString(", ").ifBlank { "-" } + ")")
    }

    /** 0.8.22: the check runs again at the end, so what was installed shows as installed in the settings too */
    fun doctorLine(report: DoctorReport?, error: String?): Line = when {
        report == null -> Line("Post-install checks failed" + (first(error)?.let { " - $it" } ?: ""), failed = true)
        else -> Line("Post-install checks passed")
    }

    fun summary(lines: List<Line>): String = (listOf(TITLE) + lines.map { it.text }).joinToString("\n")
    fun failed(lines: List<Line>): Boolean = lines.any { it.failed }
}
