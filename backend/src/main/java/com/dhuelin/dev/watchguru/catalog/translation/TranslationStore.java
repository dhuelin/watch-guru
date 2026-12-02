package com.dhuelin.dev.watchguru.catalog.translation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Reads and writes the translation tables from V12.
 *
 * <p>Plain SQL rather than entities. These rows are never edited, only
 * replaced wholesale from the provider, and two people opening the same
 * series in German at the same moment must both succeed: an
 * {@code INSERT ... ON CONFLICT} does that in one statement, where an entity
 * would read, then lose a race on the primary key.
 *
 * <p>Reads take a set of ids, so a list screen costs one query per kind of
 * row however many rows it shows.
 */
@Repository
public class TranslationStore {

    /** Text for one title. Any text field may be null: the provider had none. */
    public record TitleText(String name, String tagline, String overview,
                            Instant fetchedAt, Instant episodesFetchedAt) {
    }

    /** Text for one season or episode. */
    public record Text(String name, String overview) {
    }

    /** An episode's translation, keyed for writing. */
    public record EpisodeText(long episodeId, String name, String overview) {
    }

    /** A stored episode: its id and its canonical name. */
    public record StoredEpisode(long id, String name) {
    }

    private final JdbcTemplate jdbc;

    public TranslationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<TitleText> title(long titleId, String language) {
        return Optional.ofNullable(titles(List.of(titleId), language).get(titleId));
    }

    public Map<Long, TitleText> titles(Collection<Long> titleIds, String language) {
        Map<Long, TitleText> out = new HashMap<>();
        byIds("""
                        SELECT title_id, primary_title, tagline, overview, fetched_at, episodes_fetched_at
                        FROM title_translation WHERE language = ? AND title_id = ANY(?)""",
                language, titleIds, rs -> {
                    Timestamp episodes = rs.getTimestamp(6);
                    out.put(rs.getLong(1), new TitleText(rs.getString(2), rs.getString(3), rs.getString(4),
                            rs.getTimestamp(5).toInstant(), episodes == null ? null : episodes.toInstant()));
                });
        return out;
    }

    public Map<Long, Text> seasons(Collection<Long> seasonIds, String language) {
        Map<Long, Text> out = new HashMap<>();
        byIds("""
                        SELECT season_id, name, overview
                        FROM season_translation WHERE language = ? AND season_id = ANY(?)""",
                language, seasonIds, rs -> {
                    out.put(rs.getLong(1), new Text(rs.getString(2), rs.getString(3)));
                });
        return out;
    }

    public Map<Long, Text> episodes(Collection<Long> episodeIds, String language) {
        Map<Long, Text> out = new HashMap<>();
        byIds("""
                        SELECT episode_id, name, overview
                        FROM episode_translation WHERE language = ? AND episode_id = ANY(?)""",
                language, episodeIds, rs -> {
                    out.put(rs.getLong(1), new Text(rs.getString(2), rs.getString(3)));
                });
        return out;
    }

    /** Every translated genre name in a language; there are a few dozen genres in all. */
    public Map<Long, String> genres(String language) {
        Map<Long, String> out = new HashMap<>();
        jdbc.query("SELECT genre_id, name FROM genre_translation WHERE language = ?",
                rs -> {
                    out.put(rs.getLong(1), rs.getString(2));
                },
                language);
        return out;
    }

    private void byIds(String sql, String language, Collection<Long> ids, RowCallbackHandler rows) {
        if (ids.isEmpty()) {
            return;
        }
        jdbc.query(con -> {
            var statement = con.prepareStatement(sql);
            statement.setString(1, language);
            statement.setArray(2, con.createArrayOf("bigint", ids.toArray()));
            return statement;
        }, rows);
    }

    /** The series' season ids by season number. */
    public Map<Integer, Long> seasonIds(long titleId) {
        Map<Integer, Long> out = new HashMap<>();
        jdbc.query("SELECT season_number, id FROM season WHERE title_id = ?",
                rs -> {
                    out.put(rs.getInt(1), rs.getLong(2));
                },
                titleId);
        return out;
    }

    /** One season's episodes by episode number. */
    public Map<Integer, StoredEpisode> storedEpisodes(long seasonId) {
        Map<Integer, StoredEpisode> out = new HashMap<>();
        jdbc.query("SELECT episode_number, id, name FROM episode WHERE season_id = ?",
                rs -> {
                    out.put(rs.getInt(1), new StoredEpisode(rs.getLong(2), rs.getString(3)));
                },
                seasonId);
        return out;
    }

    public void saveTitle(long titleId, String language, String name, String tagline, String overview,
                          Instant fetchedAt) {
        jdbc.update("""
                        INSERT INTO title_translation (title_id, language, primary_title, tagline, overview, fetched_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        ON CONFLICT (title_id, language) DO UPDATE SET
                            primary_title = EXCLUDED.primary_title,
                            tagline = EXCLUDED.tagline,
                            overview = EXCLUDED.overview,
                            fetched_at = EXCLUDED.fetched_at""",
                titleId, language, name, tagline, overview, Timestamp.from(fetchedAt));
    }

    /**
     * Records when the title's text was last attempted, keeping whatever text
     * is already there. A first attempt that fails leaves an empty row, which
     * reads as "no translation" and falls back to the canonical text.
     */
    public void markTitle(long titleId, String language, Instant fetchedAt) {
        jdbc.update("""
                        INSERT INTO title_translation (title_id, language, fetched_at) VALUES (?, ?, ?)
                        ON CONFLICT (title_id, language) DO UPDATE SET fetched_at = EXCLUDED.fetched_at""",
                titleId, language, Timestamp.from(fetchedAt));
    }

    /** Records when the seasons' and episodes' text was last attempted. */
    public void markEpisodes(long titleId, String language, Instant fetchedAt) {
        jdbc.update("""
                        INSERT INTO title_translation (title_id, language, fetched_at, episodes_fetched_at)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (title_id, language) DO UPDATE SET episodes_fetched_at = EXCLUDED.episodes_fetched_at""",
                titleId, language, Timestamp.from(Instant.EPOCH), Timestamp.from(fetchedAt));
    }

    public void saveSeason(long seasonId, String language, String name, String overview) {
        jdbc.update("""
                        INSERT INTO season_translation (season_id, language, name, overview)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (season_id, language) DO UPDATE SET
                            name = EXCLUDED.name, overview = EXCLUDED.overview""",
                seasonId, language, name, overview);
    }

    public void saveEpisodes(String language, List<EpisodeText> episodes) {
        if (episodes.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                        INSERT INTO episode_translation (episode_id, language, name, overview)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (episode_id, language) DO UPDATE SET
                            name = EXCLUDED.name, overview = EXCLUDED.overview""",
                episodes, episodes.size(), (ps, e) -> {
                    ps.setLong(1, e.episodeId());
                    ps.setString(2, language);
                    ps.setString(3, e.name());
                    ps.setString(4, e.overview());
                });
    }

    /** Keyed by the provider's genre id, which is what a translated detail carries. */
    public void saveGenre(long providerGenreId, String language, String name) {
        jdbc.update("""
                        INSERT INTO genre_translation (genre_id, language, name)
                        SELECT id, ?, ? FROM genre WHERE tmdb_id = ?
                        ON CONFLICT (genre_id, language) DO UPDATE SET name = EXCLUDED.name""",
                language, name, providerGenreId);
    }
}
