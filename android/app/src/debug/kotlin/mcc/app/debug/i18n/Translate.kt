package mcc.app.debug.i18n

// Synthetic translator behind TranslatorEngine. Treat results as unreviewed and require Wi-Fi for pack requests.

interface TranslatorEngine {
    fun hasModel(lang: String): Boolean
    /** Return true when the requested pack is ready. */
    fun download(lang: String): Boolean
    /** Null indicates failure. */
    fun translate(text: String, from: String, to: String): String?
}

/** Test engine uses a phrase table and in-memory packs without network access. */
class FakeTranslatorEngine(installed: Set<String> = setOf("en-GB", "en"), private val phrases: Map<Triple<String, String, String>, String> = emptyMap()) : TranslatorEngine {
    val models = installed.toMutableSet(); val downloads = mutableListOf<String>()
    override fun hasModel(lang: String) = lang in models
    override fun download(lang: String): Boolean { downloads += lang; models += lang; return true }
    override fun translate(text: String, from: String, to: String): String? = phrases[Triple(text, from, to)] ?: "[$from→$to] $text"
}

interface NetState { fun isWifi(): Boolean }

sealed class TranslateResult {
    /** Machine output always stays unreviewed. */
    data class Ok(val text: String, val from: String, val to: String, val unreviewed: Boolean = true) : TranslateResult()
    data class NeedPack(val lang: String) : TranslateResult()
    object Failed : TranslateResult()
}

enum class DownloadResult { OK, WIFI_REQUIRED, FAILED, UNSUPPORTED }

data class ChatMessage(val id: String, val author: String, val text: String, val lang: String, val isTranslation: Boolean = false, val translatedFrom: String? = null)

class TranslateController(private val engine: TranslatorEngine, private val net: NetState, val pairA: String = "en-GB", val pairB: String = "en") {
    private val VARIANTS = setOf("en", "en-GB")
    init { require(pairA in VARIANTS && pairB in VARIANTS && pairA != pairB) { "Choose two English variants" } }
    /** Pick the other member of the pair or fall back to pairA. */
    fun target(src: String): String = if (src == pairA) pairB else pairA

    fun translate(text: String, from: String, to: String): TranslateResult {
        if (from !in VARIANTS || to !in VARIANTS || from == to) return TranslateResult.Failed
        for (l in listOf(from, to)) if (!engine.hasModel(l)) return TranslateResult.NeedPack(l)
        val t = engine.translate(text, from, to) ?: return TranslateResult.Failed
        return TranslateResult.Ok(t, from, to)
    }

    /** Pack downloads require a tap and Wi-Fi. */
    fun downloadPack(lang: String): DownloadResult = when {
        lang !in VARIANTS -> DownloadResult.UNSUPPORTED
        !net.isWifi() -> DownloadResult.WIFI_REQUIRED
        engine.download(lang) -> DownloadResult.OK
        else -> DownloadResult.FAILED
    }
}

/** Bind original owner input to the language and visible question ID and digest at send time. */
class OwnInput internal constructor(val msg: ChatMessage, val uiLang: String, val qid: String?, val seenSha: String?)

/** Preserve originals. Sending a translation creates a separate labeled message. */
class ChatState(private val tc: TranslateController, val owner: String = "user") {
    private val own = mutableMapOf<String, OwnInput>()
    val msgs = mutableListOf<ChatMessage>(); var draft: String = ""; private var seq = 0
    val shown = mutableMapOf<String, TranslateResult>(); val showTranslated = mutableMapOf<String, Boolean>()
    fun type(s: String) { draft = s }
    fun receive(author: String, text: String, lang: String): ChatMessage = ChatMessage("m-${++seq}", author, text, lang).also { msgs += it }
    /** Capture the original draft with its UI language and current question. */
    fun sendOriginal(uiLang: String, shown: Question? = null): ChatMessage? {
        val t = draft.trim(); if (t.isEmpty()) return null; draft = ""
        val m = receive(owner, t, uiLang)
        val q = shown?.takeIf { it.answerable }
        own[m.id] = OwnInput(m, uiLang, q?.qid, q?.task?.sha)
        return m
    }
    /** Accept only the exact owner message still stored by sendOriginal. */
    fun ownInput(id: String): OwnInput? = own[id]?.takeIf { o -> msgs.any { it === o.msg } }
    fun translateMessage(id: String, direction: String? = null): TranslateResult {
        val m = msgs.first { it.id == id }; val to = direction ?: tc.target(m.lang)
        val r = tc.translate(m.text, m.lang, to); shown[id] = r; if (r is TranslateResult.Ok) showTranslated[id] = true; return r
    }
    fun toggle(id: String) { if (shown[id] is TranslateResult.Ok) showTranslated[id] = !(showTranslated[id] ?: false) }
    fun showsTranslation(id: String) = showTranslated[id] == true
    /** Send the translation as a new labeled message. Neither draft nor translation is an approval. */
    fun sendTranslatedDraft(from: String, to: String): ChatMessage? {
        val src = draft.trim(); if (src.isEmpty()) return null
        val t = tc.translate(src, from, to) as? TranslateResult.Ok ?: return null
        draft = ""; receive(owner, src, from)
        return ChatMessage("m-${++seq}", owner, t.text, t.to, isTranslation = true, translatedFrom = src).also { msgs += it }
    }
}
