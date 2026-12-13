-- ---------------------------------------------------------------------------
-- V33: Two-way Watchlist sync with a provider's watchlist (#305).
-- ---------------------------------------------------------------------------
--
-- One row per linked account that has the switch on (or had it on). The
-- snapshot is the set of titles both sides agreed on after the last sync,
-- as space-separated keys ("m:603 t:1399", TMDB ids): comparing each side
-- with it is what tells an addition on one side from a removal on the other.
-- NULL means never synced, so the next run is a union that removes nothing.
-- Disconnecting the provider turns the switch off and forgets the snapshot
-- (the row stays, so its version keeps rising); deleting the account takes
-- it along through the link.

CREATE TABLE watchlist_sync
(
    linked_account_id BIGINT PRIMARY KEY REFERENCES linked_streaming_account (id) ON DELETE CASCADE,
    enabled           BOOLEAN                     NOT NULL DEFAULT FALSE,
    snapshot          TEXT,
    synced_at         TIMESTAMP(6) WITH TIME ZONE,
    added_here        INTEGER                     NOT NULL DEFAULT 0,
    removed_here      INTEGER                     NOT NULL DEFAULT 0,
    added_there       INTEGER                     NOT NULL DEFAULT 0,
    removed_there     INTEGER                     NOT NULL DEFAULT 0,
    note              TEXT,
    updated_at        TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    -- Optimistic lock: a sync that read the row before the switch was turned
    -- off, or the link disconnected, must not write its result back.
    version           BIGINT                      NOT NULL DEFAULT 0
);
