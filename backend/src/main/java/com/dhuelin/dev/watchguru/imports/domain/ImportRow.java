package com.dhuelin.dev.watchguru.imports.domain;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;

import java.math.BigDecimal;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

/**
 * One line of somebody's export, in terms this codebase understands.
 *
 * <p>Everything is nullable except the title text, because every one of these
 * fields is absent from at least one of the four supported exports. Netflix
 * gives a display string and a date and nothing else; an IMDb ratings export
 * gives an IMDb id and a rating but no watch date at all.
 *
 * @param sourceRef     stable identity of this row within its file, used as
 *                      {@code origin_ref} so re-importing the same export
 *                      writes nothing the second time. It starts with the
 *                      tracker it came from, in lower case, and a colon
 *                      ({@code tvtime:}, {@code letterboxd:}): that start is
 *                      how a row of another tracker is told from one of its
 *                      own ({@code SameViewing}, #409)
 * @param titleText     what the export called it; matching starts here
 * @param year          release year, where the export gives one -- the single
 *                      most useful disambiguator for a remake
 * @param imdbId        {@code tt...}, where the export gives one. Worth more
 *                      than the title and year together, since it is exact
 * @param titleType     where the export distinguishes films from series
 * @param seasonNumber  for an episode row
 * @param episodeNumber for an episode row, where the export numbers episodes
 * @param episodeName   for an episode row, where it names them instead --
 *                      Netflix gives "Series: Season 5: Ozymandias" and no
 *                      number anywhere
 * @param watchedAt     the date it was watched, where the export says
 * @param rating        the user's own rating, 0-10, converted from whatever
 *                      scale the source used
 * @param tmdbId        the catalogue provider's own id for the title (for an
 *                      episode row, the series), where the source knows it.
 *                      Exact like an IMDb id, and it also settles what a name
 *                      cannot: two series both called "One Piece", or a
 *                      library whose titles are in German
 * @param tvdbId        TheTVDB's id for the title, where the source knows it
 *                      (only TV Time does). Exact, and resolved to the
 *                      provider's id through its external-id lookup
 */
