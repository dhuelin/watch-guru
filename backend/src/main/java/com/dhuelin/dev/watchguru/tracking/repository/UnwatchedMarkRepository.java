package com.dhuelin.dev.watchguru.tracking.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;

/**
 * What a person deliberately unwatched, so a sync does not bring it back (#187).
 *
 * <p>One row per episode (or film), holding the latest moment it was
 * unwatched. A viewing from before that moment is the one the person removed;
 * a viewing after it is a new one and counts.
 */
@Repository
public class UnwatchedMarkRepository {

    private final JdbcTemplate jdbc;

    public UnwatchedMarkRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Remembers that the episode (or, with a null episode, the film) was unwatched now. */
    public void mark(Long userId, Long titleId, Long episodeId, Instant at) {
        jdbc.update("""
                INSERT INTO unwatched_mark (user_id, title_id, episode_id, unwatched_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (user_id, title_id, (COALESCE(episode_id, 0)))
                DO UPDATE SET unwatched_at = GREATEST(unwatched_mark.unwatched_at, EXCLUDED.unwatched_at)
                """, userId, titleId, episodeId, Timestamp.from(at));
    }

    /** Whether a viewing at this moment is one the person removed. */
    public boolean removed(Long userId, Long titleId, Long episodeId, Instant watchedAt) {
        Boolean found = jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM unwatched_mark
                               WHERE user_id = ? AND title_id = ?
                                 AND COALESCE(episode_id, 0) = COALESCE(?, 0)
                                 AND unwatched_at >= ?)
                """, Boolean.class, userId, titleId, episodeId, Timestamp.from(watchedAt));
        return Boolean.TRUE.equals(found);
    }
}
