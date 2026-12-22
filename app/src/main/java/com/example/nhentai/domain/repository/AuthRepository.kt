package com.example.nhentai.domain.repository

import com.example.nhentai.domain.model.ApiKeyInfo
import com.example.nhentai.domain.model.AuthSession
import com.example.nhentai.domain.model.AuthState
import com.example.nhentai.domain.model.CurrentUser
import com.example.nhentai.domain.model.NewApiKey
import kotlinx.coroutines.flow.StateFlow

/**
 * Sign-in state, credentials and the account endpoints.
 *
 * Every method returns [Result] rather than throwing, matching the rest of the
 * data layer so the UI has one failure model to render.
 */
interface AuthRepository {

    /**
     * Current sign-in state.
     *
     * Starts as [AuthState.Unknown] and settles once the stored token has been
     * checked, so the UI never flashes a signed-out screen at a signed-in user on
     * launch.
     */
    val authState: StateFlow<AuthState>

    /** True when the current auth state is [AuthState.SignedIn]. */
    fun isSignedIn(): Boolean = authState.value is AuthState.SignedIn

    /**
     * The Turnstile site key to render before a sign-in attempt.
     *
     * Fetched rather than built in: it belongs to the server and can rotate, and a
     * key compiled into the app would silently stop working when it does.
     */
    suspend fun getCaptchaSiteKey(): Result<String>

    /**
     * Loads any stored token and validates it.
     *
     * Called once at startup. A stored token that the server rejects moves the
     * state to [AuthState.Expired] rather than [AuthState.SignedOut], so the UI can
     * distinguish "session ended" from "never signed in".
     */
    suspend fun restoreSession(): Result<Unit>

    /**
     * Signs in, solving proof of work and the captcha first.
     *
     * [captchaToken] is produced by the Turnstile widget; this layer does not
     * render anything, it only consumes the result. Failure carries the server's
     * message when there is one, which is deliberately vague -- the endpoint
     * returns the same error for a bad password, a spent captcha and a failed
     * challenge.
     */
    suspend fun signIn(
        username: String,
        password: String,
        captchaToken: String,
    ): Result<CurrentUser>

    /**
     * Creates an account and signs in with it.
     *
     * Registration is rate limited much more tightly than login (3/hour per IP),
     * so a failure here can be the user having retried too often.
     */
    suspend fun register(
        username: String,
        email: String,
        password: String,
        captchaToken: String,
    ): Result<CurrentUser>

    /**
     * Signs out on this device.
     *
     * The local tokens are cleared even when the server call fails: leaving the
     * user signed in because the network was down would be worse than leaving a
     * session alive server-side until it expires.
     */
    suspend fun signOut(): Result<Unit>

    /** Signs out every device. Requires a working token. */
    suspend fun signOutEverywhere(): Result<Unit>

    /** Devices currently signed in, including this one. */
    suspend fun getSessions(): Result<List<AuthSession>>

    /** Signs one other device out. */
    suspend fun revokeSession(sessionId: String): Result<Unit>

    /** API keys belonging to the account. */
    suspend fun getApiKeys(): Result<List<ApiKeyInfo>>

    /** Creates a key; the returned value carries the secret one time only. */
    suspend fun createApiKey(name: String): Result<NewApiKey>

    suspend fun revokeApiKey(keyId: String): Result<Unit>
}
