-- ---------------------------------------------------------------------------
-- V27: Friends search and the blocked list (#160, part of #96).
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

-- The handle and name a blocked person had when they left Friends, written
-- only then (SocialStore.deleteProfile), so the people who blocked them can
-- still see and undo that block. Nothing is copied while the profile exists.
-- Blocks of people who left before this migration have no copy and stay
-- hidden, as before.
ALTER TABLE user_block ADD COLUMN blocked_handle VARCHAR(30);
ALTER TABLE user_block ADD COLUMN blocked_name VARCHAR(50);
