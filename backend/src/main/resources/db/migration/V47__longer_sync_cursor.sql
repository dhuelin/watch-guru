-- Waits at most 5 s for a query on the table, so that it never holds the others up for long.
SET LOCAL lock_timeout = '5s';

-- A Plex cursor holds an entry for each server, about 55 characters, and
-- since #501 how long the sync has been waiting for the catalogue: five
-- servers did not fit in 255. A longer limit only changes the definition;
-- no row is rewritten.
ALTER TABLE linked_streaming_account ALTER COLUMN last_sync_cursor TYPE VARCHAR(2000);
