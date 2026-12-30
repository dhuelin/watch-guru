package dev.huelin.watchguru.ui.detail

import dev.huelin.watchguru.api.models.SeasonResponse
import java.time.LocalDate

/**
 * What an episode just watched completed (#482), for the sheet after a mark:
 * its season, the whole series, or everything that has aired so far.
 */
data class Milestone(
    val kind: Kind,
    /** What is still to come, when nothing that has aired is left to watch. */
    val next: NextAiring? = null,
) {
    sealed interface Kind {
        data class Season(val number: Int) : Kind

        data object Series : Kind

        data object CaughtUp : Kind
    }

    companion object {
        /** TMDB's words for a series that gets no more episodes. */
        private val OVER = setOf("Ended", "Canceled")

        /**
         * What watching [episodeId] completed, from the seasons with the mark
         * in them, or null when it completed nothing.
         *
         * An episode still to air, or without a date, keeps its season open.
         * Specials are left out, as in the progress the server counts.
         */
        fun after(
            episodeId: Long,
            seasons: List<SeasonResponse>,
            productionStatus: String?,
            today: LocalDate,
        ): Milestone? {
            val run = seasons.filter { it.seasonNumber > 0 }
            val season = run.firstOrNull { of -> of.episodes.any { it.id == episodeId } } ?: return null
            if (season.episodes.none { it.id == episodeId && it.watched }) return null
            val episodes = run.flatMap { it.episodes }
            val caughtUp = episodes.none { it.aired && !it.watched }
            val kind = when {
                productionStatus in OVER && episodes.all { it.watched } -> Kind.Series
                season.episodes.all { it.watched } -> Kind.Season(season.seasonNumber)
                caughtUp -> Kind.CaughtUp
                else -> return null
            }
            return Milestone(kind, if (caughtUp) NextAiring.find(seasons, today) else null)
        }
    }
}
