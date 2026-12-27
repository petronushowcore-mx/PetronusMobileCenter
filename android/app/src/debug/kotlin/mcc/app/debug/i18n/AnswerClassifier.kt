package mcc.app.debug.i18n

import mcc.core.accept.UiConsent

// Filter canonical UiConsent words by language. Require recognition confidence for spoken replies.

enum class YesNo { YES, NO, ASK }

object AnswerClassifier {
    /** Languages that support chat and voice answers. */
    val VOICE_CHAT_LANGS: Set<String> = setOf("en")

    fun enabled(uiLang: String): Boolean = uiLang in VOICE_CHAT_LANGS

    /** Only English words using lowercase ASCII letters qualify. */
    fun langOf(word: String): String? = when {
        word.isEmpty() -> null
        word.all { it in 'a'..'z' } -> "en"
        else -> null
    }

    /** Keep the canonical order when filtering words. */
    fun yes(lang: String): List<String> = UiConsent.YES.filter { langOf(it) == lang }
    fun no(lang: String): List<String> = UiConsent.NO.filter { langOf(it) == lang }

    /** Check keyboard answers against the interface language and canonical list. */
    fun classifyChat(text: String, uiLang: String): YesNo = classify(text, uiLang, null)

    /** Ask again when speech confidence is missing or too low. */
    fun classifyVoice(text: String, uiLang: String, confidence: Float?): YesNo =
        if (confidence == null) YesNo.ASK else classify(text, uiLang, confidence)

    private fun classify(text: String, uiLang: String, confidence: Float?): YesNo {
        // An unsupported language has no accepted words.
        val k = UiConsent.classify(text, confidence)
        val n = UiConsent.normalize(text)
        return when {
            k == UiConsent.Kind.YES && n in yes(uiLang) -> YesNo.YES
            k == UiConsent.Kind.NO && n in no(uiLang) -> YesNo.NO
            else -> YesNo.ASK
        }
    }
}
