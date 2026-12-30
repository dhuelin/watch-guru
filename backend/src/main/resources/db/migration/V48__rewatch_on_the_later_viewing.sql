-- Gives up when it has waited 5 s for a row somebody is changing; the deploy can then be run again.
SET LOCAL lock_timeout = '5s';

-- "Rewatch" stands on every viewing of a film or an episode but the first by
-- date (#509). A history that arrived newest first had it the other way
-- round. Only the rows that are wrong are written.
UPDATE watch_event
SET rewatch = ordered.later
FROM (
    SELECT id, row_number() OVER (
        PARTITION BY user_id, title_id, episode_id
        ORDER BY watched_at, id) > 1 AS later
    FROM watch_event
) ordered
WHERE ordered.id = watch_event.id
  AND watch_event.rewatch <> ordered.later;
