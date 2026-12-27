package mcc.app.debug.i18n

// English-only interface for the debug preview.

enum class UiLang(val code: String, val resDir: String) {
    EN("en", "values");

    companion object {
        val CODES: List<String> get() = entries.map { it.code }
        fun byCode(code: String?): UiLang? = entries.firstOrNull { it.code == code }
        @Suppress("UNUSED_PARAMETER")
        fun fromSystem(language: String?, script: String? = null, region: String? = null): UiLang = EN
    }
}

/** A null preference uses the supported system default. */
data class UiLangSetting(val chosen: UiLang? = null) {
    fun effective(language: String?, script: String? = null, region: String? = null): UiLang = chosen ?: UiLang.fromSystem(language, script, region)
}