public record ImportRow(
        String sourceRef,
        String titleText,
        Integer year,
        String imdbId,
        TitleType titleType,
        Integer seasonNumber,
        Integer episodeNumber,
        String episodeName,
        LocalDate watchedAt,
        BigDecimal rating,
        Long tmdbId,
        Long tvdbId
) {
    /**
     * Marks a row that means "I want to watch this", not "I watched this".
     *
     * <p>Carried in the source ref rather than in a field of its own because
     * the ref is the one thing a client hands back untouched on commit. A flag
     * an older app did not know about would come back missing, and the row
     * would be written as a viewing that never happened.
     */
    public static final String WATCHLIST_REF_PREFIX = "watchlist:";

    /**
     * Marks a row that puts the title on one of the user's lists (#256), and
     * records no viewing: {@code list:<name, percent-encoded>:<ref>}. In the
     * ref for the same reason as {@link #WATCHLIST_REF_PREFIX}, and encoded
     * so a name with a colon cannot end early. Spaces are {@code %20}, never
     * {@code +}, so every client's percent-decoding reads it alike.
     */
    public static final String LIST_REF_PREFIX = "list:";

    /** The longest title or episode name a row carries: what a commit takes back. */
    public static final int TEXT_MAX = 512;
    /** The longest IMDb id there is room for ({@code title.imdb_id}). */
    public static final int IMDB_ID_MAX = 16;
    /** The longest reference a viewing is kept under ({@code origin_ref}). */
    public static final int REF_MAX = 255;
    /**
     * The longest reference of a list row, which carries its list's name and
     * is never stored: {@code list:}, the longest name (a sign outside the
     * Basic Multilingual Plane is twelve characters percent-encoded), a colon
     * and the row's own reference.
     */
    public static final int LIST_REF_MAX = 5 + 12 * ImportRow.LIST_NAME_MAX + 1 + REF_MAX;

    /**
     * A file says what it likes in a cell, and a series' name is repeated in
     * every one of its episodes' rows: a name is cut to what a title can be,
     * and an id that cannot be one is none.
     */
    public ImportRow {
        titleText = cut(titleText);
        episodeName = cut(episodeName);
        if (imdbId != null && imdbId.length() > IMDB_ID_MAX) {
            imdbId = null;
        }
    }

    /**
     * At most {@link #TEXT_MAX} characters, never half a surrogate pair. A
     * reader that gives one name to many rows cuts it once, here, so that
     * the rows share one text.
     */
    public static String cut(String text) {
        if (text == null || text.length() <= TEXT_MAX) {
            return text;
        }
        return text.substring(0, Character.isHighSurrogate(text.charAt(TEXT_MAX - 1)) ? TEXT_MAX - 1 : TEXT_MAX);
    }

    /** Whether the reference is one a commit can take back and keep. */
    public boolean hasRefThatIsKept() {
        return isRefThatIsKept(sourceRef);
    }

    public static boolean isRefThatIsKept(String sourceRef) {
        return sourceRef != null && sourceRef.length() <= (listName(sourceRef) != null ? LIST_REF_MAX : REF_MAX);
    }

    /** A row from a source that knows the provider's id but not TVDB's. */
    public ImportRow(String sourceRef, String titleText, Integer year, String imdbId,
                     TitleType titleType, Integer seasonNumber, Integer episodeNumber,
                     String episodeName, LocalDate watchedAt, BigDecimal rating, Long tmdbId) {
        this(sourceRef, titleText, year, imdbId, titleType, seasonNumber, episodeNumber,
                episodeName, watchedAt, rating, tmdbId, null);
    }

    /** A row from a source that does not know the provider's id. */
    public ImportRow(String sourceRef, String titleText, Integer year, String imdbId,
                     TitleType titleType, Integer seasonNumber, Integer episodeNumber,
                     String episodeName, LocalDate watchedAt, BigDecimal rating) {
        this(sourceRef, titleText, year, imdbId, titleType, seasonNumber, episodeNumber,
                episodeName, watchedAt, rating, null, null);
    }

    /** The same row, now knowing which title the source means. */
    public ImportRow withIds(Long tmdbId, String imdbId) {
        return new ImportRow(sourceRef, titleText, year, imdbId != null ? imdbId : this.imdbId,
                titleType, seasonNumber, episodeNumber, episodeName, watchedAt, rating, tmdbId, tvdbId);
    }

    /** Whether another row under this reference can be the same line of history: no id or type says otherwise. */
    public boolean agreesWith(ImportRow other) {
        return agree(imdbId, other.imdbId) && agree(titleType, other.titleType)
                && agree(tmdbId, other.tmdbId) && agree(tvdbId, other.tvdbId);
    }

    private static boolean agree(Object one, Object other) {
        return one == null || other == null || one.equals(other);
    }

    /** This row, with what it leaves open said by another line of the same thing. */
    public ImportRow filledFrom(ImportRow other) {
        return new ImportRow(sourceRef, titleText, year,
                imdbId != null ? imdbId : other.imdbId,
                titleType != null ? titleType : other.titleType,
                seasonNumber, episodeNumber, episodeName, watchedAt,
                rating != null ? rating : other.rating,
                tmdbId != null ? tmdbId : other.tmdbId,
                tvdbId != null ? tvdbId : other.tvdbId);
    }

    /**
     * The same row under a reference that holds its type and IMDb id as well,
     * for a row that shares the plain one with another title. The same file
     * gives the same references each time, so a second import still finds the
     * first.
     */
    public ImportRow toldApart() {
        return new ImportRow(sourceRef + ":" + (titleType == null ? "" : titleType) + ":" + (imdbId == null ? "" : imdbId),
                titleText, year, imdbId, titleType, seasonNumber, episodeNumber, episodeName, watchedAt, rating,
                tmdbId, tvdbId);
    }

    /** The same title as a Watchlist entry: no date, no rating, no episode. */
    public ImportRow asWatchlist() {
        return isWatchlistOnly() ? this : new ImportRow(WATCHLIST_REF_PREFIX + sourceRef, titleText, year,
                imdbId, titleType, null, null, null, null, null, tmdbId, tvdbId);
    }

    /** The same title as an entry on the list called {@code listName}: no date, no rating, no episode. */
    public ImportRow asListEntry(String listName) {
        String encoded = URLEncoder.encode(capped(listName.strip()), StandardCharsets.UTF_8).replace("+", "%20");
        return new ImportRow(LIST_REF_PREFIX + encoded + ":" + sourceRef, titleText, year,
                imdbId, titleType, null, null, null, null, null, tmdbId, tvdbId);
    }

    /** The longest list name, as lists made in the app allow. */
    public static final int LIST_NAME_MAX = 100;

    /** At most {@link #LIST_NAME_MAX} code points, never half a surrogate pair. */
    private static String capped(String name) {
        return name.codePointCount(0, name.length()) <= LIST_NAME_MAX ? name
                : name.substring(0, name.offsetByCodePoints(0, LIST_NAME_MAX)).strip();
    }

    /** Whether this row puts the title on a list and records no viewing. */
    public boolean isListEntry() {
        return listName() != null;
    }

    /** The list this row goes on, or null for any other row. */
    public String listName() {
        return listName(sourceRef);
    }

    private static String listName(String sourceRef) {
        if (sourceRef == null || !sourceRef.startsWith(LIST_REF_PREFIX)) {
            return null;
        }
        int end = sourceRef.indexOf(':', LIST_REF_PREFIX.length());
        if (end < 0) {
            return null;
        }
        try {
            String name = URLDecoder.decode(sourceRef.substring(LIST_REF_PREFIX.length(), end), StandardCharsets.UTF_8)
                    .strip();
            return name.isEmpty() ? null : name;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Whether writing this row leaves the history alone: a Watchlist or a list entry. */
    public boolean recordsNoViewing() {
        return isWatchlistOnly() || isListEntry();
    }

    /** Whether this row adds the title to the Watchlist and records no viewing. */
    public boolean isWatchlistOnly() {
        return isWatchlistRef(sourceRef);
    }

    public static boolean isWatchlistRef(String sourceRef) {
        return sourceRef != null && sourceRef.startsWith(WATCHLIST_REF_PREFIX);
    }

    /** Whether this row points at a specific episode rather than a whole title. */
    public boolean isEpisode() {
        return seasonNumber != null && (episodeNumber != null || episodeName != null);
    }
}
