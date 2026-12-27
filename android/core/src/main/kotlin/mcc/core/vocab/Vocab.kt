package mcc.core.vocab

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import mcc.core.mcc.BridgeParseException
import mcc.core.mcc.BridgeParser
import mcc.core.mcc.InvalidCommandArgument
import mcc.core.mcc.MccClient
import mcc.core.mcc.MccCommand
import mcc.core.mcc.MccResult

/** Mirror MCC 3.1.5 vocabulary rules on the phone. The service validates the input again. */
object VocabRules {
    val SECTIONS = listOf("bots", "products", "people", "projects", "misc", "terms")
    val SECTION_RU = mapOf("bots" to "bots", "products" to "products", "people" to "people", "projects" to "projects", "misc" to "other", "terms" to "terms")
    const val TERM_MAX = 60
    const val ALIASES_MAX = 30
    private val BAD = Regex("[\\t\\n\\r,=\\u0000]")

    fun section(s: String) { if (s !in SECTIONS) throw InvalidCommandArgument("section (${SECTIONS.joinToString()})") }
    fun term(t: String) {
        val w = t.trim()
        if (w.isEmpty() || w.length > TERM_MAX || BAD.containsMatchIn(w)) throw InvalidCommandArgument("invalid word “$t”")
    }
    /** null when the term is fine, else the English reason */
    fun problem(t: String): String? = try { term(t); null } catch (e: InvalidCommandArgument) { e.message }

    /** "a, ~b ,a" -> [a, ~b] (dedup by [norm], the term itself dropped) */
    fun aliases(text: String, term: String): List<String> {
        val out = mutableListOf<String>()
        for (raw in text.split(',', '\n')) {
            val a = raw.trim()
            if (a.isEmpty() || a == "~") continue
            val k = norm(a.removePrefix("~"))
            if (k == norm(term) || out.any { norm(it.removePrefix("~")) == k }) continue
            out += a
        }
        return out
    }

    /** Fold case and collapse runs of hyphens, underscores and spaces. */
    fun norm(s: String): String =
        s.lowercase().replace(Regex("[-_\u2010]+"), " ").split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
}

data class VocabTerm(
    val section: String,
    val term: String,
    val aliases: List<String>,
    val origin: String? = null,
    val uses: Int = 0,
    val lastSeen: String? = null,
) {
    val key: String get() = "$section/${VocabRules.norm(term)}"
}

object VocabJson {
    fun list(stdout: String): List<VocabTerm> = entries(stdout)
    fun search(stdout: String): List<VocabTerm> = entries(stdout)
    fun edit(stdout: String): VocabTerm {
        val o = BridgeParser.parseObject(stdout)
        if (!BridgeParser.ok(o)) throw BridgeParseException(BridgeParser.error(o) ?: "bridge vocabulary error")
        return term(o["entry"] as? JsonObject ?: throw BridgeParseException("missing entry"))
    }

    private fun entries(stdout: String): List<VocabTerm> {
        val o = BridgeParser.parseObject(stdout)
        if (!BridgeParser.ok(o)) throw BridgeParseException(BridgeParser.error(o) ?: "bridge vocabulary error")
        return (o["entries"] as? JsonArray ?: JsonArray(emptyList())).mapNotNull { (it as? JsonObject)?.let(::term) }
    }

