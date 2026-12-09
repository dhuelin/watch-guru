package com.dhuelin.dev.watchguru.streaming.plex;

import com.dhuelin.dev.watchguru.imports.domain.ImportRow;
import com.dhuelin.dev.watchguru.streaming.mediaserver.MediaServerRows;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Locale;
import java.util.Optional;

/**
 * One entry of a Plex server's history, as a row the importer can match.
 *
 * <p>Deliberately the same rows the Plex webhook produces, through the same
 * {@link MediaServerRows}, with the same {@code plex:<item>:<day>} identity.
 * Somebody who has Plex Pass and connects both therefore gets each viewing
 * once: whichever of the two arrives second hits the unique index and writes
 * nothing.
 */
final class PlexHistory {

    static final String SLUG = "plex";

    private PlexHistory() {
    }

    /** The row, knowing which title the server's library says it is. */
    static Optional<ImportRow> asRow(PlexResponses.HistoryItem item, ZoneId zone,
                                     PlexResponses.ExternalIds ids) {
        return asRow(item, zone).map(row -> ids == null ? row
                // An episode's row never carries an IMDb id; see MediaServerRows.
                : row.withIds(ids.tmdbId(), row.isEpisode() ? null : ids.imdbId()));
    }

    static Optional<ImportRow> asRow(PlexResponses.HistoryItem item, ZoneId zone) {
        if (item == null || item.type() == null || item.viewedAt() == null) {
            return Optional.empty();
        }
        LocalDate watchedOn = watchedAt(item).atZone(zone).toLocalDate();
        return switch (item.type().toLowerCase(Locale.ROOT)) {
            case "movie" -> MediaServerRows.movie(SLUG, item.ratingKey(), item.title(),
                    year(item), null, watchedOn);
            case "episode" -> MediaServerRows.episode(SLUG, item.ratingKey(), item.grandparentTitle(),
                    item.parentIndex(), item.index(), item.title(), watchedOn);
            // Music and photos share the history with films and episodes, and
            // a library this app does not model is not an error.
            default -> Optional.empty();
        };
    }

    static Instant watchedAt(PlexResponses.HistoryItem item) {
        return Instant.ofEpochSecond(item.viewedAt());
    }

    /** A film's year, from its own field or else its release date. */
    private static Integer year(PlexResponses.HistoryItem item) {
        if (item.year() != null) {
            return item.year();
        }
        String released = item.originallyAvailableAt();
        if (released != null && released.length() >= 4) {
            try {
                return Integer.parseInt(released.substring(0, 4));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }
}
