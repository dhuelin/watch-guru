-- ---------------------------------------------------------------------------
-- V26: moderation follow-ups from the Friends review (#96).
-- ---------------------------------------------------------------------------

-- A ban that outlives the account. social_sanction goes with the account by
-- cascade, so a banned user could delete the account, sign in again with the
-- same Apple or Google ID and start clean. When an account with a ban is
-- deleted, a SHA-256 of its sign-in subject (the one last used, "issuer|sub")
-- is kept here instead: a pseudonymised identifier, enough to recognise the
-- same sign-in coming back (docs/PRIVACY.md). Deliberately no moderator note:
-- that is free text which may name people. Kept until a moderator lifts it,
-- and at most two years after the ban, after which it no longer counts and is
-- purged with the next one written.
-- VARCHAR, not CHAR: encode() returns text, and a CHAR column would be cast
-- in every comparison and miss its index.
CREATE TABLE social_ban
(
    subject_hash VARCHAR(64) NOT NULL PRIMARY KEY,
    banned_at    TIMESTAMPTZ NOT NULL
);

CREATE FUNCTION social_keep_ban() RETURNS trigger AS
$$
BEGIN
    IF OLD.auth_subject IS NOT NULL AND EXISTS (
        SELECT 1 FROM social_sanction WHERE user_id = OLD.id AND banned_at IS NOT NULL) THEN
        DELETE FROM social_ban WHERE banned_at < now() - INTERVAL '2 years';
        INSERT INTO social_ban (subject_hash, banned_at)
        SELECT encode(sha256(convert_to(OLD.auth_subject, 'UTF8')), 'hex'), s.banned_at
        FROM social_sanction s WHERE s.user_id = OLD.id
        ON CONFLICT (subject_hash) DO UPDATE SET banned_at = GREATEST(social_ban.banned_at, EXCLUDED.banned_at);
    END IF;
    RETURN OLD;
END;
$$ LANGUAGE plpgsql;

-- BEFORE, so the sanction is still there to read before the cascade.
CREATE TRIGGER app_user_keep_ban
    BEFORE DELETE ON app_user
    FOR EACH ROW EXECUTE FUNCTION social_keep_ban();

-- A handle let go of (profile deleted, account deleted, handle changed) is
-- held for 14 days for its former owner, so nobody can take it over to pass
-- for them, or catch an accept or unfollow meant for them. former_user_id is
-- no foreign key: the hold must outlive a deleted account. One hold per
-- former owner, the newest: otherwise renaming A -> B -> C -> ... would hold
-- every handle passed through. Expired holds are purged as new ones are
-- written.
CREATE TABLE social_handle_hold
(
    handle         VARCHAR(30) NOT NULL PRIMARY KEY,
    former_user_id BIGINT      NOT NULL,
    held_until     TIMESTAMPTZ NOT NULL
);

CREATE FUNCTION social_hold_handle() RETURNS trigger AS
$$
BEGIN
    IF TG_OP = 'DELETE' OR NEW.handle <> OLD.handle THEN
        DELETE FROM social_handle_hold WHERE held_until < now() OR former_user_id = OLD.user_id;
        INSERT INTO social_handle_hold (handle, former_user_id, held_until)
        VALUES (OLD.handle, OLD.user_id, now() + INTERVAL '14 days')
        ON CONFLICT (handle) DO UPDATE SET
            former_user_id = EXCLUDED.former_user_id,
            held_until = EXCLUDED.held_until;
    END IF;
    IF TG_OP = 'DELETE' THEN
        RETURN OLD;
    END IF;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

CREATE TRIGGER social_profile_hold_handle
    AFTER DELETE OR UPDATE OF handle ON social_profile
    FOR EACH ROW EXECUTE FUNCTION social_hold_handle();

-- Every follow or request started, undone or not, for the daily cap. Counting
-- the follow rows still standing let unfollowing free the cap up again.
-- A user's rows older than two days (the cap looks back one) are purged when
-- they next follow somebody.
CREATE TABLE follow_log
(
    follower_id BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    created_at  TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_follow_log_follower ON follow_log (follower_id, created_at);
