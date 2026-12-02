-- ---------------------------------------------------------------------------
-- V12: the catalogue's own text in languages other than the canonical one.
-- ---------------------------------------------------------------------------
--
-- The catalogue is shared: one row per title, season and episode, read by
-- every user. Its text (names, overviews, taglines) is fetched from TMDB in the
-- server's default language and stays that way. A user whose app runs in
-- another language gets an overlay from these tables, filled the first time
-- somebody opens a title in that language.
--
-- Kept beside the canonical rows rather than replacing them because the
-- canonical text is what everything language-neutral matches on: imports find
-- "Breaking Bad" by its English name, and a German import of the same series
-- must not rename it for everybody else.
--
-- A column is null where TMDB has no translation, and the reader falls back to
-- the canonical value. TMDB answers a missing overview with an empty string,
-- which is stored as null for the same reason: "no German plot summary" should
-- show the English one, not a blank.
--
-- language is an ISO 639-1 code, lower case: "de", not "de-DE". The apps ship
-- one German, and TMDB holds most of its translations per language rather than
-- per country.

CREATE TABLE title_translation
(
    title_id      BIGINT       NOT NULL REFERENCES title (id) ON DELETE CASCADE,
    language      VARCHAR(8)   NOT NULL,
    primary_title VARCHAR(512),
    tagline       VARCHAR(512),
    overview      TEXT,
    fetched_at    TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    PRIMARY KEY (title_id, language)
);

CREATE TABLE season_translation
(
    season_id BIGINT       NOT NULL REFERENCES season (id) ON DELETE CASCADE,
    language  VARCHAR(8)   NOT NULL,
    name      VARCHAR(512),
    overview  TEXT,
    PRIMARY KEY (season_id, language)
);

-- title_id is the episode's own, repeated so that every translated episode of
-- a series can be read in one indexed query: an episode list or an Up Next
-- row knows its series, and joining through season for every row would cost
-- the same lookup a second time.
CREATE TABLE episode_translation
(
    episode_id BIGINT       NOT NULL REFERENCES episode (id) ON DELETE CASCADE,
    language   VARCHAR(8)   NOT NULL,
    title_id   BIGINT       NOT NULL REFERENCES title (id) ON DELETE CASCADE,
    name       VARCHAR(512),
    overview   TEXT,
    PRIMARY KEY (episode_id, language)
);

CREATE INDEX idx_episode_translation_title ON episode_translation (title_id, language);

CREATE TABLE genre_translation
(
    genre_id BIGINT       NOT NULL REFERENCES genre (id) ON DELETE CASCADE,
    language VARCHAR(8)   NOT NULL,
    name     VARCHAR(128) NOT NULL,
    PRIMARY KEY (genre_id, language)
);
