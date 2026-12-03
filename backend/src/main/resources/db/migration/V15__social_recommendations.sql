-- ---------------------------------------------------------------------------
-- V15: recommending a title to someone, with a note (#90, step 3).
-- ---------------------------------------------------------------------------
--
-- A recommendation goes from a person to one of their own followers: someone
-- who chose to hear from them. Nobody can be sent anything by a stranger, so
-- there is no inbox to spam and nothing to filter but the note.
--
-- It is the recipient's to keep or dismiss. Dismissing hides it rather than
-- deleting it, so the sender cannot send the same title again at once and
-- the daily cap still counts it. Leaving Friends, on either side
-- (SocialStore.deleteProfile), a block between the two (SocialStore.block),
-- and deleting the account (cascade) delete it.

CREATE TABLE recommendation
(
    id           BIGSERIAL PRIMARY KEY,
    sender_id    BIGINT       NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    recipient_id BIGINT       NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    title_id     BIGINT       NOT NULL REFERENCES title (id) ON DELETE CASCADE,
    -- Optional, filtered when sent, one line in the app.
    note         VARCHAR(200),
    created_at   TIMESTAMPTZ  NOT NULL,
    -- Set when the recipient opens their recommendations, for the badge.
    seen_at      TIMESTAMPTZ,
    dismissed_at TIMESTAMPTZ,
    CONSTRAINT recommendation_not_self CHECK (sender_id <> recipient_id)
);

-- The same title to the same person once, dismissed or not.
CREATE UNIQUE INDEX ux_recommendation_once ON recommendation (sender_id, recipient_id, title_id);
-- The inbox, newest first, and the unseen count.
CREATE INDEX idx_recommendation_recipient ON recommendation (recipient_id, created_at DESC);
-- The daily cap counts the sender's recent rows.
CREATE INDEX idx_recommendation_sender ON recommendation (sender_id, created_at);

-- A report can now be about a recommendation as well as a profile. It keeps
-- what the recommendation said, as it keeps the profile's name: the sender
-- or the recipient may delete it before a moderator reads the report.
ALTER TABLE user_report ADD COLUMN subject VARCHAR(16) NOT NULL DEFAULT 'PROFILE';
ALTER TABLE user_report ADD COLUMN content VARCHAR(500);
ALTER TABLE user_report ADD CONSTRAINT user_report_subject CHECK (subject IN ('PROFILE', 'RECOMMENDATION'));

-- One open report per person about another's profile, as before. Reports of
-- recommendations are not limited that way: each keeps what one
-- recommendation said, and a second must not be dropped because the first is
-- still open. The daily cap on reports bounds them.
DROP INDEX ux_user_report_open_pair;
CREATE UNIQUE INDEX ux_user_report_open_pair ON user_report (reporter_id, reported_id)
    WHERE resolved_at IS NULL AND subject = 'PROFILE';
