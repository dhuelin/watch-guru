-- ---------------------------------------------------------------------------
-- V23: How far a running sync has got.
-- ---------------------------------------------------------------------------
--
-- A first Plex sync reads years of viewing and takes minutes. The apps show
-- a progress bar from these two while the run's status is RUNNING.
--
-- items_total is null where the source does not say how much there is.

ALTER TABLE sync_run
    ADD COLUMN items_total     INTEGER,
    ADD COLUMN items_processed INTEGER NOT NULL DEFAULT 0;
