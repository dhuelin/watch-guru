-- Trakt signs users in with PKCE and issues new applications no client secret
-- (#556). The verifier of an authorisation in progress stays on the server,
-- with its state, until the state is redeemed or expires.
ALTER TABLE oauth_state ADD COLUMN code_verifier VARCHAR(128);
