package dev.huelin.watchguru.analytics

import dev.huelin.watchguru.data.UsageEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The custom events, against the list in docs/ANALYTICS.md that the iOS
 * UsageEventTests checks too, so the two apps send the same names and
 * parameters.
 */
class UsageEventTest {

    @Test
    fun `names match the documented list`() {
        val documented = setOf(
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
        assertEquals(documented, UsageEvent.NAMES)
    }

    @Test
    fun `parameters are fixed words and buckets`() {
        assertEquals(mapOf("media_type" to "tv"), UsageEvent.titleAdded(UsageEvent.MediaType.TV).params)
        assertEquals(mapOf("source" to "up_next"), UsageEvent.episodeWatched(UsageEvent.EpisodeSource.UP_NEXT).params)
        assertEquals(
            mapOf("media_type" to "movie", "source" to "friend"),
            UsageEvent.watchlistAdded(UsageEvent.MediaType.MOVIE, UsageEvent.AddSource.FRIEND).params,
        )
        assertEquals(mapOf("rating" to "7"), UsageEvent.titleRated(7.0).params)
        assertEquals(
            mapOf("source" to "imdb", "item_count" to "11-50"),
            UsageEvent.importFinished(UsageEvent.ImportSource.IMDB, 12).params,
        )
        assertEquals(
            "sign_up" to mapOf("method" to "google"),
            UsageEvent.signedIn(UsageEvent.SignInMethod.GOOGLE, newAccount = true).let { it.eventName to it.params },
        )
        assertEquals(
            mapOf("tip" to "episodes", "reason" to "closed"),
            UsageEvent.tipClosed(UsageEvent.Tip.EPISODES, UsageEvent.TipOutcome.CLOSED).params,
        )
        assertEquals(mapOf("verdict" to "no"), UsageEvent.tasteSwipe("NOT_INTERESTED").params)
        assertEquals("1", UsageEvent.searchResultOpened(UsageEvent.MediaType.TV, 1).params["position"])
        assertEquals("10+", UsageEvent.searchResultOpened(UsageEvent.MediaType.TV, 14).params["position"])
        assertEquals(
            "background",
            UsageEvent.syncRun(UsageEvent.Service.TRAKT, UsageEvent.SyncKind.NOW, 0, running = true).params["added"],
        )
    }

    @Test
    fun `every event is on the list`() {
        val events = listOf(
            UsageEvent.titleAdded(UsageEvent.MediaType.MOVIE),
            UsageEvent.episodeWatched(UsageEvent.EpisodeSource.WIDGET),
            UsageEvent.EPISODES_CAUGHT_UP, UsageEvent.SEASON_WATCHED, UsageEvent.FILM_WATCHED,
            UsageEvent.EPISODE_UNWATCHED, UsageEvent.FILM_UNWATCHED,
            UsageEvent.watchlistAdded(UsageEvent.MediaType.TV, UsageEvent.AddSource.SEARCH),
            UsageEvent.watchlistRemoved(UsageEvent.MediaType.TV),
            UsageEvent.titleRemoved(UsageEvent.MediaType.MOVIE),
            UsageEvent.titleRated(3.0), UsageEvent.search(2),
            UsageEvent.searchResultOpened(UsageEvent.MediaType.MOVIE, 2),
            UsageEvent.whereToWatchOpened(UsageEvent.Provider.JUSTWATCH),
            UsageEvent.importStarted(UsageEvent.ImportSource.TV_TIME),
            UsageEvent.importFinished(UsageEvent.ImportSource.IMDB, 3),
            UsageEvent.importFailed(UsageEvent.ImportSource.CSV),
            UsageEvent.serviceConnected(UsageEvent.Service.PLEX),
            UsageEvent.serviceDisconnected(UsageEvent.Service.TRAKT),
            UsageEvent.syncRun(UsageEvent.Service.PLEX_ACCOUNT, UsageEvent.SyncKind.FULL, 4, running = false),
            UsageEvent.TASTE_SETUP_STARTED, UsageEvent.TASTE_SETUP_FINISHED, UsageEvent.TASTE_SETUP_SKIPPED,
            UsageEvent.tasteSwipe("SEEN"),
            UsageEvent.QUIZ_COMPLETED, UsageEvent.QUIZ_PUBLISHED, UsageEvent.RECOMMENDATION_SENT,
            UsageEvent.recommendationOpened(UsageEvent.RecommendationSource.FRIEND), UsageEvent.USER_FOLLOWED,
            UsageEvent.share(UsageEvent.ShareContent.LIST), UsageEvent.shareCard(UsageEvent.CardType.STATS),
            UsageEvent.notificationOpened(UsageEvent.NotificationKind.NEW_EPISODE),
            UsageEvent.settingsChanged(UsageEvent.Setting.REGION),
            UsageEvent.errorShown(UsageEvent.ErrorArea.SYNC),
            UsageEvent.tipShown(UsageEvent.Tip.LIBRARY),
            UsageEvent.tipClosed(UsageEvent.Tip.EPISODES, UsageEvent.TipOutcome.USED),
        )
        assertTrue(UsageEvent.NAMES.containsAll(events.map { it.eventName }))
    }

    @Test
    fun `counts are buckets`() {
        assertEquals("0", UsageEvent.Bucket.results(0))
        assertEquals("1-5", UsageEvent.Bucket.results(5))
        assertEquals("6+", UsageEvent.Bucket.results(6))
        assertEquals("0", UsageEvent.Bucket.count(0))
        assertEquals("1-10", UsageEvent.Bucket.count(10))
        assertEquals("11-50", UsageEvent.Bucket.count(11))
        assertEquals("51-200", UsageEvent.Bucket.count(200))
        assertEquals("200+", UsageEvent.Bucket.count(201))
    }

    @Test
    fun `services and titles by their API names`() {
        assertEquals(UsageEvent.Service.PLEX_ACCOUNT, UsageEvent.Service.ofSlug("plex-account"))
        assertEquals(UsageEvent.Service.JELLYFIN, UsageEvent.Service.ofSlug("Jellyfin"))
        assertNull(UsageEvent.Service.ofSlug("kodi"))
        assertEquals(UsageEvent.MediaType.TV, UsageEvent.MediaType.of("TV_SERIES"))
        assertEquals(UsageEvent.MediaType.MOVIE, UsageEvent.MediaType.of("MOVIE"))
        assertEquals(UsageEvent.ImportSource.CSV, UsageEvent.ImportSource.of("WATCH_GURU"))
    }
}
