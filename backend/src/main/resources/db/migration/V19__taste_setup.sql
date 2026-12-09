-- ---------------------------------------------------------------------------
-- V19: the swipe-based taste setup (#120).
-- ---------------------------------------------------------------------------
--
-- A new account sorts a deck of titles into seen, want to watch, not
-- interested and don't know. Seen and want go into the library as ordinary
-- watchlist items; this table remembers every verdict so the deck learns from
-- it and does not show the same card again too soon.
--
-- "Not interested" is deliberately not permanent: the card only stays out of
-- the deck for a cool-down (TasteService) and nothing outside the deck reads
-- this table, so search, trending and title pages always show every title.

CREATE TABLE taste_swipe
(
    user_id         BIGINT       NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    title_type      VARCHAR(16)  NOT NULL,
    tmdb_id         BIGINT       NOT NULL,
    verdict         VARCHAR(16)  NOT NULL,
    -- The provider genre ids the card had, comma separated. Kept so the
    -- taste can be rebuilt without asking the provider about every swipe.
    genre_ids       VARCHAR(128) NOT NULL DEFAULT '',
    -- For "Because you liked ..." on later cards.
    title           VARCHAR(300),
    -- How often this title was rejected; each time doubles the cool-down.
    times_rejected  INT          NOT NULL DEFAULT 0,
    -- The library entry this swipe created, so undo can take it back. Null
    -- when the title was already in the library or nothing was added.
    created_item_id BIGINT       REFERENCES watchlist_item (id) ON DELETE SET NULL,
    swiped_at       TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (user_id, title_type, tmdb_id),
    CONSTRAINT ck_taste_swipe_type CHECK (title_type IN ('MOVIE', 'TV_SERIES')),
    CONSTRAINT ck_taste_swipe_verdict CHECK (verdict IN ('SEEN', 'WANT', 'NOT_INTERESTED', 'SKIP'))
);

CREATE INDEX idx_taste_swipe_recent ON taste_swipe (user_id, swiped_at DESC);

CREATE TABLE taste_profile
(
    user_id      BIGINT      PRIMARY KEY REFERENCES app_user (id) ON DELETE CASCADE,
    -- SERIES, MOVIES or BOTH, from the quick picks.
    kinds        VARCHAR(8)  NOT NULL DEFAULT 'BOTH',
    -- Quick-pick genre keys (TasteGenre), comma separated.
    genres       VARCHAR(256) NOT NULL DEFAULT '',
    -- When the person finished or skipped the setup. Null means the apps
    -- show it after sign-in.
    onboarded_at TIMESTAMPTZ,
    CONSTRAINT ck_taste_profile_kinds CHECK (kinds IN ('SERIES', 'MOVIES', 'BOTH'))
);

-- Accounts that exist already have a library and know the app: they are not
-- sent through a first-launch setup. They can open it from Profile.
INSERT INTO taste_profile (user_id, onboarded_at)
SELECT id, now() FROM app_user;
