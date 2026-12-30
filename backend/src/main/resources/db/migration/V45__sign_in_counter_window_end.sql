-- Sign-in hardening, follow-up (#507).

-- When the counter's window is over, so that a short one can be cleared out
-- then rather than after the longest. Empty in rows from before, and in those
-- the version still running writes during the deploy: they go a day after
-- they began, as until now.
SET LOCAL lock_timeout = '5s';

ALTER TABLE sign_in_counter ADD COLUMN window_end TIMESTAMPTZ;
