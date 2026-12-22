package com.example.nhentai.data.remote.interceptor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies that routes map to the budgets documented by the nhentai API.
 *
 * The numbers themselves matter less than the distinctions: `/search` (10/min)
 * must not share a bucket with `/galleries` (15/min), and a gallery detail must
 * not be charged to the same budget as the listing it was opened from.
 */
class RateLimitRegistryTest {

    @Test
    fun `search uses its own tight anonymous budget`() {
        val rule = RateLimitRegistry.ruleFor("/api/v2/search", authenticated = false)
        assertEquals(10, rule.permits)
        assertEquals(MINUTE, rule.windowMillis)
    }

    @Test
    fun `search budget doubles when authenticated`() {
        val anon = RateLimitRegistry.ruleFor("/api/v2/search", authenticated = false)
        val auth = RateLimitRegistry.ruleFor("/api/v2/search", authenticated = true)
        assertEquals(10, anon.permits)
        assertEquals(20, auth.permits)
    }

    @Test
    fun `gallery detail uses its own budget`() {
        val detail = RateLimitRegistry.ruleFor("/api/v2/galleries/123456", authenticated = false)
        assertEquals(20, detail.permits)
    }

    @Test
    fun `gallery ids share one budget regardless of the id`() {
        val a = RateLimitRegistry.ruleFor("/api/v2/galleries/111", authenticated = false)
        val b = RateLimitRegistry.ruleFor("/api/v2/galleries/999999", authenticated = false)
        assertEquals(a.permits, b.permits)
    }

    @Test
    fun `unknown routes fall back to the default`() {
        val rule = RateLimitRegistry.ruleFor("/api/v2/some/new/endpoint", authenticated = false)
        assertTrue("fallback must be generous", rule.permits >= 30)
    }

    @Test
    fun `query string and trailing slash do not change the rule`() {
        val plain = RateLimitRegistry.ruleFor(
            RateLimitRegistry.normalize("/api/v2/search"),
            authenticated = false,
        )
        val withQuery = RateLimitRegistry.ruleFor(
            RateLimitRegistry.normalize("/api/v2/search?query=cat&page=2"),
            authenticated = false,
        )
        assertEquals(plain.permits, withQuery.permits)
    }

    @Test
    fun `normalize strips query and trailing slash`() {
        assertEquals("/api/v2/search", RateLimitRegistry.normalize("/api/v2/search?query=x"))
        assertEquals("/api/v2/galleries", RateLimitRegistry.normalize("/api/v2/galleries/"))
        assertEquals("/", RateLimitRegistry.normalize("/"))
        assertEquals("/", RateLimitRegistry.normalize("///"))
    }

    @Test
    fun `gallery favorite action uses favorite budget when authenticated`() {
        val rule = RateLimitRegistry.ruleFor("/api/v2/galleries/123456/favorite", authenticated = true)
        assertEquals(15, rule.permits)
    }

    private companion object {
        const val MINUTE = 60_000L
    }
}
