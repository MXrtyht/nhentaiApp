package com.example.nhentai.data.remote.interceptor

/**
 * Per-endpoint request budgets, mirroring the limits documented in the nhentai
 * v2 API.
 *
 * The server meters each endpoint separately and the numbers are not uniform --
 * `/search` allows 10 requests a minute anonymously while the listing endpoints
 * allow 15 -- and a single screen can easily touch both. Treating "the API" as
 * one bucket would either throttle far too early or blow through the tighter
 * endpoint's budget, so the quota is keyed by route.
 *
 * Authenticated budgets (a signed-in user's token) are roughly double the
 * anonymous ones. There is no API key any more -- see `AuthInterceptor` for why
 * one is deliberately not shipped -- so "authenticated" means exactly "the user
 * has signed in".
 *
 * That fact is decided per request rather than once at startup, because a user
 * can sign in or out while the app is running: `ruleFor` takes it as an
 * argument, supplied by `RateLimitInterceptor` from the live token state.
 */
internal data class RateLimitRule(
    /** Requests permitted inside [windowMillis]. */
    val permits: Int,
    val windowMillis: Long,
) {
    /** Sustained request rate, used to space requests when the budget is exhausted. */
    val intervalMillis: Long get() = windowMillis / permits.coerceAtLeast(1)
}

/**
 * Resolves a request path to the quota that governs it.
 *
 * Matching is done on the *shape* of the path rather than the literal string,
 * because ids are embedded in the URL: `/api/v2/galleries/12345` and
 * `/api/v2/galleries/67890` share one budget. Paths are matched most-specific
 * first, so the exact listing route and the gallery-detail predicate stay
 * separate.
 */
internal object RateLimitRegistry {

    /**
     * Anonymous budgets.
     *
     * Only endpoints the app actually calls are listed; anything unlisted falls
     * back to [DEFAULT_RULE]. Keeping the table short makes the tight ones
     * obvious to whoever adds a call next.
     */
    private val ANONYMOUS: List<Pair<(String) -> Boolean, RateLimitRule>> = listOf(
        // Tighter than everything else: the first screen hits it on cold start.
        match { it == "/api/v2/search" } to RateLimitRule(permits = 10, windowMillis = MINUTE),

        match { it == "/api/v2/galleries" } to RateLimitRule(permits = 15, windowMillis = MINUTE),
        match(::isGalleryDetailPath) to RateLimitRule(permits = 20, windowMillis = MINUTE),
        match { it == "/api/v2/tags/search" } to RateLimitRule(permits = 30, windowMillis = MINUTE),

        // Auth endpoints have their own windows; these are the ones a client can
        // hit without already being logged in.
        match { it == "/api/v2/auth/login" } to RateLimitRule(permits = 10, windowMillis = 15 * MINUTE),
        match { it == "/api/v2/auth/register" } to RateLimitRule(permits = 3, windowMillis = HOUR),

        // Config is public and generous; cached anyway.
        match { it == "/api/v2/config" } to RateLimitRule(permits = 60, windowMillis = MINUTE),
    )

    /**
     * Budgets when a user token is in use. Only the routes whose limits the
     * documentation states differently from anonymous are listed; the rest are
     * assumed to stay as they are.
     */
    private val AUTHENTICATED: List<Pair<(String) -> Boolean, RateLimitRule>> = listOf(
        match { it == "/api/v2/search" } to RateLimitRule(permits = 20, windowMillis = MINUTE),
        match { it == "/api/v2/galleries" } to RateLimitRule(permits = 30, windowMillis = MINUTE),
        match(::isGalleryFavoritePath) to RateLimitRule(permits = 15, windowMillis = MINUTE),
        match(::isGalleryDetailPath) to RateLimitRule(permits = 45, windowMillis = MINUTE),
        match { it == "/api/v2/user" } to RateLimitRule(permits = 45, windowMillis = MINUTE),
        match { it == "/api/v2/favorites" } to RateLimitRule(permits = 15, windowMillis = MINUTE),
    )

    /** Applied to routes not in either table -- generous, so it never becomes the surprise. */
    private val DEFAULT_RULE = RateLimitRule(permits = 60, windowMillis = MINUTE)

    /**
     * The rule governing [path].
     *
     * @param authenticated true when requests carry a user token.
     */
    fun ruleFor(path: String, authenticated: Boolean): RateLimitRule {
        if (authenticated) {
            AUTHENTICATED.firstOrNull { it.first(path) }?.let { return it.second }
        }
        return ANONYMOUS.firstOrNull { it.first(path) }?.second ?: DEFAULT_RULE
    }

    private fun isGalleryDetailPath(path: String): Boolean {
        if (!path.startsWith(GALLERIES_PREFIX)) return false
        val idSegment = path.removePrefix(GALLERIES_PREFIX)
        return idSegment.isNotEmpty() && !idSegment.contains('/')
    }

    private fun isGalleryFavoritePath(path: String): Boolean {
        if (!path.startsWith(GALLERIES_PREFIX) || !path.endsWith(FAVORITE_SUFFIX)) return false
        val idSegment = path.removePrefix(GALLERIES_PREFIX).removeSuffix(FAVORITE_SUFFIX)
        return idSegment.isNotEmpty() && !idSegment.contains('/')
    }

    private fun match(predicate: (String) -> Boolean): (String) -> Boolean = predicate

    /**
     * Strips the query string and any trailing slash, since the quota depends on
     * the route only.
     */
    fun normalize(path: String): String {
        val withoutQuery = path.substringBefore('?')
        return if (withoutQuery.length > 1) withoutQuery.trimEnd('/').ifEmpty { "/" } else withoutQuery
    }

    private const val GALLERIES_PREFIX = "/api/v2/galleries/"
    private const val FAVORITE_SUFFIX = "/favorite"
    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
}
