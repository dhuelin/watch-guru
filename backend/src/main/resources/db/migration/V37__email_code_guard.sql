-- Wrong sign-up and reset codes per address and day (#404).
--
-- The address is kept as a hash. Rows are cleared nightly once their day
-- is over.
CREATE TABLE email_code_guard (
    email_hash   VARCHAR(64) PRIMARY KEY,
    failures     INT         NOT NULL,
    window_start TIMESTAMPTZ NOT NULL
);
