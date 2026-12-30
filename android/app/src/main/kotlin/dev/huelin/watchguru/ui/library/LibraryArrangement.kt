package dev.huelin.watchguru.ui.library

import dev.huelin.watchguru.api.models.WatchlistItemResponse
import dev.huelin.watchguru.data.LibrarySort
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/**
 * What the Library shows of the loaded titles: those that match the search
 * box and the Anime chip, in the chosen order (#461, as #228 on iOS).
 *
 * Here rather than on the server: the library is on the phone already, so a
 * search costs no request and works offline.
 */
internal fun List<WatchlistItemResponse>.arranged(
    sort: LibrarySort,
    query: String,
    animeOnly: Boolean,
    locale: Locale = Locale.getDefault(),
): List<WatchlistItemResponse> {
    val needle = query.trim().folded(locale)
    val matching = filter { item ->
        (!animeOnly || item.title.anime == true) &&
            (needle.isEmpty() ||
                needle in item.title.primaryTitle.folded(locale) ||
                item.title.originalTitle?.folded(locale)?.contains(needle) == true)
    }
    // Each of them stable: titles that are equal keep the server's order.
    return when (sort) {
        // The server's order: newest first.
        LibrarySort.RECENTLY_ADDED -> matching
        LibrarySort.TITLE -> {
            val names = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
            matching
                .map { it to names.getCollationKey(it.title.primaryTitle.withNumbersAligned()) }
                .sortedBy { (_, key) -> key }
                .map { (item, _) -> item }
        }
        // Rated first, highest first; then the others.
        LibrarySort.RATING -> matching.sortedWith(compareBy(nullsLast(reverseOrder())) { it.userRating })
        // Newest first, those without a date last.
        LibrarySort.RELEASE_DATE -> matching.sortedWith(compareBy(nullsLast(reverseOrder())) { it.title.releaseDate })
    }
}

/** Without case and accents, so that "elite" finds "Élite". */
private fun String.folded(locale: Locale): String =
    Normalizer.normalize(this, Normalizer.Form.NFD).replace(MARKS, "").lowercase(locale)

/** Digits filled up with zeros, so that "Rocky 2" comes before "Rocky 10", as on iOS. */
private fun String.withNumbersAligned(): String = replace(DIGITS) { it.value.padStart(12, '0') }

private val DIGITS = Regex("\\d+")
private val MARKS = Regex("\\p{Mn}+")
