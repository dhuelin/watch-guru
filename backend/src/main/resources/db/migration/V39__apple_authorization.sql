-- What revoking Sign in with Apple needs when an account is deleted (#419).
--
-- One row per account and per client the person signed in through: the iOS app
-- and Apple's web sign-in on Android are two clients to Apple, each with its
-- own token. The token itself is sealed in streaming_credential, as every
-- other provider's is; this row only says which one it is. Accounts that last
-- signed in before this table have no row until their next Apple sign-in.
-- The foreign key takes a short lock on app_user: give up rather than let
-- every write to accounts queue behind it.
SET LOCAL lock_timeout = '5s';

CREATE TABLE apple_authorization (
    user_id        BIGINT       NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    client_id      VARCHAR(255) NOT NULL,
    credential_ref VARCHAR(64)  NOT NULL UNIQUE,
    updated_at     TIMESTAMPTZ  NOT NULL,

    PRIMARY KEY (user_id, client_id)
);
