package com.dhuelin.dev.watchguru.streaming.watchlist;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * One title as both sides of a watchlist sync can name it: its type and its
 * TMDB id. Trakt and Plex both carry TMDB ids, and so does every catalogue row
 * here, so this is the one identity all three agree on.
 */
public record WatchlistKey(TitleType type, long tmdbId) {

    /** {@code m:603} for a film, {@code t:1399} for a series. */
    public String encode() {
        return (type == TitleType.MOVIE ? "m:" : "t:") + tmdbId;
    }

    public static Optional<WatchlistKey> decode(String text) {
        if (text == null || text.length() < 3 || text.charAt(1) != ':') {
            return Optional.empty();
        }
        TitleType type = switch (text.charAt(0)) {
            case 'm' -> TitleType.MOVIE;
            case 't' -> TitleType.TV_SERIES;
            default -> null;
        };
        if (type == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(new WatchlistKey(type, Long.parseLong(text.substring(2))));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** A snapshot as stored: keys separated by spaces, in a stable order. */
    public static String encodeAll(Set<WatchlistKey> keys) {
        return keys.stream().map(WatchlistKey::encode).sorted().collect(Collectors.joining(" "));
    }

    public static Set<WatchlistKey> decodeAll(String text) {
        if (text == null || text.isBlank()) {
            return new LinkedHashSet<>();
        }
        return Arrays.stream(text.trim().split("\\s+"))
                .map(WatchlistKey::decode)
                .flatMap(Optional::stream)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }
}
