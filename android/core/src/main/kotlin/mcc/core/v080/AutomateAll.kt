package mcc.core.v080

/**
 * Every automated action has a separate switch. Automate all controls only the listed actions. Keep UI labels in
 * res/values/strings.xml.
 */
object AutomateAll {
    /** Preference key for Automate all. */
    const val KEY = "automate_all"

    data class Action(val key: String, val kind: String)

    /** The complete action list excludes external transfer controls in [NOT_INCLUDED]. */
    val ACTIONS: List<Action> = listOf(
        // Use trash_period.json for automatic cleanup defaults.
        *TrashPeriod.AUTO_KINDS.map { Action("trash_auto_$it", it) }.toTypedArray(),
    )

    /** Automate all leaves outbound transfer switches unchanged. */
    val NOT_INCLUDED: List<String> = listOf("logs_upload", "speech_cloud", "cloud_consent", "cloud_stages", "transcript_send", "remote_channel")

    /** Preference storing the settings from before activation. */
    const val PREV_KEY = "automate_all_prev"
    /** Snapshot of [ACTIONS] before activation. */
    fun snapshot(get: (Action) -> Boolean): Map<String, Boolean> = ACTIONS.associate { it.key to get(it) }
    fun encode(m: Map<String, Boolean>): String = m.entries.joinToString(",") { it.key + "=" + (if (it.value) "1" else "0") }
    fun decode(s: String?): Map<String, Boolean> = s.orEmpty().split(',').mapNotNull { e ->
        val p = e.split('='); if (p.size == 2 && ACTIONS.any { it.key == p[0] } && p[1] in setOf("0", "1")) p[0] to (p[1] == "1") else null }.toMap()
    /** Restore [prev] through [set], logging each change. Without a snapshot preserve all current values. */
    fun restore(log: AutomationLog, prev: Map<String, Boolean>, set: (Action, Boolean) -> Unit): List<Action> {
        if (prev.isEmpty()) { log.decision("Automate all has no saved settings. Keeping current selections"); return emptyList() }
        log.decision("Automate all off. Restoring ${prev.size} settings")
        val done = mutableListOf<Action>()
        for (a in ACTIONS) { val v = prev[a.key] ?: continue
            runCatching { set(a, v) }
                .onSuccess { done += a; log.result("setting ${a.key} - " + (if (v) "on" else "off") + " (previous value)") }
                .onFailure { log.error("setting ${a.key} - " + (it.message ?: it.javaClass.simpleName)) } }
        return done
    }

    /** Enable [ACTIONS] through [set]. Log each action and continue after errors. */
    fun enable(log: AutomationLog, set: (Action) -> Unit): List<Action> {
        log.decision("User enabled Automate all. Enabling ${ACTIONS.size} settings")
        val done = mutableListOf<Action>()
        for (a in ACTIONS) {
            runCatching { set(a) }
                .onSuccess { done += a; log.result("setting ${a.key} enabled") }
                .onFailure { log.error("setting ${a.key} - " + (it.message ?: it.javaClass.simpleName)) }
        }
        return done
    }
}

/** Keep the automation journal on the phone. Record steps, decisions, results and errors. */
class AutomationLog(private val file: java.io.File? = null, private val clock: () -> Long = System::currentTimeMillis) {
    enum class Kind(val ru: String) { STEP("step"), DECISION("decision"), RESULT("result"), ERROR("error") }
    data class Entry(val at: Long, val kind: Kind, val text: String) {
        fun line(): String = java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(at)) + " " + kind.ru + ": " + text
    }
    private val list = java.util.concurrent.CopyOnWriteArrayList<Entry>()
    val entries: List<Entry> get() = list.toList()
    @Volatile var rev = 0; private set

    init { file?.takeIf { it.isFile }?.readLines()?.takeLast(MAX)?.forEach { l ->
        val p = l.split('\t', limit = 3); if (p.size == 3) runCatching { list += Entry(p[0].toLong(), Kind.valueOf(p[1]), p[2]) } } }

    fun add(kind: Kind, text: String) {
        val e = Entry(clock(), kind, text.replace('\n', ' ').replace('\t', ' '))
        list += e; while (list.size > MAX) list.removeAt(0); rev++
        file?.let { f -> runCatching { f.parentFile?.mkdirs(); f.appendText("${e.at}\t${e.kind}\t${e.text}\n") } }
    }
    fun step(t: String) = add(Kind.STEP, t)
    fun decision(t: String) = add(Kind.DECISION, t)
    fun result(t: String) = add(Kind.RESULT, t)
    fun error(t: String) = add(Kind.ERROR, t)

    companion object { const val MAX = 2000; const val FILE = "automation.log" }
}

/** Run every configured step without prompting, logging errors and returning the success count. */
class AutomationRunner(private val log: AutomationLog) {
    class Step(val name: String, val run: suspend () -> String)
    suspend fun run(steps: List<Step>): Int {
        var ok = 0
        for (s in steps) {
            log.step(s.name)
            try { log.result(s.name + ": " + s.run()); ok++ }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Throwable) { log.error(s.name + ": " + (e.message ?: e.javaClass.simpleName) + " - moving to the next step") }
        }
        return ok
    }
}

/** Update a server-owned switch immediately, then roll back and explain if saving fails. Return the final value. */
object ServerToggle {
    suspend fun flip(old: Boolean, want: Boolean, show: (Boolean) -> Unit, server: suspend (Boolean) -> String?, message: (String) -> Unit): Boolean {
        show(want)
        val err = try { server(want) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) { e.message ?: e.javaClass.simpleName }
        if (err == null) return want
        show(old)
        message("server save failed, previous selection restored - $err")
        return old
    }
}
