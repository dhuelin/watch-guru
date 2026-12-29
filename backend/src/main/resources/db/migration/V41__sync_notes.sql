-- What a sync says on a connection, in a form that can be put into words when
-- somebody reads it (#540). The two columns that hold the English sentence
-- stay and are still written: the version before this one reads them, and a
-- note counts only while it says the same as the sentence beside it.
SET LOCAL lock_timeout = '5s';

-- In the order a run that starts takes its locks.
ALTER TABLE sync_run ADD COLUMN error_note TEXT;
ALTER TABLE linked_streaming_account ADD COLUMN last_sync_note TEXT;
