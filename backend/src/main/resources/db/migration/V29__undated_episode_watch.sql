-- An episode can be ticked without a date (#168): setting a series to
-- Watched marks its episodes as seen at some unknown time, so they count for
-- progress and Up Next but not for history, stats or the Friends feed (which
-- read watch_event, where no row is written for them).
ALTER TABLE episode_watch ALTER COLUMN watched_at DROP NOT NULL;
ALTER TABLE episode_watch ALTER COLUMN watched_at DROP DEFAULT;
