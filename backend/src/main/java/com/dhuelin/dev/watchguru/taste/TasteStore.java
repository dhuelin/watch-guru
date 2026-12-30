package com.dhuelin.dev.watchguru.taste;

import com.dhuelin.dev.watchguru.catalog.domain.TitleType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/** The taste setup's own tables: every swipe, and the quick picks. */
@Repository
public class TasteStore {

    /** One verdict on one title. */
    public record Swipe(
            TitleType titleType,
            long tmdbId,
            TasteVerdict verdict,
            List<Long> genreIds,
            String title,
            int timesRejected,
            Long createdItemId,
            Instant swipedAt
    ) {
    }

    public record Profile(TasteKinds kinds, Set<TasteGenre> genres, Instant onboardedAt) {

        static final Profile NEW = new Profile(TasteKinds.BOTH, EnumSet.noneOf(TasteGenre.class), null);
    }

    /** A title already in somebody's library. */
    public record LibraryTitle(TitleType titleType, long tmdbId) {
    }

    private static final RowMapper<Swipe> SWIPE = (rs, n) -> new Swipe(
            TitleType.valueOf(rs.getString("title_type")),
            rs.getLong("tmdb_id"),
            TasteVerdict.valueOf(rs.getString("verdict")),
            parseIds(rs.getString("genre_ids")),
            rs.getString("title"),
            rs.getInt("times_rejected"),
            (Long) rs.getObject("created_item_id"),
            rs.getTimestamp("swiped_at").toInstant());

    private final JdbcTemplate jdbc;

    public TasteStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Newest first. */
    public List<Swipe> swipes(long userId) {
        return jdbc.query("SELECT * FROM taste_swipe WHERE user_id = ? ORDER BY swiped_at DESC", SWIPE, userId);
    }

    /**
     * Gives the caller its turn at one card (#591): whatever else swipes it for
     * the same person, or takes a swipe back, waits until this transaction ends.
     */
    public void takeTurn(long userId, TitleType type, long tmdbId) {
        // Two cards that share a hash only wait for each other needlessly.
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?, 591))",
                "swipe " + userId + " " + type.name() + " " + tmdbId);
    }

    public Optional<Swipe> swipe(long userId, TitleType type, long tmdbId) {
        return jdbc.query("SELECT * FROM taste_swipe WHERE user_id = ? AND title_type = ? AND tmdb_id = ?",
                SWIPE, userId, type.name(), tmdbId).stream().findFirst();
    }

    public void saveSwipe(long userId, Swipe swipe) {
        jdbc.update("""
                INSERT INTO taste_swipe (user_id, title_type, tmdb_id, verdict, genre_ids, title,
                                         times_rejected, created_item_id, swiped_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id, title_type, tmdb_id) DO UPDATE SET
                    verdict = EXCLUDED.verdict,
                    genre_ids = EXCLUDED.genre_ids,
                    title = EXCLUDED.title,
                    times_rejected = EXCLUDED.times_rejected,
                    created_item_id = EXCLUDED.created_item_id,
                    swiped_at = EXCLUDED.swiped_at
                """,
                userId, swipe.titleType().name(), swipe.tmdbId(), swipe.verdict().name(),
                joinIds(swipe.genreIds()), swipe.title(), swipe.timesRejected(), swipe.createdItemId(),
                Timestamp.from(swipe.swipedAt()));
    }

    public void deleteSwipe(long userId, TitleType type, long tmdbId) {
        jdbc.update("DELETE FROM taste_swipe WHERE user_id = ? AND title_type = ? AND tmdb_id = ?",
                userId, type.name(), tmdbId);
    }

    public Profile profile(long userId) {
        return jdbc.query("SELECT kinds, genres, onboarded_at FROM taste_profile WHERE user_id = ?",
                (rs, n) -> {
                    Timestamp at = rs.getTimestamp("onboarded_at");
                    return new Profile(TasteKinds.valueOf(rs.getString("kinds")),
                            parseGenres(rs.getString("genres")),
                            at == null ? null : at.toInstant());
                }, userId).stream().findFirst().orElse(Profile.NEW);
    }

    public void savePreferences(long userId, TasteKinds kinds, Set<TasteGenre> genres) {
        jdbc.update("""
                INSERT INTO taste_profile (user_id, kinds, genres) VALUES (?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET kinds = EXCLUDED.kinds, genres = EXCLUDED.genres
                """, userId, kinds.name(), genres.stream().map(Enum::name).collect(Collectors.joining(",")));
    }

    /** Marks the setup as done, keeping the first time it was. */
    public void markOnboarded(long userId, Instant at) {
        jdbc.update("""
                INSERT INTO taste_profile (user_id, onboarded_at) VALUES (?, ?)
                ON CONFLICT (user_id) DO UPDATE
                    SET onboarded_at = COALESCE(taste_profile.onboarded_at, EXCLUDED.onboarded_at)
                """, userId, Timestamp.from(at));
    }

    public List<LibraryTitle> library(long userId) {
        return jdbc.query("""
                SELECT t.title_type, t.tmdb_id FROM watchlist_item w JOIN title t ON t.id = w.title_id
                WHERE w.user_id = ?
                """, (rs, n) -> new LibraryTitle(TitleType.valueOf(rs.getString("title_type")),
                rs.getLong("tmdb_id")), userId);
    }

    private static List<Long> parseIds(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(Long::valueOf).toList();
    }

    private static String joinIds(List<Long> ids) {
        return ids == null ? "" : ids.stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    private static Set<TasteGenre> parseGenres(String value) {
        Set<TasteGenre> genres = EnumSet.noneOf(TasteGenre.class);
        if (value == null || value.isBlank()) {
            return genres;
        }
        for (String key : value.split(",")) {
            try {
                genres.add(TasteGenre.valueOf(key.trim()));
            } catch (IllegalArgumentException ignored) {
                // A key that was removed from the enum since; nothing to steer by.
            }
        }
        return genres;
    }
}
