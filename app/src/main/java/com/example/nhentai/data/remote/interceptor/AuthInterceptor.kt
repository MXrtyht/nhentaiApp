package com.example.nhentai.data.remote.interceptor

import okhttp3.Interceptor
import okhttp3.Response

/**
 * Adds the mandatory headers to every request and supplies the credential.
 *
 * `User-Agent` is required by the nhentai API documentation and is what they use
 * to identify traffic -- a missing or generic agent risks being throttled.
 *
 * # Why there is only one credential
 *
 * The app used to also carry an API key compiled into `BuildConfig`. That has been
 * removed: a key shipped inside the APK is readable by anyone who unzips it, and
 * it would spend *its owner's* rate-limit budget on a stranger's traffic. Since
 * every authenticated feature the app has today (favourites, sessions and API-key
 * management) already goes through a signed-in user's own token, the key added
 * nothing except that exposure.
 *
 * So a request is authenticated exactly when the user has signed in. Everything
 * else is anonymous, which the API supports for browsing.
 *
 * The prefix is nhentai's own and is not `Bearer`: it is `User <token>`.
 */
internal class AuthInterceptor(
    private val userAgent: String,
    /** Current access token, or null when signed out. */
    private val accessToken: () -> String?,
    private val acceptLanguage: String = "en-US,en;q=0.9",
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()

        // Reading the session list authenticates by refresh token instead, and
        // sending an Authorization header alongside it would be ambiguous.
        //
        // *Only* reading it. This used to test the path alone, which caught
        // `DELETE /auth/sessions/{id}` as well -- and that is a different
        // operation with a different credential: revoking one device is
        // authorised by the user token, and the request carries no refresh-token
        // header at all. Stripping Authorization from it left the request with no
        // credential of any kind, so signing another device out could only ever
        // answer 401.
        //
        // The method is what distinguishes the two, so the method is what the test
        // uses. `GET` is the only session request that authenticates by refresh
        // token; anything else under the same path keeps the usual user token.
        val normalizedPath = original.url.encodedPath.trimEnd('/')
        val isSessionListing = original.method == "GET" &&
            normalizedPath.endsWith("/auth/sessions")

        val request = original.newBuilder()
            .header("User-Agent", userAgent)
            .header("Accept", "application/json")
            .header("Accept-Language", acceptLanguage)
            .apply {
                if (isSessionListing) return@apply

                accessToken()?.takeIf { it.isNotBlank() }?.let { token ->
                    header("Authorization", "User $token")
                }
            }
            .build()

        return chain.proceed(request)
    }
}
