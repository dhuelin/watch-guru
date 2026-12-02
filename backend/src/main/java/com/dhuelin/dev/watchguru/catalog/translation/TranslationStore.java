package com.dhuelin.dev.watchguru.catalog.translation;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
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
 */
@Repository
public class TranslationStore {

    /** Text for one title. Any field may be null: the provider had none. */
    public record TitleText(String name, String tagline, String overview, Instant fetchedAt) {
    }

    /** Text for one season or episode. */
    public record Text(String name, String overview) {
    }

    /** An episode's translation, keyed for writing. */
    public record EpisodeText(long episodeId, String name, String overview) {
    }

    private final JdbcTemplate jdbc;

    public TranslationStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<TitleText> title(long titleId, String language) {
        return jdbc.query("""
                        SELECT primary_title, tagline, overview, fetched_at
                        FROM title_translation WHERE title_id = ? AND language = ?""",
                (rs, n) -> new TitleText(rs.getString(1), rs.getString(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant()),
                titleId, language).stream().findFirst();
    }

    public Map<Long, Text> seasons(long titleId, String language) {
        Map<Long, Text> out = new HashMap<>();
        jdbc.query("""
                        SELECT st.season_id, st.name, st.overview
                        FROM season_translation st JOIN season s ON s.id = st.season_id
                        WHERE s.title_id = ? AND st.language = ?""",
                rs -> {
                    out.put(rs.getLong(1), new Text(rs.getString(2), rs.getString(3)));
                },
                titleId, language);
        return out;
    }

    public Map<Long, Text> episodes(long titleId, String language) {
        Map<Long, Text> out = new HashMap<>();
        jdbc.query("""
                        SELECT episode_id, name, overview
                        FROM episode_translation WHERE title_id = ? AND language = ?""",
                rs -> {
                    out.put(rs.getLong(1), new Text(rs.getString(2), rs.getString(3)));
                },
                titleId, language);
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

    /** A stored episode: its id and its canonical name. */
    public record StoredEpisode(long id, String name) {
    }

    /** One season's episodes by episode number. */
    public Map<Integer, StoredEpisode> episodes(long seasonId) {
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

    public void saveSeason(long seasonId, String language, String name, String overview) {
        jdbc.update("""
                        INSERT INTO season_translation (season_id, language, name, overview)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT (season_id, language) DO UPDATE SET
                            name = EXCLUDED.name, overview = EXCLUDED.overview""",
                seasonId, language, name, overview);
    }

    public void saveEpisodes(long titleId, String language, List<EpisodeText> episodes) {
        if (episodes.isEmpty()) {
            return;
        }
        jdbc.batchUpdate("""
                        INSERT INTO episode_translation (episode_id, language, title_id, name, overview)
                        VALUES (?, ?, ?, ?, ?)
                        ON CONFLICT (episode_id, language) DO UPDATE SET
                            name = EXCLUDED.name, overview = EXCLUDED.overview""",
                episodes, episodes.size(), (ps, e) -> {
                    ps.setLong(1, e.episodeId());
                    ps.setString(2, language);
                    ps.setLong(3, titleId);
                    ps.setString(4, e.name());
                    ps.setString(5, e.overview());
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
