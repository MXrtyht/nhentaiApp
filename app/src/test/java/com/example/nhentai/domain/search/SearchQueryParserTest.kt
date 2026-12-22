package com.example.nhentai.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/**
 * Covers the query grammar.
 *
 * Two things matter and are easy to get wrong: quoting groups words into one
 * token, and the minus sign negates whatever follows it. Both are tested against
 * the exact strings the server documents.
 */
class SearchQueryParserTest {

    @Test
    fun `blank input yields nothing`() {
        assertTrue(SearchQueryParser.parse("").tokens.isEmpty())
        assertTrue(SearchQueryParser.parse("   ").tokens.isEmpty())
    }

    @Test
    fun `plain words are keywords`() {
        val result = SearchQueryParser.parse("cat girl")
        assertEquals(2, result.tokens.size)
        assertTrue(result.tokens.all { it.kind == SearchTokenKind.Keyword })
        assertTrue(result.isValid)
    }

    @Test
    fun `quoted phrase stays one token`() {
        val result = SearchQueryParser.parse("\"big breasts\"")
        assertEquals(1, result.tokens.size)
        val token = result.tokens.single()
        assertEquals(SearchTokenKind.Phrase, token.kind)
        assertEquals("\"big breasts\"", token.text)
    }

    @Test
    fun `minus negates a word`() {
        val result = SearchQueryParser.parse("-word")
        val token = result.tokens.single()
        assertTrue(token.negated)
        assertEquals("-word", token.text)
        assertEquals(SearchTokenKind.Keyword, token.kind)
    }

    @Test
    fun `minus negates a phrase`() {
        val result = SearchQueryParser.parse("-\"exact phrase\"")
        val token = result.tokens.single()
        assertTrue(token.negated)
        assertEquals(SearchTokenKind.Phrase, token.kind)
    }

    @Test
    fun `namespace filter is recognised`() {
        val result = SearchQueryParser.parse("artist:foo language:english")
        assertEquals(2, result.tokens.size)
        assertTrue(result.tokens.all { it.kind == SearchTokenKind.Filter })
        assertTrue(result.isValid)
    }

    @Test
    fun `quoted filter value stays attached`() {
        val result = SearchQueryParser.parse("tag:\"big breasts\"")
        assertEquals(1, result.tokens.size)
        val token = result.tokens.single()
        assertEquals(SearchTokenKind.Filter, token.kind)
        assertEquals("tag:\"big breasts\"", token.text)
    }

    @Test
    fun `numeric filter parses an operator`() {
        val result = SearchQueryParser.parse("pages:>10")
        val token = result.tokens.single()
        assertEquals(SearchTokenKind.NumericFilter, token.kind)
        assertEquals(NumericOperator.Greater, token.numeric?.operator)
        assertEquals(10L, token.numeric?.value)
        assertTrue(result.isValid)
    }

    @Test
    fun `greater-or-equal is parsed as one operator`() {
        val result = SearchQueryParser.parse("favorites:>=100")
        val token = result.tokens.single()
        assertEquals(NumericOperator.GreaterOrEqual, token.numeric?.operator)
        assertEquals(100L, token.numeric?.value)
    }

    @Test
    fun `date filter parses amount and unit`() {
        val result = SearchQueryParser.parse("uploaded:<7d")
        val token = result.tokens.single()
        assertEquals(SearchTokenKind.DateFilter, token.kind)
        assertEquals(NumericOperator.Less, token.date?.operator)
        assertEquals(7L, token.date?.amount)
        assertEquals('d', token.date?.unit)
    }

    @Test
    fun `date filter accepts all four units`() {
        listOf('d', 'w', 'm', 'y').forEach { unit ->
            val result = SearchQueryParser.parse("uploaded:>1$unit")
            assertEquals("unit $unit", unit, result.tokens.single().date?.unit)
        }
    }

    @Test
    fun `unclosed quote is reported`() {
        val result = SearchQueryParser.parse("\"unterminated")
        assertFalse(result.isValid)
        assertTrue(result.errors.contains(TokenError.UnclosedQuote))
    }

