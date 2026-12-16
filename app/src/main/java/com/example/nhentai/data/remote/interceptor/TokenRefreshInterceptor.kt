package com.example.nhentai.data.remote.interceptor

import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException

/**
 * Refreshes an expired access token and replays the request once.
 *
 * Access tokens are short-lived. Without this, every screen would have to notice a
 * 401, arrange a refresh, and retry -- and several screens doing that at once
 * would each spend the refresh token, of which only the first would work.
 *
 * # Scope
 *
 * Only requests that actually carried a user token are retried. A 401 on a request
 * carrying nothing means the endpoint needs auth, which refreshing cannot supply --
 * the user has to sign in. (There is no API key any more; see `AuthInterceptor`.)
 *
 * # Loop safety
 *
 * The refresh call itself must not re-enter this interceptor, or a server that
 * always answers 401 would produce an infinite chain. Two guards: the refresh
 * request goes to `/auth/refresh`, which is skipped by path, and each request is
 * marked after one retry so a still-failing access token gives up rather than
 * looping.
 */
internal class TokenRefreshInterceptor(
    /** True when the outgoing request will carry a user token. */
    private val hasUserToken: () -> Boolean,
    /**
     * Performs the refresh and returns the new access token, or null on failure.
     *
     * Receives the access token that was rejected. The repository uses it to tell
     * "nobody has refreshed while this request was in flight" from "another
     * request already refreshed and stored a new token", so concurrent 401s do
     * not each spend another refresh-token rotation.
     */
    private val refresh: (failedAccessToken: String?) -> String?,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()

        val response = chain.proceed(request)

        if (response.code != 401) return response
        if (!shouldAttemptRefresh(request.url.encodedPath)) return response
        // Already retried once with a fresh token: give up and let the caller see
        // the 401 rather than looping.
        if (request.header(RETRIED_HEADER) != null) return response
        if (!hasUserToken()) return response

        // Try the refresh before touching the response.
        //
        // The original 401 is the honest answer when refreshing fails: it is what
        // the caller asked for and what the server actually said. Replaying the
        // request would produce the same 401 from the same dead credential, and
        // would do it the expensive way -- the retry re-enters `RateLimitInterceptor`
        // and spends a second slot from the same per-route budget, so a session
        // that simply ended turns into a screen that quietly halves its own
        // request allowance and waits out the throttle.
        //
        // A refresh that fails at the network level lands in the same place: the
        // caller gets the 401 rather than a second attempt that would fail the
        // same way after another timeout.
        val failedAccessToken = request.header("Authorization")
            ?.takeIf { it.startsWith(AUTH_HEADER_PREFIX) }
            ?.removePrefix(AUTH_HEADER_PREFIX)
            ?.takeIf { it.isNotBlank() }

        val newToken = try {
            refresh(failedAccessToken)
        } catch (_: IOException) {
            null
        }

        if (newToken == null) return response

        // Only now is the original response disposable. Closing it earlier left the
        // two failure paths above returning a *closed* response's replacement while
        // having discarded the one the server actually sent.
        response.close()

        val retried = request.newBuilder()
            .header("Authorization", "User $newToken")
            .header(RETRIED_HEADER, "1")
            .build()

        return chain.proceed(retried)
    }

    private fun shouldAttemptRefresh(path: String): Boolean = when {
        // Refreshing a refresh is how a loop starts.
        path.contains("/auth/refresh") -> false
        // Login failure means wrong credentials, not an expired token.
        path.contains("/auth/login") -> false
        path.contains("/auth/register") -> false
        else -> true
    }

    private companion object {
        const val RETRIED_HEADER = "X-Token-Retried"
        const val AUTH_HEADER_PREFIX = "User "
    }
}
