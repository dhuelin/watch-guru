-- ---------------------------------------------------------------------------
-- V35: When the owner last looked at the likes on their viewings (#186).
-- ---------------------------------------------------------------------------
--
-- Likes made after it count on the Friends badge. Existing profiles start
-- now, so nobody opens the app to a badge for every like they ever had.

ALTER TABLE social_profile
    ADD COLUMN likes_seen_at TIMESTAMPTZ NOT NULL DEFAULT now();
