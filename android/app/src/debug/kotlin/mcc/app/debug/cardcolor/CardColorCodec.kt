package mcc.app.debug.cardcolor

// Pure Kotlin codec for local card colors shared by the Agenda and task previews. Never serialize to the wire or vault.

object CardColorCodec {
    /** Allow canonical task IDs up to 80 characters. Reject repeated separators, parent paths and trailing slash. */
    private val TASK_ID = Regex("^[a-z0-9][a-z0-9_./-]{0,79}$")
    fun key(taskId: String?): String? = taskId?.takeIf { TASK_ID.matches(it) && "//" !in it && ".." !in it && !it.endsWith("/") }

    /** Accept known string identifiers only. Fall back to NONE. */
    fun decode(raw: Any?): CardColor = (raw as? String)?.let { CardColor.byIdOrNull(it) } ?: CardColor.NONE

    /** Store stable identifiers. Null removes the preference. */
    fun encode(c: CardColor): String? = c.takeIf { it != CardColor.NONE }?.id
}

/** String-only access to the private card preferences. */
interface CardColorKv {
    fun read(key: String): Any?
    fun write(key: String, value: String?)
}

/** Shared storage logic uses [kv] exclusively. */
class CardColorRepo(private val kv: CardColorKv) {
    fun color(taskId: String?): CardColor {
        val k = CardColorCodec.key(taskId) ?: return CardColor.NONE
        return CardColorCodec.decode(kv.read(k))
    }
    /** Ignore invalid IDs and remove the key for uncolored cards. */
    fun set(taskId: String?, c: CardColor) {
        val k = CardColorCodec.key(taskId) ?: return
        kv.write(k, CardColorCodec.encode(c))
    }
}
