-- Wrong sign-up and reset codes per address and day (#404).
--
-- A mailed code allows a few tries, and a new code a few more. Without a
-- count that outlives the codes, asking for code after code would be a
-- fresh start every time. The address is kept as a hash: most addresses
-- that collect wrong codes have no account here. Rows are cleared nightly
-- once their day is over.
CREATE TABLE email_code_guard (
    email_hash   VARCHAR(64) PRIMARY KEY,
    failures     INT         NOT NULL,
    window_start TIMESTAMPTZ NOT NULL
);
