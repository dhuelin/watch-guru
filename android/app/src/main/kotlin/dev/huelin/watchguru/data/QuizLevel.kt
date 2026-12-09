package dev.huelin.watchguru.data

/**
 * How hard a quiz is (#151): what its author says, and what its players say.
 * One app-side type for the several the API generator makes of the same enum.
 */
enum class QuizLevel(val value: String) {
    EASY("EASY"),
    MEDIUM("MEDIUM"),
    HARD("HARD"),
    ;

    companion object {
        fun of(value: String?): QuizLevel? = entries.firstOrNull { it.value == value }
    }
}
