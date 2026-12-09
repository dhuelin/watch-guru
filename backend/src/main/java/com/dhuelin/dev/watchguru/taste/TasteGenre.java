package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The genres somebody can pick in the taste setup, and how they map onto the
 * provider's genre ids.
 *
 * <p>TMDB numbers film and series genres separately and not always the same
 * way: science fiction is 878 for a film and part of "Sci-Fi &amp; Fantasy"
 * (10765) for a series. Taste is kept per key here, so liking a sci-fi series
 * also moves sci-fi films up the deck. The apps show these keys in their own
 * words, so a new key needs a string on both platforms.
 */
public enum TasteGenre {
    ACTION(List.of(28L, 12L), List.of(10759L)),
    ANIMATION(List.of(16L), List.of(16L)),
    COMEDY(List.of(35L), List.of(35L)),
    CRIME(List.of(80L), List.of(80L)),
    DOCUMENTARY(List.of(99L), List.of(99L)),
    DRAMA(List.of(18L), List.of(18L)),
    FAMILY(List.of(10751L), List.of(10751L, 10762L)),
    FANTASY(List.of(14L), List.of(10765L)),
    HISTORY(List.of(36L, 10752L), List.of(10768L)),
    HORROR(List.of(27L), List.of()),
    MYSTERY(List.of(9648L), List.of(9648L)),
    REALITY(List.of(), List.of(10764L, 10767L)),
    ROMANCE(List.of(10749L), List.of()),
    SCIFI(List.of(878L), List.of(10765L)),
    THRILLER(List.of(53L), List.of());

    private final List<Long> movieIds;
    private final List<Long> seriesIds;

    TasteGenre(List<Long> movieIds, List<Long> seriesIds) {
        this.movieIds = movieIds;
        this.seriesIds = seriesIds;
    }

    public List<Long> providerIds(TitleType type) {
        return type == TitleType.MOVIE ? movieIds : seriesIds;
    }

    /** Every key a provider genre id stands for, for one title type. */
    public static Set<TasteGenre> of(TitleType type, Long providerGenreId) {
        Set<TasteGenre> keys = EnumSet.noneOf(TasteGenre.class);
        for (TasteGenre genre : values()) {
            if (genre.providerIds(type).contains(providerGenreId)) {
                keys.add(genre);
            }
        }
        return keys;
    }

    public static Set<TasteGenre> of(TitleType type, List<Long> providerGenreIds) {
        Set<TasteGenre> keys = EnumSet.noneOf(TasteGenre.class);
        for (Long id : providerGenreIds) {
            keys.addAll(of(type, id));
        }
        return keys;
    }

    /** The provider ids of several keys for one type, for a discover query. */
    public static List<Long> providerIds(TitleType type, Iterable<TasteGenre> keys) {
        List<Long> ids = new ArrayList<>();
        for (TasteGenre key : keys) {
            for (Long id : key.providerIds(type)) {
                if (!ids.contains(id)) {
                    ids.add(id);
                }
            }
        }
        return ids;
    }
}
