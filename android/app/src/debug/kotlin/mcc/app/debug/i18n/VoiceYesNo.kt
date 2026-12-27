package mcc.app.debug.i18n

import mcc.core.accept.UiYes
import java.time.Instant

// Debug microphone actions run only on a tap. Answers go to the sink and dictation only updates the draft.

/** Recognition confidence ranges from zero to one and may be absent. */
data class Heard(val text: String, val confidence: Float?)

interface SpeechToText {
    /** Listen once with the selected locale. Null means no phrase was heard. */
    fun listenOnce(locale: String): Heard?
}

class FakeSpeechToText(var next: Heard? = null) : SpeechToText {
    constructor(text: String, confidence: Float? = 0.95f) : this(Heard(text, confidence))
    val calls = mutableListOf<String>()
    fun say(text: String?, confidence: Float? = 0.95f) { next = text?.let { Heard(it, confidence) } }
    override fun listenOnce(locale: String): Heard? { calls += locale; return next }
}

enum class VoiceResult { ANSWERED_YES, ANSWERED_NO, ASK_AGAIN, NOT_HEARD, NO_QUESTION, STALE, UNAVAILABLE }

/** Keep spoken approvals out of the capture log. */
class CaptureLog { val lines = mutableListOf<String>() }

class VoiceYesNo(private val desk: QuestionDesk, private val stt: SpeechToText) {
    /** Enable English spoken replies only. */
    fun available(uiLang: String): Boolean = AnswerClassifier.enabled(uiLang)

    fun onMicPressed(qid: String, uiLang: String, now: Instant): VoiceResult {
        if (!available(uiLang)) return VoiceResult.UNAVAILABLE
        val q = desk.get(qid)
        if (q == null || !q.answerable) return VoiceResult.NO_QUESTION
        val seenSha = q.task.sha
        val h = stt.listenOnce(uiLang) ?: return VoiceResult.NOT_HEARD
        return when (AnswerClassifier.classifyVoice(h.text, uiLang, h.confidence)) {
            YesNo.YES -> if (desk.yes(qid, seenSha, now, UiYes.Source.CHAT_UI, UiYes.Input.VOICE, h.text) == Answer.ACCEPTED) VoiceResult.ANSWERED_YES else VoiceResult.STALE
            YesNo.NO -> if (desk.no(qid, seenSha, now, UiYes.Source.CHAT_UI, UiYes.Input.VOICE, h.text) == Answer.ACCEPTED) VoiceResult.ANSWERED_NO else VoiceResult.STALE
            YesNo.ASK -> VoiceResult.ASK_AGAIN
        }
    }
}

enum class DictationResult { INSERTED, NOT_HEARD, UNAVAILABLE }

class Dictation(private val stt: SpeechToText, private val chat: ChatState) {
    companion object { val LANGS = setOf("en") }
    fun available(lang: String) = lang in LANGS
    /** Append dictation to the draft without sending it. */
    fun onMicPressed(lang: String): DictationResult {
        if (!available(lang)) return DictationResult.UNAVAILABLE
        val t = stt.listenOnce(lang)?.text?.trim()?.takeIf { it.isNotEmpty() } ?: return DictationResult.NOT_HEARD
        chat.type(if (chat.draft.isBlank()) t else chat.draft.trimEnd() + " " + t)
        return DictationResult.INSERTED
    }
}
