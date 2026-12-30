package dev.huelin.watchguru.ui.home

import dev.huelin.watchguru.api.models.UpNextResponse
import java.time.LocalDate

/** How many are watched, with the one just marked already among them. */
internal fun UpNextResponse.watchedWith(done: Boolean): Int =
    if (done) minOf(watchedEpisodes + 1, airedEpisodes) else watchedEpisodes

/** How many aired episodes are left to watch, the next one included. */
internal fun UpNextResponse.leftWith(done: Boolean): Int = maxOf(airedEpisodes - watchedWith(done), 0)

/**
 * Whether the next episode came out within the last week (#482): a series
 * watched week by week sits wherever its last viewing puts it, and this is
 * what makes its new episode stand out there.
 */
internal fun UpNextResponse.isNew(today: LocalDate = LocalDate.now()): Boolean =
    nextEpisodeAirDate?.isAfter(today.minusDays(NEW_DAYS)) == true

private const val NEW_DAYS = 7L
