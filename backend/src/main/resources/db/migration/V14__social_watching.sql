-- ---------------------------------------------------------------------------
-- V14: sharing what one watches with followers (#90, step 2).
-- ---------------------------------------------------------------------------
--
-- Off for everybody until they turn it on. A profile was made on the promise
-- that what its owner watches is not shown to anyone, and that promise holds
-- until they choose otherwise.
--
-- share_watching_since is when it was last turned on. Only what is logged
-- after that is shared: turning it on publishes what one watches from now on,
-- not a history one may have forgotten is in there. Turning it off and on
-- again starts afresh.

ALTER TABLE social_profile
    ADD COLUMN share_watching       BOOLEAN NOT NULL DEFAULT FALSE,
    ADD COLUMN share_watching_since TIMESTAMPTZ;

ALTER TABLE social_profile
    ADD CONSTRAINT social_profile_share_since
        CHECK (NOT share_watching OR share_watching_since IS NOT NULL);
