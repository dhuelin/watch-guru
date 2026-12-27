package dev.huelin.watchguru.api.apis

import dev.huelin.watchguru.api.infrastructure.CollectionFormats.*
import retrofit2.http.*
import retrofit2.Response
import okhttp3.RequestBody
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import dev.huelin.watchguru.api.models.ExchangeToken
import dev.huelin.watchguru.api.models.PasswordCredentials
import dev.huelin.watchguru.api.models.PasswordReset
import dev.huelin.watchguru.api.models.PasswordResetRequest
import dev.huelin.watchguru.api.models.RefreshSession
import dev.huelin.watchguru.api.models.SessionResponse
import dev.huelin.watchguru.api.models.VerifyEmail

interface AuthenticationApi {
    /**
     * POST api/v1/auth/session
     * Exchange a provider ID token for a session
     * Verifies the provider&#39;s ID token and returns an access token and a refresh token issued by this service. Provisions the account on first use. The token must carry the SHA-256 (lowercase hex) of the nonce sent alongside it, and each token can be exchanged only once.
     * Responses:
     *  - 200: OK
     *
     * @param exchangeToken 
     * @return [SessionResponse]
     */
    @POST("api/v1/auth/session")
    suspend fun createSession(@Body exchangeToken: ExchangeToken): Response<SessionResponse>

    /**
     * POST api/v1/auth/logout
     * Revoke a session
     * Revokes the refresh token and every token descended from the same sign-in. Succeeds even if the token was already invalid.
     * Responses:
     *  - 200: OK
     *
     * @param refreshSession 
     * @return [Unit]
     */
    @POST("api/v1/auth/logout")
    suspend fun endSession(@Body refreshSession: RefreshSession): Response<Unit>

    /**
     * POST api/v1/auth/refresh
     * Exchange a refresh token for a new session
     * Rotates the refresh token. The presented token is invalidated. Presenting it again within a short time, for an answer that was lost, returns a new pair; presenting it later, or after the session has moved on, revokes the entire session. Only a 401 means the session has ended.
     * Responses:
     *  - 200: OK
     *
     * @param refreshSession 
     * @return [SessionResponse]
     */
    @POST("api/v1/auth/refresh")
    suspend fun refreshSession(@Body refreshSession: RefreshSession): Response<SessionResponse>

    /**
     * POST api/v1/auth/password/reset
     * Mail a code to set a new password
     * Mails a six-digit code if the address has an account. Answers 202 either way.
     * Responses:
     *  - 200: OK
     *
     * @param passwordResetRequest 
     * @return [Unit]
     */
    @POST("api/v1/auth/password/reset")
    suspend fun requestPasswordReset(@Body passwordResetRequest: PasswordResetRequest): Response<Unit>

    /**
     * POST api/v1/auth/password/reset/confirm
     * Set a new password with the mailed code
     * Sets the password, signs out every other session of the account, and returns a new session. Also how an Apple or Google account adds a password.
     * Responses:
     *  - 200: OK
     *
     * @param passwordReset 
     * @return [SessionResponse]
     */
    @POST("api/v1/auth/password/reset/confirm")
    suspend fun resetPassword(@Body passwordReset: PasswordReset): Response<SessionResponse>

    /**
     * POST api/v1/auth/password/session
     * Sign in with email and password
     * Returns a session. A wrong password and an unknown address are the same 401 (code invalid_credentials); 10 failures for one address pause it for 15 minutes.
     * Responses:
     *  - 200: OK
     *
     * @param passwordCredentials 
     * @return [SessionResponse]
     */
    @POST("api/v1/auth/password/session")
    suspend fun signInWithPassword(@Body passwordCredentials: PasswordCredentials): Response<SessionResponse>

    /**
     * POST api/v1/auth/password/sign-up
     * Mail a code to finish signing up with email and password
     * Checks the password (8 or more characters) and mails a six-digit code to the address, in the language of Accept-Language. Answers 202 whether or not the address already has an account.
     * Responses:
     *  - 200: OK
     *
     * @param passwordCredentials 
     * @return [Unit]
     */
    @POST("api/v1/auth/password/sign-up")
    suspend fun signUpWithPassword(@Body passwordCredentials: PasswordCredentials): Response<Unit>

    /**
     * POST api/v1/auth/password/verify
     * Finish signing up with the mailed code
     * Creates the account, or adds the password to an existing account with the same address, and returns a session. Send the password the sign-up was started with: the code is checked together with it. The code works for 15 minutes and 5 tries; wrong codes are limited per address.
     * Responses:
     *  - 200: OK
     *
     * @param verifyEmail 
     * @return [SessionResponse]
     */
    @POST("api/v1/auth/password/verify")
    suspend fun verifyEmail(@Body verifyEmail: VerifyEmail): Response<SessionResponse>

}
