-- ---------------------------------------------------------------------------
-- V13: social profiles, follows, blocks and reports (#90, step 1).
-- ---------------------------------------------------------------------------
--
-- Everything a user has tracked so far is private, and stays that way: nothing
-- in this migration touches an existing account. Taking part is opt-in, and
-- the row in social_profile is the opt-in. No row, no presence: such a user
-- cannot be found, followed or seen by anybody.
--
-- The public face is separate from app_user on purpose. app_user.display_name
-- comes from Apple or Google and is usually the person's legal name; showing
-- that to strangers because they once signed in would be a privacy leak. The
-- social name is chosen here, by the user, for this purpose only.
--
-- Deleting an account deletes the profile, every follow in either direction,
-- every block and any sanction by cascade. Reports survive with the account
-- set to null on whichever side it was: a report the account filed may point
-- at content that still needs dealing with, and the reports about it are the
-- moderation history, which deleting the account must not wipe. They keep the
-- handle and name as they were when reported (docs/PRIVACY.md).

CREATE TABLE social_profile
(
    user_id    BIGINT      NOT NULL PRIMARY KEY REFERENCES app_user (id) ON DELETE CASCADE,
    -- The @name others find and address the user by. Stored lower case, and
    -- unique, so "Walt" and "walt" are the same person.
    handle     VARCHAR(30) NOT NULL,
    name       VARCHAR(50) NOT NULL,
    -- ONLY_ME: not findable, nobody can follow, followers see nothing.
    -- APPROVED: findable; a follow is a request until the user accepts it.
    -- EVERYONE: findable; anybody may follow without asking.
    visibility VARCHAR(16) NOT NULL,
    -- Which version of the community guidelines the user agreed to. Both
    -- stores require users to accept terms before they can post anything
    -- others see; a new version makes the app ask again.
    guidelines_version     INT         NOT NULL,
    guidelines_accepted_at TIMESTAMPTZ NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT social_profile_visibility CHECK (visibility IN ('ONLY_ME', 'APPROVED', 'EVERYONE'))
);

CREATE UNIQUE INDEX ux_social_profile_handle ON social_profile (handle);
-- Search matches on the start of a handle or a name, case-insensitively.
CREATE INDEX idx_social_profile_handle_prefix ON social_profile (handle varchar_pattern_ops);
CREATE INDEX idx_social_profile_name_prefix ON social_profile (lower(name) varchar_pattern_ops);

-- What a moderator has done about a user (docs/MODERATION.md). Kept apart
-- from the profile so that leaving and rejoining does not lift it.
--   hidden_at  the profile is seen by nobody but its owner, whatever its own
--              setting, and the owner cannot reach anybody else: no search,
--              no profiles, no follows, no reports.
--   banned_at  the user may not have a profile at all.
CREATE TABLE social_sanction
(
    user_id    BIGINT       NOT NULL PRIMARY KEY REFERENCES app_user (id) ON DELETE CASCADE,
    hidden_at  TIMESTAMPTZ,
    banned_at  TIMESTAMPTZ,
    note       VARCHAR(500),
    created_at TIMESTAMPTZ  NOT NULL
);

CREATE TABLE follow
(
    follower_id BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    followee_id BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    -- PENDING until an APPROVED account accepts it; EVERYONE accepts at once.
    status      VARCHAR(16) NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL,
    accepted_at TIMESTAMPTZ,
    PRIMARY KEY (follower_id, followee_id),
    CONSTRAINT follow_not_self CHECK (follower_id <> followee_id),
    CONSTRAINT follow_status CHECK (status IN ('PENDING', 'ACCEPTED'))
);

-- Followers and requests are read from the followee's side.
CREATE INDEX idx_follow_followee ON follow (followee_id, status);
-- The daily cap on new follows counts the follower's recent rows.
CREATE INDEX idx_follow_follower_created ON follow (follower_id, created_at);

CREATE TABLE user_block
(
    blocker_id BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    blocked_id BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (blocker_id, blocked_id),
    CONSTRAINT user_block_not_self CHECK (blocker_id <> blocked_id)
);

-- A block hides both people from each other, so it is looked up both ways.
CREATE INDEX idx_user_block_blocked ON user_block (blocked_id);

CREATE TABLE user_report
(
    id          BIGSERIAL PRIMARY KEY,
    reporter_id BIGINT REFERENCES app_user (id) ON DELETE SET NULL,
    reported_id BIGINT REFERENCES app_user (id) ON DELETE SET NULL,
    reason      VARCHAR(32)  NOT NULL,
    note        VARCHAR(500),
    -- What the reported profile said when it was reported. A user who renames
    -- themselves after being reported must not make the report unreadable.
    reported_handle VARCHAR(30) NOT NULL,
    reported_name   VARCHAR(50) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    -- Filled in by a moderator (docs/MODERATION.md).
    resolved_at TIMESTAMPTZ,
    resolution  VARCHAR(500)
);

-- The moderation queue: what is still open, oldest first.
CREATE INDEX idx_user_report_open ON user_report (created_at) WHERE resolved_at IS NULL;
-- The daily cap per reporter, and the foreign keys' work when an account goes.
CREATE INDEX idx_user_report_reporter ON user_report (reporter_id, created_at);
CREATE INDEX idx_user_report_reported ON user_report (reported_id);
-- One open report per person about another: a second is the same complaint.
CREATE UNIQUE INDEX ux_user_report_open_pair ON user_report (reporter_id, reported_id)
    WHERE resolved_at IS NULL;