    private fun s(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun term(o: JsonObject) = VocabTerm(
        section = s(o, "section") ?: "misc",
        term = s(o, "term") ?: throw BridgeParseException("missing term"),
        aliases = (o["aliases"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content } ?: emptyList(),
        origin = s(o, "origin"),
        uses = (o["uses"] as? JsonPrimitive)?.intOrNull ?: 0,
        lastSeen = s(o, "last_seen"),
    )
}

/**
 * Local search, same idea as MCC's Index: exact / substring on the normalized key, then a difflib-like
 * similarity ratio (Ratcliff-Obershelp) >= [CUTOFF] (MCC uses 0.72). MCC's own search runs in the bridge
 * (`vocab-search`); this one filters the list instantly while typing.
 */
object VocabSearch {
    const val CUTOFF = 0.72

    fun filter(all: List<VocabTerm>, q: String): List<VocabTerm> {
        val n = VocabRules.norm(q)
        if (n.isEmpty()) return all
        return all.mapNotNull { e ->
            val keys = (listOf(e.term) + e.aliases.map { it.removePrefix("~") }).map(VocabRules::norm)
            val score = keys.maxOf { k -> if (k == n) 2.0 else if (n in k) 1.5 else ratio(n, k) }
            if (score >= CUTOFF) e to score else null
        }.sortedByDescending { it.second }.map { it.first }
    }

    /** difflib.SequenceMatcher(None, a, b).ratio() without the junk heuristic: 2*M/T */
    fun ratio(a: String, b: String): Double {
        if (a.isEmpty() && b.isEmpty()) return 1.0
        return 2.0 * matches(a, b) / (a.length + b.length)
    }

    private fun matches(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var bi = 0; var bj = 0; var best = 0
        val dp = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 1..a.length) for (j in 1..b.length) if (a[i - 1] == b[j - 1]) {
            dp[i][j] = dp[i - 1][j - 1] + 1
            if (dp[i][j] > best) { best = dp[i][j]; bi = i - best; bj = j - best }
        }
        if (best == 0) return 0
        return best + matches(a.substring(0, bi), b.substring(0, bj)) +
            matches(a.substring(bi + best), b.substring(bj + best))
    }
}

/** One MCC CLI step of a vocab edit (fallback path when the bridge has no `vocab-edit`). */
sealed class VocabStep {
    abstract fun command(): MccCommand
    data class Add(val section: String, val term: String, val heard: String? = null) : VocabStep() {
        override fun command() = MccCommand.VocabAddIn(section, term, heard)
    }
    data class Del(val word: String) : VocabStep() {
        override fun command() = MccCommand.VocabDel(word.removePrefix("~"))
    }
}

data class VocabPlan(val steps: List<VocabStep>, val note: String?)

/**
 * Edit = add the new entry first, then move the old one to MCC's trash (--vocab-del). When the new term has the
 * same name (MCC keys a term by norm(term), so the add would land on the old line) or only the section changes,
 * the order must be del-then-add; its rollback re-adds the old entry. On a failed step every step that already
 * ran is undone in reverse order (an Add by --vocab-del, a Del by re-adding what it removed).
 */
object VocabPlanner {
    fun plan(old: VocabTerm, new: VocabTerm): VocabPlan {
        VocabRules.term(new.term); VocabRules.section(new.section)
        val sameName = VocabRules.norm(old.term) == VocabRules.norm(new.term)
        val bare = { a: String -> VocabRules.norm(a.removePrefix("~")) }
        val note = if (new.aliases.any { !it.startsWith("~") }) "the service CLI records all variants as mishearings (~)" else null
        if (sameName && old.term == new.term && old.section == new.section) {
            val oldKeys = old.aliases.map(bare).toSet(); val newKeys = new.aliases.map(bare).toSet()
            val adds = new.aliases.filter { bare(it) !in oldKeys }.map { VocabStep.Add(new.section, new.term, it) }
            val dels = old.aliases.filter { bare(it) !in newKeys }.map { VocabStep.Del(it) }
            return VocabPlan(adds + dels, note)
        }
        val addNew = addAll(new)
        return if (sameName) VocabPlan(listOf(VocabStep.Del(old.term)) + addNew, note)
        else VocabPlan(addNew + VocabStep.Del(old.term), note)
    }

    fun addAll(t: VocabTerm): List<VocabStep> =
        if (t.aliases.isEmpty()) listOf(VocabStep.Add(t.section, t.term))
        else t.aliases.map { VocabStep.Add(t.section, t.term, it) }

    /** undo of the steps that ran, newest first. [old] is what a Del of the whole old term removed. */
    fun rollback(done: List<VocabStep>, old: VocabTerm): List<VocabStep> {
        val out = mutableListOf<VocabStep>()
        val addedTerms = mutableSetOf<String>()
        val oldKey = VocabRules.norm(old.term)
        val oldGone = done.any { it is VocabStep.Del && VocabRules.norm(it.word.removePrefix("~")) == oldKey }
        for (s in done.reversed()) when (s) {
            // a fresh term (new name, or the old line already in trash) goes as a whole; an alias added to the
            // still-existing old term goes alone
            is VocabStep.Add -> if (s.heard == null || oldGone || VocabRules.norm(s.term) != oldKey) {
                // the whole new term goes once (MCC moves the line to its trash); an alias added to the old term alone
                if (addedTerms.add(VocabRules.norm(s.term))) out += VocabStep.Del(s.term)
            } else out += VocabStep.Del(s.heard)
            is VocabStep.Del -> out += if (VocabRules.norm(s.word.removePrefix("~")) == VocabRules.norm(old.term)) addAll(old)
                else listOf(VocabStep.Add(old.section, old.term, s.word))
        }
        return out
    }
}

sealed class VocabEditResult {
    data class Done(val via: String, val note: String?) : VocabEditResult()
    data class Failed(val error: String, val rolledBack: Boolean, val rollbackError: String?) : VocabEditResult()
}

/** Runs an edit: the bridge's one-save `vocab-edit` when installed, else the CLI plan with rollback. */
class VocabEditor(private val run: suspend (MccCommand) -> MccResult<*>) {
    constructor(client: MccClient) : this({ c -> client.cli(c) })

    suspend fun viaCli(old: VocabTerm, new: VocabTerm): VocabEditResult {
        val plan = try { VocabPlanner.plan(old, new) } catch (e: InvalidCommandArgument) {
            return VocabEditResult.Failed(e.message ?: "invalid word", false, null)
        }
        if (plan.steps.isEmpty()) return VocabEditResult.Failed("nothing changed", false, null)
        val done = mutableListOf<VocabStep>()
        for (s in plan.steps) {
            val r = run(s.command())
            if (r is MccResult.Fail) {
                var rbErr: String? = null
                for (u in VocabPlanner.rollback(done, old)) {
                    val rr = run(u.command())
                    if (rr is MccResult.Fail && rbErr == null) rbErr = rr.message
                }
                return VocabEditResult.Failed(r.message, done.isNotEmpty(), rbErr)
            }
            done += s
        }
        return VocabEditResult.Done("cli", plan.note)
    }
}
