package dev.huelin.watchguru.data

/**
 * The things a person does in Watch Guru that are worth counting (docs/ANALYTICS.md).
 *
 * Pure Kotlin, so the repositories can report them and stay testable on a
 * plain JVM; Analytics turns them into Firebase events. The names are the
 * events' names in Firebase, so renaming one starts a new series there. The
 * same names and parameters as iOS (UsageAnalytics.Event).
 *
 * A parameter is only ever a fixed word, a count bucket or a rating: never a
 * title, an id, a search term or a handle, which would say more about a
 * person than "how often is this used" needs.
 */
@ConsistentCopyVisibility
data class UsageEvent private constructor(val eventName: String, val params: Map<String, String> = emptyMap()) {

    /** Something was watched: counts towards "has used the app for a while" (#430). */
    val isViewing: Boolean
        get() = eventName in setOf("episode_watched", "episodes_caught_up", "season_watched", "film_watched")

    enum class MediaType(val value: String) {
        TV("tv"), MOVIE("movie");

        companion object {
            /** From any of the generated title types, which share these raw values. */
            fun of(raw: String?): MediaType = if (raw == "TV_SERIES") TV else MOVIE
        }
    }

    enum class EpisodeSource(val value: String) {
        UP_NEXT("up_next"), DETAILS("details"), SWIPE("swipe"), WIDGET("widget"),
    }

    enum class AddSource(val value: String) {
        SEARCH("search"), DETAILS("details"), LIBRARY("library"),
        RECOMMENDATION("recommendation"), FRIEND("friend"),
    }

    enum class ImportSource(val value: String) {
        TV_TIME("tv_time"), TODO_MOVIES("todo_movies"), LETTERBOXD("letterboxd"), IMDB("imdb"), NETFLIX("netflix"), CSV("csv");

        companion object {
            /** From the preview's detected source; Watch Guru's own CSV and unknown files are "csv". */
            fun of(raw: String?): ImportSource = when (raw) {
                "TV_TIME" -> TV_TIME
                "TODO_MOVIES" -> TODO_MOVIES
                "LETTERBOXD" -> LETTERBOXD
                "IMDB" -> IMDB
                "NETFLIX" -> NETFLIX
                else -> CSV
            }
        }
    }

    enum class Service(val value: String) {
        PLEX("plex"), PLEX_ACCOUNT("plex_account"), JELLYFIN("jellyfin"), EMBY("emby"), TRAKT("trakt");

        companion object {
            /** A media server's slug as the API names it, if it is one of ours. */
            fun ofSlug(slug: String): Service? = when (slug.lowercase()) {
                "plex" -> PLEX
                "plex-account" -> PLEX_ACCOUNT
                "jellyfin" -> JELLYFIN
                "emby" -> EMBY
                "trakt" -> TRAKT
                else -> null
            }
        }
    }

    /** "Sync now", or the whole history again. Scheduled syncs run on the server and are not counted. */
    enum class SyncKind(val value: String) { NOW("now"), FULL("full") }

    /** `APP` is kept for suggestions the app makes itself; none yet. */
    enum class RecommendationSource(val value: String) { FRIEND("friend"), APP("app") }

    enum class ShareContent(val value: String) { TITLE("title"), PROFILE("profile"), LIST("list"), INVITE("invite") }

    /** The share cards (#257). */
    enum class CardType(val value: String) {
        STATS("stats"), FAVOURITES("favourites"), LOG("log"), MONTHLY_WRAP("monthly_wrap")
    }

    /** Where "Where to watch" sends the person; JustWatch is the only source. */
    enum class Provider(val value: String) { JUSTWATCH("justwatch") }

    /** What a tapped notification was about. */
    enum class NotificationKind(val value: String) { NEW_EPISODE("new_episode"), OTHER("other") }

    enum class SignInMethod(val value: String) { GOOGLE("google"), APPLE("apple"), EMAIL("email") }

    /** The app language is the system's setting, so it is a user property. */
    enum class Setting(val value: String) {
        REGION("region"), STREAMING_SERVICES("streaming_services"), NOTIFICATIONS("notifications"),
    }