    @Test
    fun `empty phrase is reported`() {
        val result = SearchQueryParser.parse("\"\"")
        assertFalse(result.isValid)
        assertTrue(result.errors.contains(TokenError.EmptyPhrase))
    }

    @Test
    fun `non-numeric value on numeric field is reported`() {
        val result = SearchQueryParser.parse("pages:abc")
        assertFalse(result.isValid)
        assertTrue(result.errors.contains(TokenError.NotANumber))
    }

    @Test
    fun `missing value on filter is reported`() {
        val result = SearchQueryParser.parse("artist:")
        assertFalse(result.isValid)
        assertTrue(result.errors.contains(TokenError.MissingValue))
    }

    @Test
    fun `bad date unit is reported`() {
        val result = SearchQueryParser.parse("uploaded:7x")
        assertFalse(result.isValid)
        assertTrue(result.errors.contains(TokenError.BadDateUnit))
    }

    @Test
    fun `unknown namespace stays a keyword`() {
        // Not a filter: a search for the literal text is the likelier intent.
        val result = SearchQueryParser.parse("foo:bar")
        val token = result.tokens.single()
        assertEquals(SearchTokenKind.Keyword, token.kind)
        assertTrue(result.isValid)
    }

    @Test
    fun `token ranges cover the source text`() {
        val input = "cat artist:foo -\"bad tag\""
        val result = SearchQueryParser.parse(input)
        result.tokens.forEach { token ->
            assertEquals(token.text, input.substring(token.range))
        }
    }

    @Test
    fun `a realistic mixed query parses cleanly`() {
        val result = SearchQueryParser.parse(
            "artist:foo pages:>10 -\"bad tag\" favorites:>=100 uploaded:<7d language:english",
        )
        assertTrue("expected no errors, got ${result.errors}", result.isValid)
        assertEquals(6, result.tokens.size)
        assertEquals(SearchTokenKind.Filter, result.tokens[0].kind)
        assertEquals(SearchTokenKind.NumericFilter, result.tokens[1].kind)
        assertEquals(SearchTokenKind.Phrase, result.tokens[2].kind)
        assertTrue(result.tokens[2].negated)
        assertEquals(SearchTokenKind.NumericFilter, result.tokens[3].kind)
        assertEquals(SearchTokenKind.DateFilter, result.tokens[4].kind)
        assertEquals(SearchTokenKind.Filter, result.tokens[5].kind)
    }

    @Test
    fun `completions suggest namespaces by prefix`() {
        assertEquals(listOf("artist:"), SearchQueryParser.completionsFor("art", 3))
        val pages = SearchQueryParser.completionsFor("pa", 2)
        assertTrue(pages.contains("pages:"))
    }

    @Test
    fun `completions stop once a value has begun`() {
        assertTrue(SearchQueryParser.completionsFor("artist:fo", 9).isEmpty())
    }

    @Test
    fun `completions ignore a negated fragment`() {
        assertTrue(SearchQueryParser.completionsFor("-art", 4).isEmpty())
    }

    @Test
    fun `completions handle negative caret and non-space whitespace`() {
        assertTrue(SearchQueryParser.completionsFor("art", -1).isEmpty())
        assertTrue(SearchQueryParser.completionsFor("cat\tpa", 6).contains("pages:"))
    }

    @Test
    fun `overflowing numeric and date filters are marked invalid`() {
        val numeric = SearchQueryParser.parse("pages:999999999999999999999999999")
        assertFalse(numeric.isValid)
        assertTrue(numeric.errors.contains(TokenError.NotANumber))

        val date = SearchQueryParser.parse("uploaded:<999999999999999999999999999d")
        assertFalse(date.isValid)
        assertTrue(date.errors.contains(TokenError.BadDateUnit))
    }

    @Test
    fun `uppercase filter names match under Turkish locale`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val result = SearchQueryParser.parse("TITLE:\"hello\"")
            assertEquals(SearchTokenKind.Filter, result.tokens.single().kind)
            assertTrue(result.isValid)
        } finally {
            Locale.setDefault(previous)
        }
    }
}
