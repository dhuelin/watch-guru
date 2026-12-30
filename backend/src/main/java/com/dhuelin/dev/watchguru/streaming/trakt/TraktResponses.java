package com.dhuelin.dev.watchguru.streaming.trakt;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.List;

/** What Trakt sends back, in the fields this service reads. */
public final class TraktResponses {

    private TraktResponses() {
    }

    /**
     * An access token and the refresh token that renews it.
     *
     * @param expiresIn seconds, as OAuth defines it. Turned into an instant on
     *                  arrival: an expiry stored as a duration is only
     *                  meaningful next to the moment it was issued, and that
     *                  moment is exactly what gets lost in a database.
     *                  Optional in OAuth, so it may be absent
     * @param createdAt Trakt's own addition, read nowhere. Nullable like
     *                  {@code expiresIn}: an answer without it is still a
     *                  token pair, and Trakt has by then spent the refresh
     *                  token that asked for it. Failing to read the answer
     *                  would throw the only working pair away
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Token(
            @JsonProperty("access_token") String accessToken,
            @JsonProperty("refresh_token") String refreshToken,
            @JsonProperty("expires_in") Long expiresIn,
            @JsonProperty("created_at") Long createdAt,
            String scope,
            @JsonProperty("token_type") String tokenType
    ) {
        /** Leaves the tokens out, as {@link TraktTokens#toString()} does. */
        @Override
        public String toString() {
            return "Token[expiresIn=" + expiresIn + ", scope=" + scope + "]";
        }
    }

    /** Whose settings these are; nothing else in them is read. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Settings(User user) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record User(UserIds ids) {
    }

    /**
     * @param uuid stays the same for as long as the account exists
     * @param slug made from the user name, so it can change with it
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UserIds(String uuid, String slug) {
    }

    /**
     * One entry in somebody's watched history.
     *
     * @param id       Trakt's own id for this viewing, unique for ever and
     *                 across rewatches. It is what makes a repeated sync a
     *                 no-op, with no guessing about dates
     * @param action   {@code scrobble}, {@code checkin} or {@code watch}. All
     *                 three mean it was watched; they differ only in how it
     *                 was recorded
     * @param type     {@code movie} or {@code episode}
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record HistoryItem(
            long id,
            @JsonProperty("watched_at") Instant watchedAt,
            String action,
            String type,
            Movie movie,
            Episode episode,
            Show show
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Movie(String title, Integer year, Ids ids) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Episode(Integer season, Integer number, String title, Ids ids) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Show(String title, Integer year, Ids ids) {
    }

    /**
     * External identifiers.
     *
     * <p>{@code imdb} is the one worth having: it is what {@code title.imdb_id}
     * holds, so a movie or a series carrying one matches exactly rather than by
     * name and year.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Ids(Long trakt, String slug, String imdb, Long tmdb) {
    }

    /**
     * A page of history, with what the response headers said about paging.
     *
     * @param pageCount how many pages Trakt said there are for the same
     *                  question, or 0 when it did not say. For the record
     *                  only: Trakt's counts are placeholders on some
     *                  endpoints, so the end of a history is an empty page
     *                  and nothing else
     */
    public record HistoryPage(List<HistoryItem> items, int page, int pageCount) {
    }

    /**
     * One entry on somebody's Trakt watchlist (#305).
     *
     * @param type     {@code movie} or {@code show}; seasons and episodes can
     *                 be listed too and are left alone
     * @param listedAt when it was put on the list, which is what lets a sync
     *                 tell a re-add from an old entry
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WatchlistEntry(
            String type,
            @JsonProperty("listed_at") Instant listedAt,
            Movie movie,
            Show show
    ) {
    }

    /** Titles to add to or remove from a watchlist, by id. */
    public record WatchlistChange(List<IdsOnly> movies, List<IdsOnly> shows) {
    }

    public record IdsOnly(TmdbId ids) {
    }

    public record TmdbId(long tmdb) {
    }

    /**
     * What Trakt did with a {@link WatchlistChange}: {@code not_found} lists
     * the ids it could not place, which are the ones not to count as done.
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record WatchlistChangeResult(@JsonProperty("not_found") NotFound notFound) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record NotFound(List<IdsHolder> movies, List<IdsHolder> shows) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record IdsHolder(Ids ids) {
    }
}
