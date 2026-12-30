-- Two look-ups that read a whole table (#479).
SET LOCAL lock_timeout = '5s';

-- Every library entry that goes (removed, or with its account) clears itself
-- from the taste swipe that made it.
CREATE INDEX idx_taste_swipe_created_item ON taste_swipe (created_item_id) WHERE created_item_id IS NOT NULL;

-- Each start closes the runs the last process left open.
CREATE INDEX idx_sync_run_running ON sync_run (id) WHERE status = 'RUNNING';
