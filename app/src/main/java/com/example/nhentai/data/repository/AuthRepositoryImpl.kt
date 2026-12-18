package com.example.nhentai.data.repository

import com.example.nhentai.data.local.AuthTokenStore
import com.example.nhentai.data.local.AuthTokens
import com.example.nhentai.data.local.CachedUser
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.NhentaiApi
import com.example.nhentai.data.remote.apiCall
import com.example.nhentai.data.remote.dto.LoginRequestDto
import com.example.nhentai.data.remote.dto.LogoutRequestDto
import com.example.nhentai.data.remote.dto.RefreshRequestDto
import com.example.nhentai.data.remote.dto.RegisterRequestDto
import com.example.nhentai.data.remote.dto.TokenResponseDto
import com.example.nhentai.data.remote.pow.PowSolver
import com.example.nhentai.data.session.SessionEvent
import com.example.nhentai.data.session.SessionEvents
import com.example.nhentai.domain.model.ApiKeyInfo
import com.example.nhentai.domain.model.AuthSession
import com.example.nhentai.domain.model.AuthState
import com.example.nhentai.domain.model.CurrentUser
import com.example.nhentai.domain.model.NewApiKey
import com.example.nhentai.domain.repository.AuthRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default [AuthRepository].
 *
 * Owns the whole sign-in sequence: obtain a challenge, solve it, post the
 * credentials, persist the tokens. Keeping that here rather than in a ViewModel
 * means the flow is the same everywhere it is needed and can be tested without
 * a UI.
 */
