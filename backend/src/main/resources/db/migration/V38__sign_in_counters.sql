-- Sign-in hardening, part two (#404, #504).

-- A sign-up or reset code belongs to the app that asked for it. The app
-- sends the SHA-256 of a value it made up with the request, and the value
-- itself with the code. Codes from before this column cannot be used; they
-- last 15 minutes.
ALTER TABLE email_code ADD COLUMN challenge VARCHAR(64);

-- What was counted for an address lately: codes sent, and failed password
-- sign-ins, for the address and for the address together with the client
-- that asked. The key is a hash, since many of these addresses have no
-- account. Rows are cleared by the first nightly cleanup after they are a day old.
CREATE TABLE sign_in_counter (
    counter_key  VARCHAR(64) PRIMARY KEY,
    hits         INT         NOT NULL,
    window_start TIMESTAMPTZ NOT NULL
);

-- email_code_guard (V37) is no longer read or written. It stays, empty,
-- until a later migration, so that a deploy does not take it away from under
-- the version still running.
DELETE FROM email_code_guard;