    /** The one-time tips for hidden gestures (#336). */
    enum class Tip(val value: String) { EPISODES("episodes"), LIBRARY("library") }

    /** How a tip went away: closed by the person, or its gesture was used while it showed. */
    enum class TipOutcome(val value: String) { CLOSED("closed"), USED("used") }

    enum class ErrorArea(val value: String) {
        SIGN_IN("sign_in"), SYNC("sync"), IMPORT("import"), NETWORK("network"),
    }

    /** The user properties, each set to a bucket or a fixed word. */
    enum class UserProperty(val value: String) {
        LIBRARY_SIZE("library_size"), CONNECTED_SERVICES("connected_services"), ONBOARDED("onboarded"),
        FRIENDS("friends"), APP_LANGUAGE("app_language"),
    }

    /** Counts as buckets, so a report shows a shape and never a person's exact number. */
    object Bucket {
        fun results(n: Int): String = when {
            n <= 0 -> "0"
            n <= 5 -> "1-5"
            else -> "6+"
        }

        /** Items, titles, friends: 0, 1-10, 11-50, 51-200, 200+. */
        fun count(n: Int): String = when {
            n <= 0 -> "0"
            n <= 10 -> "1-10"
            n <= 50 -> "11-50"
            n <= 200 -> "51-200"
            else -> "200+"
        }
    }

