package mcc.core.agenda

/**
 * Use these quadrant labels throughout the app. They match the quadrant_names field exported by the board.
 * Labels in running text use lowercase.
 * The lookup accepts uppercase and lowercase codes.
 */
object QuadrantNames {
    val CANON: Map<String, String> = linkedMapOf(
        "Q1" to "Important, urgent", "Q2" to "Important, not urgent", "Q3" to "Not important, urgent", "Q4" to "Not important, not urgent",
    )

    fun label(code: String?): String? = code?.trim()?.uppercase()?.let(CANON::get)

    fun lower(code: String?): String? = label(code)?.lowercase()
}
