-- TMDB's per-episode label ("standard", "mid_season", "finale"), so Coming up
-- can badge a season finale without guessing from episode counts, which TMDB
-- fills in only as a season's episodes are announced.
ALTER TABLE episode ADD COLUMN episode_type VARCHAR(16);
