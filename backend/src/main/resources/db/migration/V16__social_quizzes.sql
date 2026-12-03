-- ---------------------------------------------------------------------------
-- V16: quizzes about a film or a series, which others take (#90, step 4).
-- ---------------------------------------------------------------------------
--
-- A quiz is about one title, named the way the catalogue's provider names it
-- (title_type, tmdb_id) rather than by the local title row: the quizzes the
-- service ships with (official_key set, author_id null) exist before anybody
-- has opened the title they are about. title_name is the name to show until
-- the title is in the local catalogue.
--
-- Questions are multiple choice and nothing else: two to four options, one of
-- them right. Free text a moderator would have to read answer by answer is
-- left out on purpose; what users write here is the question and the options,
-- all checked by the content filter when saved.
--
-- Quizzes written by users are deleted with their author's Friends profile
-- (SocialStore.deleteProfile) and with the account (cascade). A moderator
-- takes one down by setting removed_at, which keeps it as evidence.

CREATE TABLE quiz
(
    id           BIGSERIAL PRIMARY KEY,
    author_id    BIGINT REFERENCES app_user (id) ON DELETE CASCADE,
    -- Set on the quizzes the service ships with: the key in
    -- social/quizzes/official.json they are kept in step with.
    official_key VARCHAR(64),
    title_type   VARCHAR(16)  NOT NULL,
    tmdb_id      BIGINT       NOT NULL,
    title_name   VARCHAR(300) NOT NULL,
    language     VARCHAR(8)   NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL,
    removed_at   TIMESTAMPTZ,
    CONSTRAINT quiz_title_type CHECK (title_type IN ('MOVIE', 'TV_SERIES')),
    -- One or the other: written by somebody, or shipped by the service.
    CONSTRAINT quiz_origin CHECK ((author_id IS NULL) <> (official_key IS NULL))
);

CREATE UNIQUE INDEX ux_quiz_official ON quiz (official_key) WHERE official_key IS NOT NULL;
-- The quizzes about one title, on its page.
CREATE INDEX idx_quiz_title ON quiz (title_type, tmdb_id);
-- An author's own, and the daily cap.
CREATE INDEX idx_quiz_author ON quiz (author_id, created_at);

CREATE TABLE quiz_question
(
    id        BIGSERIAL PRIMARY KEY,
    quiz_id   BIGINT        NOT NULL REFERENCES quiz (id) ON DELETE CASCADE,
    position  INT           NOT NULL,
    text      VARCHAR(200)  NOT NULL,
    options   VARCHAR(80)[] NOT NULL,
    correct   SMALLINT      NOT NULL,
    CONSTRAINT quiz_question_options CHECK (cardinality(options) BETWEEN 2 AND 4),
    CONSTRAINT quiz_question_correct CHECK (correct >= 0 AND correct < cardinality(options)),
    CONSTRAINT quiz_question_position UNIQUE (quiz_id, position)
);

-- A person's first go at a quiz: the honest score, and the one that counts.
-- Trying again shows the answers again but does not change it.
CREATE TABLE quiz_attempt
(
    user_id    BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    quiz_id    BIGINT      NOT NULL REFERENCES quiz (id) ON DELETE CASCADE,
    score      INT         NOT NULL,
    total      INT         NOT NULL,
    created_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, quiz_id)
);

-- How many took a quiz and how they did, for its card.
CREATE INDEX idx_quiz_attempt_quiz ON quiz_attempt (quiz_id);

-- A report can now be about a quiz too, keeping what it said.
ALTER TABLE user_report DROP CONSTRAINT user_report_subject;
ALTER TABLE user_report ADD CONSTRAINT user_report_subject
    CHECK (subject IN ('PROFILE', 'RECOMMENDATION', 'QUIZ'));
ALTER TABLE user_report ALTER COLUMN content TYPE VARCHAR(4000);
-- One open report per person per quiz: content starts "quiz <id> on ...".
CREATE UNIQUE INDEX ux_user_report_open_quiz ON user_report (reporter_id, split_part(content, ' on ', 1))
    WHERE subject = 'QUIZ' AND resolved_at IS NULL;
