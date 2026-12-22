package com.dhuelin.dev.watchguru.catalog.domain;

import java.util.Collection;

/**
 * What the apps file under "Anime" (#263): TMDB's Animation genre in Japanese
 * original language. TMDB has no anime genre of its own; this is the rule the
 * popular trackers use, and it keeps Western cartoons and anime-styled shows
 * made elsewhere out.
 *
 * <p>Original language rather than origin country because every title carries
 * it already, in search results too, and the two agree for anime almost
 * always.
 */
public final class Anime {

    /** TMDB's Animation genre, the same id for films and series. */
    public static final long ANIMATION_GENRE = 16L;

    /** The original language anime is made in. */
    public static final String LANGUAGE = "ja";

    private Anime() {
    }

    /** From TMDB genre ids, as a search result carries them. */
    public static boolean is(Collection<Long> genreTmdbIds, String originalLanguage) {
        return LANGUAGE.equals(originalLanguage) && genreTmdbIds != null && genreTmdbIds.contains(ANIMATION_GENRE);
    }

    /** For a stored title. */
    public static boolean is(Title title) {
        return LANGUAGE.equals(title.getOriginalLanguage())
                && title.getGenres().stream().anyMatch(g -> g.getTmdbId() == ANIMATION_GENRE);
    }
}
