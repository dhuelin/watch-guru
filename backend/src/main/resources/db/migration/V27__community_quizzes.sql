-- ---------------------------------------------------------------------------
-- V27: community quizzes (#151): difficulty, ratings, spoiler scope, flags.
-- ---------------------------------------------------------------------------
--
-- Many quizzes per title were possible since V16; this makes the community
-- sort them. The author says how hard a quiz is and, for a series, how far
-- into it the quiz goes. Players who finished it rate it (stars, and how hard
-- it felt) and flag the quiz or one question. Enough flags from different
-- players hide a question, or the whole quiz, without waiting for a moderator
-- (QuizService.QUESTION_HIDE_FLAGS, QUIZ_HIDE_FLAGS); docs/MODERATION.md says
-- how a moderator lifts that.

ALTER TABLE quiz ADD COLUMN difficulty VARCHAR(8) NOT NULL DEFAULT 'MEDIUM';
ALTER TABLE quiz ADD CONSTRAINT quiz_difficulty CHECK (difficulty IN ('EASY', 'MEDIUM', 'HARD'));
-- A series quiz about the first N seasons only; null for the whole series (and films).
ALTER TABLE quiz ADD COLUMN up_to_season INT;
ALTER TABLE quiz ADD CONSTRAINT quiz_up_to_season CHECK (up_to_season IS NULL OR up_to_season BETWEEN 1 AND 100);
ALTER TABLE quiz ADD COLUMN updated_at TIMESTAMPTZ;
-- Hidden by players' flags, until the author or a moderator settles them.
ALTER TABLE quiz ADD COLUMN hidden_at TIMESTAMPTZ;

ALTER TABLE quiz_question ADD COLUMN hidden_at TIMESTAMPTZ;

-- A player's verdict on a quiz they took: either half may be left out.
CREATE TABLE quiz_rating
(
    user_id    BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    quiz_id    BIGINT      NOT NULL REFERENCES quiz (id) ON DELETE CASCADE,
    stars      SMALLINT,
    difficulty VARCHAR(8),
    updated_at TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (user_id, quiz_id),
    CONSTRAINT quiz_rating_stars CHECK (stars IS NULL OR stars BETWEEN 1 AND 5),
    CONSTRAINT quiz_rating_difficulty CHECK (difficulty IS NULL OR difficulty IN ('EASY', 'MEDIUM', 'HARD')),
    CONSTRAINT quiz_rating_something CHECK (stars IS NOT NULL OR difficulty IS NOT NULL)
);

CREATE INDEX idx_quiz_rating_quiz ON quiz_rating (quiz_id);

-- A player's flag on a quiz (question_id null) or on one of its questions.
-- Open until resolved_at is set: by the author changing the question, or by
-- a moderator.
CREATE TABLE quiz_flag
(
    id          BIGSERIAL PRIMARY KEY,
    user_id     BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    quiz_id     BIGINT      NOT NULL REFERENCES quiz (id) ON DELETE CASCADE,
    question_id BIGINT REFERENCES quiz_question (id) ON DELETE CASCADE,
    reason      VARCHAR(16) NOT NULL,
    note        VARCHAR(200),
    created_at  TIMESTAMPTZ NOT NULL,
    resolved_at TIMESTAMPTZ,
    CONSTRAINT quiz_flag_reason CHECK (reason IN ('WRONG_ANSWER', 'UNCLEAR', 'SPOILER', 'OFFENSIVE', 'SPAM',
                                                  'WRONG_TITLE', 'DUPLICATE', 'OTHER'))
);

-- One open flag per player per quiz, and per question.
CREATE UNIQUE INDEX ux_quiz_flag_open_quiz ON quiz_flag (user_id, quiz_id)
    WHERE question_id IS NULL AND resolved_at IS NULL;
CREATE UNIQUE INDEX ux_quiz_flag_open_question ON quiz_flag (user_id, question_id)
    WHERE question_id IS NOT NULL AND resolved_at IS NULL;
CREATE INDEX idx_quiz_flag_quiz ON quiz_flag (quiz_id) WHERE resolved_at IS NULL;
CREATE INDEX idx_quiz_flag_user ON quiz_flag (user_id, created_at);
