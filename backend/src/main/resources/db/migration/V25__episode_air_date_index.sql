-- Coming up reads a library's episodes by air date for a window of days.
CREATE INDEX idx_episode_title_air_date ON episode (title_id, air_date);
