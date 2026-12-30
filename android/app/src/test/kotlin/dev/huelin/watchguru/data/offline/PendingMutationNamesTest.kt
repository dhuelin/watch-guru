package dev.huelin.watchguru.data.offline

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * What waits on people's phones, written by the versions they have (#480).
 *
 * These names never change: a queue with one the app does not know cannot be
 * read, and everything in it is lost. A new kind of change gets a new line.
 */
class PendingMutationNamesTest {

    @Test
    fun `a queue written by an earlier version is read`() {
        val waiting = listOf(
            """{"type":"$PREFIX.MarkEpisodeWatched","id":1,"episodeId":2,"titleId":3,"watchedAtEpochSecond":4}""" to
                PendingMutation.MarkEpisodeWatched(1, 2, 3, 4),
            """{"type":"$PREFIX.LogFilmWatched","id":1,"titleId":3,"watchedAtEpochSecond":4,"clientRef":"a"}""" to
                PendingMutation.LogFilmWatched(1, 3, 4, "a"),
            """{"type":"$PREFIX.UnmarkEpisode","id":1,"episodeId":2}""" to
                PendingMutation.UnmarkEpisode(1, 2),
            """{"type":"$PREFIX.ReviewEpisode","id":1,"episodeId":2,"rating":8}""" to
                PendingMutation.ReviewEpisode(1, 2, rating = 8),
            """{"type":"$PREFIX.MarkWatchedUpTo","id":1,"episodeId":2}""" to
                PendingMutation.MarkWatchedUpTo(1, 2),
            """{"type":"$PREFIX.MarkSeasonWatched","id":1,"titleId":3,"seasonNumber":4}""" to
                PendingMutation.MarkSeasonWatched(1, 3, 4),
            """{"type":"$PREFIX.AddToLibrary","id":1,"providerId":5,"titleType":"SERIES"}""" to
                PendingMutation.AddToLibrary(1, 5, "SERIES"),
            """{"type":"$PREFIX.UpdateLibraryItem","id":1,"itemId":6,"status":"DROPPED"}""" to
                PendingMutation.UpdateLibraryItem(1, 6, status = "DROPPED"),
            """{"type":"$PREFIX.RemoveFromLibrary","id":1,"itemId":6}""" to
                PendingMutation.RemoveFromLibrary(1, 6),
        )

        waiting.forEach { (stored, change) ->
            assertEquals(change, Json.decodeFromString<PendingMutation>(stored))
            // And written under that name, which an update taken back can read.
            assertEquals(stored, Json.encodeToString<PendingMutation>(change))
        }
    }

    private companion object {
        const val PREFIX = "dev.huelin.watchguru.data.offline.PendingMutation"
    }
}
