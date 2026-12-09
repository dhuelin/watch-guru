-- ---------------------------------------------------------------------------
-- V20: "Favourite four" on the profile.
-- ---------------------------------------------------------------------------
--
-- Up to four titles a user picks to stand for their taste, in the order they
-- chose. Replaced as a whole on every save, so the position is simply the
-- index in that list. Deleting a title or the account takes its rows along.

CREATE TABLE favourite_title
(
    user_id  BIGINT   NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    position SMALLINT NOT NULL,
    title_id BIGINT   NOT NULL REFERENCES title (id) ON DELETE CASCADE,
    PRIMARY KEY (user_id, position),
    CONSTRAINT uq_favourite_title UNIQUE (user_id, title_id),
    CONSTRAINT ck_favourite_title_position CHECK (position BETWEEN 0 AND 3)
);
