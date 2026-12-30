package dev.huelin.watchguru.ui.detail

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import dev.huelin.watchguru.R
import dev.huelin.watchguru.api.models.SeasonResponse
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * When a series' next episode arrives (#384), for the line on its title
 * screen: "Next episode in 3 days", or "Season 3 starts tomorrow" for a
 * season's first episode. From the air dates the screen already loads.
 */
data class NextAiring(
    val seasonNumber: Int,
    /** The first episode of its season, said as the season starting. */
    val premiere: Boolean,
    val day: LocalDate,
    /** 0 today, 1 tomorrow. */
    val daysAway: Long,
) {
    companion object {
        /**
         * The earliest episode airing [today] or later, by the person's own
         * day. Not the server's `aired`, which turns at the server's midnight
         * (UTC): west of it, tomorrow's episode would already count as aired
         * tonight. Specials are left out: they are not part of the run anyone
         * waits for. So is one already watched.
         */
        fun find(seasons: List<SeasonResponse>, today: LocalDate): NextAiring? =
            seasons.asSequence()
                .filter { it.seasonNumber > 0 }
                .flatMap { it.episodes.asSequence() }
                .filterNot { it.watched }
                .mapNotNull { episode ->
                    val day = episode.airDate ?: return@mapNotNull null
                    if (day.isBefore(today)) null else episode to day
                }
                .minWithOrNull(compareBy({ it.second }, { it.first.seasonNumber }, { it.first.episodeNumber }))
                ?.let { (episode, day) ->
                    NextAiring(
                        seasonNumber = episode.seasonNumber,
                        premiere = episode.episodeNumber == 1,
                        day = day,
                        daysAway = ChronoUnit.DAYS.between(today, day),
                    )
                }
    }
}

/** "today", "tomorrow", "in 3 days", in the language the screens are in, ready to sit mid-sentence. */
internal fun relativeDays(days: Long, locale: Locale): String {
    val formatter = RelativeDateTimeFormatter.getInstance(
        ULocale.forLocale(locale),
        null,
        RelativeDateTimeFormatter.Style.LONG,
        DisplayContext.CAPITALIZATION_FOR_MIDDLE_OF_SENTENCE,
    )
    return when (days) {
        0L -> formatter.format(RelativeDateTimeFormatter.Direction.THIS, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
        1L -> formatter.format(RelativeDateTimeFormatter.Direction.NEXT, RelativeDateTimeFormatter.AbsoluteUnit.DAY)
        else -> formatter.format(
            days.toDouble(),
            RelativeDateTimeFormatter.Direction.NEXT,
            RelativeDateTimeFormatter.RelativeUnit.DAYS,
        )
    }
}

/** The day, with the year when it is far off in another year. */
private fun dayText(next: NextAiring, locale: Locale, wide: Boolean): String {
    val farInAnotherYear = next.daysAway > 60 && next.day.year != next.day.minusDays(next.daysAway).year
    val skeleton = (if (wide) "EEEEMMMMd" else "EEEMMMd") + if (farInAnotherYear) "y" else ""
    return next.day.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale))
}

/** The countdown line under the episode progress and under a milestone: what is coming, and on which day. */
@Composable
internal fun NextAiringLine(next: NextAiring, modifier: Modifier = Modifier) {
    val locale = LocalLocale.current.platformLocale
    val relative = remember(next.daysAway, locale) { relativeDays(next.daysAway, locale) }
    val sentence = if (next.premiere) {
        stringResource(R.string.next_airing_season, next.seasonNumber, relative)
    } else {
        stringResource(R.string.next_airing_episode, relative)
    }
    // The weekday and date in the locale's own order: "Fri, Dec 26", "Fr., 26. Dez.".
    val date = remember(next, locale) { dayText(next, locale, wide = false) }
    val spokenDate = remember(next, locale) { dayText(next, locale, wide = true) }
    Row(
        // Heard in full, without the dot.
        modifier = modifier.clearAndSetSemantics { contentDescription = "$sentence, $spokenDate" },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Event,
            contentDescription = null,
            // Muted like other secondary facts: the accent belongs to the
            // button above (docs/DESIGN.md "Colour").
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = "$sentence · $date",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
