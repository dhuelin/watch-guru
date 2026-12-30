package dev.huelin.watchguru.ui.components

import dev.huelin.watchguru.api.models.LibraryEntry
import dev.huelin.watchguru.api.models.SearchHit
import dev.huelin.watchguru.api.models.TitleResponse
import dev.huelin.watchguru.api.models.WatchlistItemResponse

/**
 * What to ask before "Watched" is set on titles (#415), or null when nothing
 * needs asking.
 *
 * For a series the status ticks every aired episode with it (#168), and with
 * that the place somebody had reached is gone. So it is asked when more than
 * one episode would be ticked; a film, a finished series and the last episode
 * of one go without a question.
 *
 * @param titles how many titles change
 * @param name the title, when it is one
 * @param episodes how many episodes are ticked, or null where the screen does
 *   not know
 */
data class WatchedQuestion(val titles: Int, val name: String?, val episodes: Int?) {

    companion object {

        /** For titles in the Library, which knows how far each series is. */
        fun of(items: List<WatchlistItemResponse>): WatchedQuestion? {
            val changing = items.filter { it.status != WatchlistItemResponse.Status.COMPLETED }
            val episodes = changing.sumOf { item ->
                item.progress
                    ?.takeIf { item.title.titleType == TitleResponse.TitleType.TV_SERIES }
                    ?.let { (it.airedEpisodes - it.watchedEpisodes).coerceAtLeast(0) }
                    ?: 0
            }
            if (episodes <= 1) return null
            return WatchedQuestion(changing.size, changing.singleOrNull()?.title?.primaryTitle, episodes)
        }

        /**
         * For search results, which say what is in the library but not how
         * far: asked when a series among them is under way.
         *
         * @param status what a result is known to be, from the server or set
         *   here since
         */
        fun of(hits: List<SearchHit>, status: (SearchHit) -> String?): WatchedQuestion? {
            val changing = hits.filter { status(it) != LibraryEntry.Status.COMPLETED.value }
            if (changing.none { it.titleType == SearchHit.TitleType.TV_SERIES && status(it) in underWay }) return null
            return WatchedQuestion(changing.size, changing.singleOrNull()?.title, episodes = null)
        }

        private val underWay = setOf(
            LibraryEntry.Status.WATCHING, LibraryEntry.Status.ON_HOLD, LibraryEntry.Status.DROPPED,
            // One this build does not know may well be (#438): better asked.
            LibraryEntry.Status.unknown_default_open_api,
        ).map { it.value }
    }
}
