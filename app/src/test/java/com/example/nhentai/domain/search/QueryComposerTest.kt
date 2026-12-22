package com.example.nhentai.domain.search

import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.model.PageCondition
import com.example.nhentai.domain.model.PageOperator
import com.example.nhentai.domain.model.UploadedRange
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Covers how the filter panel's terms are folded into a typed query.
 *
 * The rule being pinned: a field the user typed by hand is never also contributed
 * by the panel. Sending both would AND two mutually exclusive facts and return
 * nothing, with nothing on screen to explain it.
 */
class QueryComposerTest {

    private fun compose(typed: String, filter: FeedFilter): String =
        QueryComposer.compose(
            typed = typed,
            filter = filter,
            parsed = SearchQueryParser.parse(typed),
        )

    private val chineseOnly = FeedFilter(languageTagId = 1L, languageValue = "chinese")

    @Test
    fun `no panel terms leaves the typed query alone`() {
        assertEquals("artist:foo", compose("artist:foo", FeedFilter()))
    }

    @Test
    fun `no typed query leaves the panel terms alone`() {
        assertEquals("language:chinese", compose("", chineseOnly))
    }

    @Test
    fun `both are joined with a space`() {
        assertEquals("artist:foo language:chinese", compose("artist:foo", chineseOnly))
    }

    @Test
    fun `an empty panel and an empty field compose to nothing`() {
        assertEquals("", compose("", FeedFilter()))
    }

    @Test
    fun `typed language wins over the panel's language`() {
        // The whole point of the rule: not "language:english language:chinese",
        // which would match nothing.
        assertEquals("language:english", compose("language:english", chineseOnly))
    }

    @Test
    fun `typed pages win over the panel's pages`() {
        val filter = FeedFilter(pages = PageCondition(PageOperator.GreaterThan, value = 10))
        assertEquals("pages:>50", compose("pages:>50", filter))
    }

    @Test
    fun `a typed page range keeps both of its bounds`() {
        // A range is two tokens and both belong to the user. Dropping only one
        // would silently turn `20..50` into `<=50`.
        val filter = FeedFilter(pages = PageCondition(PageOperator.GreaterThan, value = 10))
        assertEquals(
            "pages:>=20 pages:<=50",
            compose("pages:>=20 pages:<=50", filter),
        )
    }

    @Test
    fun `typed uploaded wins over the panel's uploaded`() {
        val filter = FeedFilter(uploadedWithin = UploadedRange.Months3)
        assertEquals("uploaded:<6m", compose("uploaded:<6m", filter))
    }

    @Test
    fun `a field the user did type is not double-counted`() {
        // Typing one language settles the question, so the panel's language row
        // has nothing left to say -- but the panel's *other* rows still apply.
        val filter = FeedFilter(
            languageTagId = 1L,
            languageValue = "chinese",
            pages = PageCondition(PageOperator.GreaterThan, value = 10),
        )
        assertEquals(
            "language:japanese pages:>10",
            compose("language:japanese", filter),
        )
    }

    @Test
    fun `an incomplete page condition contributes nothing`() {
        // A range with a missing bound is not a term the server can read.
        val filter = FeedFilter(pages = PageCondition(PageOperator.Range, min = 20))
        assertEquals("artist:foo", compose("artist:foo", filter))
    }

    @Test
    fun `a page range contributes both of its bounds`() {
        val filter = FeedFilter(
            pages = PageCondition(PageOperator.Range, min = 20, max = 50),
        )
        assertEquals("artist:foo pages:>=20 pages:<=50", compose("artist:foo", filter))
    }

    @Test
    fun `a keyword that merely looks like a field claims nothing`() {
        // `foo:bar` is not a namespace the server knows, so the parser left it as
        // a keyword. It must not be read as having set a field.
        val filter = FeedFilter(pages = PageCondition(PageOperator.GreaterThan, value = 10))
        assertEquals("foo:bar pages:>10", compose("foo:bar", filter))
    }

    @Test
    fun `negating a field does not count as setting it`() {
        // `-language:english` excludes a language; it does not choose one, so the
        // panel's language row is still free to apply.
        assertEquals(
            "-language:english language:chinese",
            compose("-language:english", chineseOnly),
        )
    }

    @Test
    fun `surrounding whitespace is not carried into the result`() {
        assertEquals("artist:foo language:chinese", compose("  artist:foo  ", chineseOnly))
    }

    @Test
    fun `blank languageValue contributes nothing`() {
        val blankLang = FeedFilter(languageTagId = 1L, languageValue = "   ")
        assertEquals("artist:foo", compose("artist:foo", blankLang))
    }
}
