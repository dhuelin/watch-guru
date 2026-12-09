package dev.huelin.watchguru.data

/**
 * The things a person does in Watch Guru that are worth counting (docs/ANALYTICS.md).
 *
 * Pure Kotlin, so [OfflineRepository] can report them and stay testable on a
 * plain JVM; Analytics turns them into Firebase events. The names are the
 * events' names in Firebase, so renaming one starts a new series there.
 *
 * Deliberately no parameters: which show, which episode or what was searched
 * would say more about a person than "how often is this used" needs.
 */
enum class UsageEvent(val eventName: String) {
    TITLE_ADDED("title_added"),
    EPISODE_WATCHED("episode_watched"),
    /** "Mark everything up to here", the catch-up action. */
    EPISODES_CAUGHT_UP("episodes_caught_up"),
    FILM_WATCHED("film_watched"),
    QUIZ_COMPLETED("quiz_completed"),
    QUIZ_PUBLISHED("quiz_published"),
    RECOMMENDATION_SENT("recommendation_sent"),
    USER_FOLLOWED("user_followed"),
    TASTE_SETUP_STARTED("taste_setup_started"),
    TASTE_SETUP_FINISHED("taste_setup_finished"),
    TASTE_SETUP_SKIPPED("taste_setup_skipped"),
}
