-- ---------------------------------------------------------------------------
-- V22: Likes on shared viewings in the Friends feed.
-- ---------------------------------------------------------------------------
--
-- A like is on the newest viewing of a feed card (a film, or the newest
-- episode of a binge). Deleting the viewing, or either account, takes it
-- along; leaving Friends or a block removes it in code.

CREATE TABLE viewing_like
(
    watch_event_id BIGINT      NOT NULL REFERENCES watch_event (id) ON DELETE CASCADE,
    user_id        BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    created_at     TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (watch_event_id, user_id)
);

CREATE INDEX ix_viewing_like_user ON viewing_like (user_id);
