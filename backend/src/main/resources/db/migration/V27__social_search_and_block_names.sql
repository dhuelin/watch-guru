-- ---------------------------------------------------------------------------
-- V27: Friends search and the blocked list (#96).
-- ---------------------------------------------------------------------------

-- Search matches the start of any word in a name ("smi" finds "John Smith"),
-- through a full-text index with the 'simple' configuration: no stemming, no
-- stop words, Postgres's own lower-casing for every alphabet, and a prefix
-- query (smi:*) that uses the index whatever plan the statement is given.
CREATE INDEX idx_social_profile_name_words ON social_profile USING gin (to_tsvector('simple', name));

-- Handles are [a-z0-9_] only, so a prefix is a range in byte order:
-- [prefix, prefix || '{'). A range on a "C"-collated index is used by generic
-- plans too, unlike LIKE with a bound parameter on varchar_pattern_ops.
CREATE INDEX idx_social_profile_handle_c ON social_profile ((handle COLLATE "C"));
DROP INDEX idx_social_profile_handle_prefix;
DROP INDEX idx_social_profile_name_prefix;

-- The handle and name of a blocked person as they were when blocked, so the
-- blocked list can still show (and unblock) somebody who has since left
-- Friends. Updated whenever the blocked person's profile is read for the
-- list, kept when it is gone.
ALTER TABLE user_block ADD COLUMN blocked_handle VARCHAR(30);
ALTER TABLE user_block ADD COLUMN blocked_name VARCHAR(50);
UPDATE user_block b SET blocked_handle = p.handle, blocked_name = p.name
FROM social_profile p WHERE p.user_id = b.blocked_id;
