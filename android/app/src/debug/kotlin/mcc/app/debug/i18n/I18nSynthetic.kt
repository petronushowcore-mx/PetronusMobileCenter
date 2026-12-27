package mcc.app.debug.i18n

import java.time.Instant

// Synthetic fixtures with no live tasks, chats or app_action writes.
object I18nSynthetic {
    val NOW: Instant = Instant.parse("2026-11-06T12:00:00Z")
    val TASKS = listOf(
        TaskRev("SYN-1", "sha-syn-1", "Synthetic task: tidy old drafts"),
        TaskRev("SYN-2", "sha-syn-2", "Synthetic task: weekly summary", setOf("SYN-1")),
        TaskRev("SYN-3", "sha-syn-3", "Synthetic task: rename labels"),
    )
    val CHAT = listOf(Triple("Sam", "Can you organize the notes?", "en"), Triple("Mila", "Can I see the colour samples?", "en-GB"))
    val PHRASES = mapOf(Triple("Can you organize the notes?", "en", "en-GB") to "[machine translation] Can you organise the notes?",
        Triple("Can I see the colour samples?", "en-GB", "en") to "[machine translation] Can I see the color samples?")

    /** Initial state includes one open, one postponed and one stale question. */
    class Mock {
        val sink = RecordingApprovalSink(); val journal = QuestionJournal(); val desk = QuestionDesk(sink, journal)
        val chat = ChatState(TranslateController(FakeTranslatorEngine(phrases = PHRASES), object : NetState { override fun isWifi() = false }))
        val stt = FakeSpeechToText(); val capture = CaptureLog(); val voice = VoiceYesNo(desk, stt); val dictation = Dictation(stt, chat)
        init {
            CHAT.forEach { (a, t, l) -> chat.receive(a, t, l) }
            desk.ask(TASKS[0], NOW)
            desk.ask(TASKS[2], NOW).let { desk.postpone(it.qid, it.task.sha, PostponeOption.Default, NOW) }
            desk.ask(TASKS[1].copy(sha = "sha-syn-2-old"), NOW); desk.revise(TASKS[1], NOW)
        }
    }
}

/** Intent keys for preview sections. */
enum class I18nSection(val key: String) { HOME("home"), CHAT("chat"), JOURNAL("journal"), SETTINGS("settings"), GLYPHS("glyphs");
    companion object { fun of(k: String?) = entries.firstOrNull { it.key == k } ?: HOME } }
