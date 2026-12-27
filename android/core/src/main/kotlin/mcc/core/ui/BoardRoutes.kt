package mcc.core.ui

/** Agenda detail routes use [ModuleRegistry], retain the Agenda tab highlight and identify tasks by anchor. */
object BoardRoutes {
    const val DECISIONS = "our-agenda/decisions"
    /** 0.8.25: what the chats ask the user to run or do himself */
    const val HANDS = "our-agenda/hands"
    const val AUTOANSWER = "our-agenda/autoanswer"
    const val BATCH = "our-agenda/batch"
    const val REQUESTS = "our-agenda/requests"
    const val AUTOMATION = "our-agenda/automation"
    /** the name of the route argument that carries a task's anchor */
    const val ANCHOR = "anchor"
    const val TASK = "our-agenda/task/{anchor}"
    const val EDIT = "our-agenda/edit/{anchor}"
    /** A route replaces the slashes in a task step ID with dots.
     *  For example, the first child of the second step uses s2.s1. */
    const val STEP_ARG = "step"
    const val STEP = "our-agenda/step/{anchor}/{step}"

    /** every route of the board's screens, in the order of the registry */
    val ALL = listOf(DECISIONS, HANDS, AUTOANSWER, BATCH, EDIT, REQUESTS, TASK, STEP, AUTOMATION)

    /** the form the board itself requires of an anchor (OurAgendaSnapshot.parse); such a text needs no escaping in a route */
    private val anchorForm = Regex("[a-z0-9][a-z0-9-]*")
    private fun checked(anchor: String) = anchor.also { require(anchorForm.matches(it)) { "Invalid task anchor" } }

    /** the screen of the task with this anchor */
    fun task(anchor: String): String = "our-agenda/task/" + checked(anchor)

    /** the screen that changes the task with this anchor */
    fun edit(anchor: String): String = "our-agenda/edit/" + checked(anchor)

    private val stepForm = Regex("s[1-9][0-9]{0,2}(?:\\.s[1-9][0-9]{0,2}){0,7}")

    /** Build a route to [step] in the task identified by this anchor. The plan uses IDs such as s2/s1. */
    fun step(anchor: String, step: String): String =
        "our-agenda/step/" + checked(anchor) + "/" + step.replace('/', '.').also { require(stepForm.matches(it)) { "Invalid step name" } }

    /** the name of a step as the plan carries it, from the argument of the route; null: not the name of a step */
    fun stepId(argument: String?): String? = argument?.takeIf { stepForm.matches(it) }?.replace('.', '/')
}
