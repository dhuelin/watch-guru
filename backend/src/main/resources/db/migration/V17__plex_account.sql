-- ---------------------------------------------------------------------------
-- V17: signing in with Plex, for people without Plex Pass.
--
-- The webhook from V8 stays the preferred way in, because there the user's
-- server calls us and nothing of theirs is stored. But Plex only sends
-- webhooks to Plex Pass subscribers. For everybody else, the user signs in
-- with Plex once and this service reads their own server's history on a
-- schedule, holding a Plex token sealed in streaming_credential exactly like
-- the Trakt token from V9.
--
-- Its own row rather than a second use of 'plex', so the two connections can
-- be made, failed and disconnected independently. Both write the same
-- origin_ref for the same viewing, so having both connected records it once.
-- ---------------------------------------------------------------------------

INSERT INTO streaming_service (slug, name, supports_sync)
VALUES ('plex-account', 'Plex', TRUE)
ON CONFLICT (slug) DO UPDATE SET supports_sync = TRUE;