    companion object {
        /** "Mark everything up to here", the catch-up action. */
        val EPISODES_CAUGHT_UP = UsageEvent("episodes_caught_up")
        val SEASON_WATCHED = UsageEvent("season_watched")
        val FILM_WATCHED = UsageEvent("film_watched")
        val EPISODE_UNWATCHED = UsageEvent("episode_unwatched")
        val FILM_UNWATCHED = UsageEvent("film_unwatched")
        val QUIZ_COMPLETED = UsageEvent("quiz_completed")
        val QUIZ_PUBLISHED = UsageEvent("quiz_published")
        val RECOMMENDATION_SENT = UsageEvent("recommendation_sent")
        val USER_FOLLOWED = UsageEvent("user_followed")
        val TASTE_SETUP_STARTED = UsageEvent("taste_setup_started")
        val TASTE_SETUP_FINISHED = UsageEvent("taste_setup_finished")
        val TASTE_SETUP_SKIPPED = UsageEvent("taste_setup_skipped")

        fun titleAdded(type: MediaType) = UsageEvent("title_added", mapOf("media_type" to type.value))

        fun episodeWatched(source: EpisodeSource) = UsageEvent("episode_watched", mapOf("source" to source.value))

        fun watchlistAdded(type: MediaType, source: AddSource) =
            UsageEvent("watchlist_added", mapOf("media_type" to type.value, "source" to source.value))

        fun watchlistRemoved(type: MediaType) = UsageEvent("watchlist_removed", mapOf("media_type" to type.value))

        fun titleRemoved(type: MediaType) = UsageEvent("title_removed", mapOf("media_type" to type.value))

        /** A rating set, on the ten-point scale the stars hold (1 to 10). */
        fun titleRated(rating: Double) =
            UsageEvent("title_rated", mapOf("rating" to Math.round(rating).toString()))

        /** Google's standard search event, without its search_term. */
        fun search(results: Int) = UsageEvent("search", mapOf("results" to Bucket.results(results)))

        /** @param position 1 for the first result. */
        fun searchResultOpened(type: MediaType, position: Int) = UsageEvent(
            "search_result_opened",
            mapOf(
                "media_type" to type.value,
                "position" to if (position >= 10) "10+" else position.coerceAtLeast(1).toString(),
            ),
        )

        fun whereToWatchOpened(provider: Provider) =
            UsageEvent("where_to_watch_opened", mapOf("provider" to provider.value))

        fun importStarted(source: ImportSource) = UsageEvent("import_started", mapOf("source" to source.value))

        fun importFinished(source: ImportSource, items: Int) =
            UsageEvent("import_finished", mapOf("source" to source.value, "item_count" to Bucket.count(items)))

        fun importFailed(source: ImportSource) = UsageEvent("import_failed", mapOf("source" to source.value))

        fun serviceConnected(service: Service) = UsageEvent("service_connected", mapOf("service" to service.value))

        fun serviceDisconnected(service: Service) =
            UsageEvent("service_disconnected", mapOf("service" to service.value))

        /**
         * A sync the person started. `added` is a bucket of what it brought
         * in, or "background" when the server carries on without waiting.
         */
        fun syncRun(service: Service, kind: SyncKind, imported: Int, running: Boolean) = UsageEvent(
            "sync_run",
            mapOf(
                "service" to service.value,
                "kind" to kind.value,
                "added" to if (running) "background" else Bucket.count(imported),
            ),
        )

        /** @param verdict the API's verdict: SEEN, WANT, NOT_INTERESTED or SKIP. */
        fun tasteSwipe(verdict: String) = UsageEvent(
            "taste_swipe",
            mapOf(
                "verdict" to when (verdict) {
                    "SEEN" -> "seen"
                    "WANT" -> "want"
                    "NOT_INTERESTED" -> "no"
                    else -> "skip"
                },
            ),
        )

        fun recommendationOpened(source: RecommendationSource) =
            UsageEvent("recommendation_opened", mapOf("source" to source.value))

        /** Google's standard share event, without an item id. */
        fun share(content: ShareContent) = UsageEvent("share", mapOf("content_type" to content.value))

        fun shareCard(type: CardType) = UsageEvent("share_card", mapOf("card_type" to type.value))

        fun notificationOpened(kind: NotificationKind) =
            UsageEvent("notification_opened", mapOf("type" to kind.value))

        /**
         * Google's standard `sign_up` for the sign-in that created the
         * account, else its standard `login`; the method is the only detail.
         */
        fun signedIn(method: SignInMethod, newAccount: Boolean) =
            UsageEvent(if (newAccount) "sign_up" else "login", mapOf("method" to method.value))

        fun settingsChanged(setting: Setting) = UsageEvent("settings_changed", mapOf("setting" to setting.value))

        fun errorShown(area: ErrorArea) = UsageEvent("error_shown", mapOf("area" to area.value))

        /** A tip on screen for the first time. */
        fun tipShown(tip: Tip) = UsageEvent("tip_shown", mapOf("tip" to tip.value))

        /** A tip that had been shown, gone for good. */
        fun tipClosed(tip: Tip, outcome: TipOutcome) =
            UsageEvent("tip_closed", mapOf("tip" to tip.value, "reason" to outcome.value))

        /**
         * Every event name the app sends, for the test that holds both apps to
         * the list in docs/ANALYTICS.md. Firebase's own `screen_view`, `login`
         * and `sign_up` are sent beside these.
         */
        val NAMES: Set<String> = setOf(
            "title_added", "episode_watched", "episodes_caught_up", "season_watched", "film_watched",
            "episode_unwatched", "film_unwatched", "watchlist_added", "watchlist_removed", "title_removed",
            "title_rated", "search", "search_result_opened", "where_to_watch_opened",
            "import_started", "import_finished", "import_failed",
            "service_connected", "service_disconnected", "sync_run",
            "taste_setup_started", "taste_setup_finished", "taste_setup_skipped", "taste_swipe",
            "quiz_completed", "quiz_published", "recommendation_sent", "recommendation_opened",
            "user_followed", "share", "share_card", "notification_opened", "settings_changed", "error_shown",
            "tip_shown", "tip_closed",
        )
    }
}

/**
 * Where the repositories report usage, so they need no Android types: the app
 * passes Analytics, tests pass [NONE] or a recorder.
 */
interface UsageReporter {
    fun log(event: UsageEvent)

    fun setProperty(property: UsageEvent.UserProperty, value: String)

    /**
     * What the app just learnt about one connected service; the
     * `connected_services` property is set from everything known.
     */
    fun noteConnection(service: UsageEvent.Service, connected: Boolean)

    companion object {
        val NONE: UsageReporter = object : UsageReporter {
            override fun log(event: UsageEvent) = Unit
            override fun setProperty(property: UsageEvent.UserProperty, value: String) = Unit
            override fun noteConnection(service: UsageEvent.Service, connected: Boolean) = Unit
        }
    }
}
