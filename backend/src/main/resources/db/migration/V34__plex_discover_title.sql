-- ---------------------------------------------------------------------------
-- V34: Which film or series a Plex Discover id is (#307).
-- ---------------------------------------------------------------------------
--
-- Plex's watchlist names titles by Plex's own id (ratingKey, the same for
-- every Plex account), and only a separate metadata call tells which TMDB
-- title that is. Every answer is kept here, shared by everybody, so a
-- watchlist is looked up once rather than on every sync, and adding a title
-- to Plex can find its id without searching again. tmdb_id NULL: Plex knows
-- no TMDB id for it (looked at again after checked_at ages).

CREATE TABLE plex_discover_title
(
    rating_key VARCHAR(64) PRIMARY KEY,
    title_type VARCHAR(20),
    tmdb_id    BIGINT,
    checked_at TIMESTAMP(6) WITH TIME ZONE NOT NULL
);

CREATE INDEX idx_plex_discover_title_tmdb ON plex_discover_title (title_type, tmdb_id);
