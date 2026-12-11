-- ---------------------------------------------------------------------------
-- V32: a public web page for a profile (#258).
-- ---------------------------------------------------------------------------
--
-- A page on the open web can be found by anyone, search engines included,
-- which goes further than being findable in the app. So it is its own
-- choice, off for everybody until they turn it on; no existing profile
-- appears on the web because of this migration. A profile seen only by its
-- owner never has a page, whatever this says (SocialService enforces it).

ALTER TABLE social_profile
    ADD COLUMN web_profile BOOLEAN NOT NULL DEFAULT FALSE;
