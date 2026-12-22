-- Sign in with email and password (#213).

-- A password for an account. One per account, gone with it.
CREATE TABLE password_credential (
    user_id       BIGINT PRIMARY KEY REFERENCES app_user (id) ON DELETE CASCADE,
    password_hash VARCHAR(100) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);

-- A six-digit code mailed to an address: to finish signing up (the chosen
-- password waits here, hashed, until the address is proven) or to set a new
-- password. Short-lived, a few tries, and only its hash is kept.
CREATE TABLE email_code (
    id            BIGSERIAL PRIMARY KEY,
    email         VARCHAR(320) NOT NULL,
    purpose       VARCHAR(16)  NOT NULL,
    code_hash     VARCHAR(64)  NOT NULL,
    salt          VARCHAR(32)  NOT NULL,
    password_hash VARCHAR(100),
    attempts      INT          NOT NULL DEFAULT 0,
    expires_at    TIMESTAMPTZ  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL
);

CREATE INDEX idx_email_code_email ON email_code (email, purpose, created_at);