@Singleton
class AuthRepositoryImpl @Inject constructor(
    private val api: NhentaiApi,
    private val tokenStore: AuthTokenStore,
    private val powSolver: PowSolver,
    private val sessionEvents: SessionEvents,
) : AuthRepository {

    private val _authState = MutableStateFlow<AuthState>(AuthState.Unknown)
    override val authState: StateFlow<AuthState> = _authState.asStateFlow()

    /**
     * Guards the refresh path.
     *
     * Several requests can fail with 401 at once; without this they would each
     * start a refresh, and since the server rotates the refresh token, all but one
     * would be wasted -- and a couple could race and invalidate each other.
     */
    private val refreshMutex = Mutex()

    /**
     * Restores the signed-in account from storage.
     *
     * # Why this does not touch the network
     *
     * It used to call `GET /user` and treat the result as the source of truth. Two
     * things were wrong with that: a cold start could not show the account until
     * the request came back, and an offline launch was classified as *signed out*,
     * silently discarding a perfectly valid stored credential.
     *
     * Instead the cached account is trusted until the server says otherwise. The
     * tokens carry no expiry, so "is this still valid" cannot be answered locally
     * anyway -- and it does not need to be answered until the user does something
     * that requires the credential. [refreshTokens] handles expiry at that point,
     * driven by an actual 401 rather than by a guess at launch.
     *
     * A stored token with no cached user (an interrupted sign-in, or a state left
     * by an older build) is treated as signed out: there is nothing to render.
     */
    override suspend fun restoreSession(): Result<Unit> {
        val tokens = tokenStore.current()
        val user = tokenStore.currentUser()

        _authState.value = if (tokens != null && user != null) {
            AuthState.SignedIn(user.toDomain())
        } else {
            AuthState.SignedOut
        }

        return Result.success(Unit)
    }

    /**
     * Re-reads the account from the server and updates the cache.
     *
     * Separate from [restoreSession] so it can run in the background after the UI
     * has already rendered the cached account. A 401 here is authoritative: the
     * stored credential really is dead, so the state moves to
     * [AuthState.Expired]. A network failure is *not* authoritative and leaves the
     * signed-in state alone -- the user is still signed in, the app just cannot
     * confirm it right now.
     */
    internal suspend fun refreshUser(): Result<CurrentUser> {
        if (tokenStore.current() == null) {
            _authState.value = AuthState.SignedOut
            return Result.failure(ApiException.Unauthorized(401, "Not signed in"))
        }

        return apiCall { api.getCurrentUser() }.fold(
            onSuccess = { dto ->
                val user = CurrentUser(
                    id = dto.id,
                    username = dto.username,
                    slug = dto.slug,
                    avatarUrl = dto.avatarUrl,
                )
                tokenStore.saveUser(
                    CachedUser(
                        id = dto.id,
                        username = dto.username,
                        slug = dto.slug,
                        avatarUrl = dto.avatarUrl,
                    ),
                )
                _authState.value = AuthState.SignedIn(user)
                Result.success(user)
            },
            onFailure = { error ->
                if (error is ApiException.Unauthorized) {
                    expireSession()
                }
                // Everything else leaves the state untouched on purpose.
                Result.failure(error)
            },
        )
    }

    /**
     * Marks the session dead and tells the UI, wherever it happens to be.
     *
     * Both halves matter: the state drives what Settings renders, the event drives
     * the message the user sees on the screen they are actually looking at.
     */
    private fun expireSession() {
        if (_authState.value is AuthState.Expired) return
        _authState.value = AuthState.Expired
        sessionEvents.emit(SessionEvent.Expired)
    }

    override suspend fun signIn(
        username: String,
        password: String,
        captchaToken: String,
    ): Result<CurrentUser> = authenticate("login") { challenge, nonce ->
        api.login(
            LoginRequestDto(
                username = username,
                password = password,
                powChallenge = challenge,
                powNonce = nonce,
                captchaResponse = captchaToken,
            ),
        )
    }

    override suspend fun register(
        username: String,
        email: String,
        password: String,
        captchaToken: String,
    ): Result<CurrentUser> = authenticate("register") { challenge, nonce ->
        api.register(
            RegisterRequestDto(
                username = username,
                email = email,
                password = password,
                powChallenge = challenge,
                powNonce = nonce,
                captchaResponse = captchaToken,
            ),
        )
    }

    /**
     * Shared tail of login and registration.
     *
     * Both are the same three steps -- fetch a challenge, solve it, post the
     * credentials -- differing only in the body, so [send] supplies that.
     *
     * The solver runs *before* the request, which means the challenge can go stale
     * while hashing on a slow device. That is accepted: difficulties observed in
     * practice solve in well under a second, and re-solving on failure would mean
     * distinguishing "challenge expired" from "wrong password", which the uniform
     * error response does not allow.
     */
    private suspend fun authenticate(
        action: String,
        send: suspend (challenge: String, nonce: String) -> TokenResponseDto,
    ): Result<CurrentUser> {
        val challenge = apiCall { api.getPowChallenge(action) }.getOrElse { error ->
            return Result.failure(error)
        }

        val solution = try {
            powSolver.solve(challenge.challenge, challenge.difficulty)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(ApiException.Unknown(e))
        }

        return apiCall { send(challenge.challenge, solution.nonce) }
            .map { response ->
                persist(response)
                _authState.value = AuthState.SignedIn(response.user.toDomain())
                response.user.toDomain()
            }
            .onFailure { error ->
                // A failed sign-in must not leave a stale SignedIn state behind.
                if (_authState.value !is AuthState.SignedIn) {
                    _authState.value = AuthState.SignedOut
                }
                if (error is ApiException.BadRequest) {
                    // The endpoint answers 400 for a wrong password, an expired
                    // captcha and a bad challenge alike, so the message is generic
                    // on purpose -- there is nothing more specific to report.
                }
            }
    }

    override suspend fun signOut(): Result<Unit> {
        val stored = tokenStore.current()
        // Clear locally first: a network failure must not strand the user in a
        // signed-in state they asked to leave.
        tokenStore.clear()
        _authState.value = AuthState.SignedOut

        if (stored == null) return Result.success(Unit)

        return apiCall { api.logout(LogoutRequestDto(stored.refreshToken)) }.map { }
    }

    override suspend fun signOutEverywhere(): Result<Unit> {
        val result = apiCall { api.logoutAll() }
        // Whether or not the server confirmed, this device is signed out: the
        // whole point of the action is to stop being signed in.
        tokenStore.clear()
        _authState.value = AuthState.SignedOut
        return result.map { }
    }

    override suspend fun getCaptchaSiteKey(): Result<String> =
        apiCall { api.getCaptchaInfo() }
            .mapCatching { dto ->
                // Only Turnstile is implemented. Returning the key for another
                // provider would make the UI render a widget that cannot work,
                // so it fails loudly here instead.
                require(dto.provider == "turnstile") {
                    "Unsupported captcha provider: ${dto.provider}"
                }
                dto.siteKey
            }

    override suspend fun getSessions(): Result<List<AuthSession>> {
        val stored = tokenStore.current()
            ?: return Result.failure(ApiException.Unauthorized(401, "Not signed in"))
        return apiCall { api.getSessions(stored.refreshToken) }
            .map { list ->
                list.map { dto ->
                    AuthSession(
                        id = dto.id,
                        createdAt = dto.createdAt,
                        expiresAt = dto.expiresAt,
                        ipAddress = dto.ipAddress,
                        userAgent = dto.userAgent,
                        current = dto.current,
                    )
                }
            }
    }

    override suspend fun revokeSession(sessionId: String): Result<Unit> =
        apiCall { api.revokeSession(sessionId) }.map { }

    override suspend fun getApiKeys(): Result<List<ApiKeyInfo>> =
        apiCall { api.getApiKeys() }.map { list ->
            list.map { dto ->
                ApiKeyInfo(
                    id = dto.id,
                    keyPrefix = dto.keyPrefix,
                    name = dto.name,
                    createdAt = dto.createdAt,
                    lastUsedAt = dto.lastUsedAt,
                )
            }
        }

    override suspend fun createApiKey(name: String): Result<NewApiKey> =
        apiCall {
            api.createApiKey(com.example.nhentai.data.remote.dto.CreateApiKeyRequestDto(name))
        }.map { dto ->
            NewApiKey(id = dto.id, key = dto.key, name = dto.name)
        }

    override suspend fun revokeApiKey(keyId: String): Result<Unit> =
        apiCall { api.revokeApiKey(keyId) }.map { }

    /**
     * Exchanges the refresh token for a new pair.
     *
     * Serialised through [refreshMutex] and re-reads the stored tokens inside the
     * lock. When [failedAccessToken] is supplied and the stored access token has
     * already moved past it, another concurrent 401 already refreshed the session:
     * return the current pair instead of spending the new refresh token again.
     *
     * Not exposed on the interface: callers react to a 401 by simply retrying, and
     * the interceptor drives this. Kept internal for that reason.
     */
    internal suspend fun refreshTokens(failedAccessToken: String? = null): Result<AuthTokens> =
        refreshMutex.withLock {
            val stored = tokenStore.current()
                ?: return@withLock Result.failure(
                    ApiException.Unauthorized(401, "Not signed in"),
                )

            if (failedAccessToken != null && stored.accessToken != failedAccessToken) {
                return@withLock Result.success(stored)
            }

            apiCall { api.refresh(RefreshRequestDto(stored.refreshToken)) }.fold(
                onSuccess = { response ->
                    persist(response)
                    _authState.value = AuthState.SignedIn(response.user.toDomain())
                    Result.success(
                        AuthTokens(response.accessToken, response.refreshToken),
                    )
                },
                onFailure = { error ->
                    // The refresh token itself was rejected: the session is over and
                    // there is nothing to retry with.
                    //
                    // A network failure is not the same thing and must not clear the
                    // credential -- being offline would otherwise sign the user out.
                    if (error is ApiException.Unauthorized) {
                        tokenStore.clear()
                        expireSession()
                    }
                    Result.failure(error)
                },
            )
        }

    /**
     * Writes the tokens and the account they belong to.
     *
     * Both, always, in a single transaction: the two are what makes a cold start
     * render a signed-in state without asking the server, so storing one without
     * the other would leave the app with a credential it cannot attribute to anyone.
     */
    private suspend fun persist(response: TokenResponseDto) {
        tokenStore.saveSession(
            tokens = AuthTokens(
                accessToken = response.accessToken,
                refreshToken = response.refreshToken,
            ),
            user = CachedUser(
                id = response.user.id,
                username = response.user.username,
                slug = response.user.slug,
                avatarUrl = response.user.avatarUrl,
            ),
        )
    }
}

private fun com.example.nhentai.data.remote.dto.UserInfoDto.toDomain(): CurrentUser =
    CurrentUser(
        id = id,
        username = username,
        slug = slug,
        avatarUrl = avatarUrl,
    )

private fun CachedUser.toDomain(): CurrentUser = CurrentUser(
    id = id,
    username = username,
    slug = slug,
    avatarUrl = avatarUrl,
)
