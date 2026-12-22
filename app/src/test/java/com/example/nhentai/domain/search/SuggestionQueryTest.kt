package com.example.nhentai.domain.search

import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Covers what the suggestion panel asks for and what it writes back.
 *
 * The property that matters throughout: whatever [SuggestionQuery.apply] produces
 * has to parse cleanly. A tap that inserts a query the parser rejects gives the user
 * a red underline for the app's own doing, and the panel would have made the box
 * worse than typing alone.
 */
class SuggestionQueryTest {

    private fun artist(name: String = "footaro") =
        Tag(id = 1L, type = TagKind.ARTIST, name = name, slug = name, count = 7, description = null)

    private fun tag(name: String = "footjob") =
        Tag(id = 2L, type = TagKind.TAG, name = name, slug = name, count = 14588, description = null)

    // region fragment

    @Test
    fun `fragment is the word at the caret`() {
        assertEquals("foot", SuggestionQuery.fragmentAt("foo foot bar", 8))
    }

    @Test
    fun `fragment at the start of the input`() {
        assertEquals("fo", SuggestionQuery.fragmentAt("foo", 2))
    }

    @Test
    fun `a caret at zero has no fragment`() {
        assertEquals("", SuggestionQuery.fragmentAt("foo", 0))
    }

    @Test
    fun `fragment inside a quoted value is the value alone`() {
        // `tag:"big bre|asts"` -- what the endpoint matches on is what sits between
        // the quotes, not the namespace or the quote characters.
        assertEquals("big bre", SuggestionQuery.fragmentAt("tag:\"big breasts\"", 12))
    }

    @Test
    fun `a quoted value with no namespace still yields its content`() {
        assertEquals("big bre", SuggestionQuery.fragmentAt("\"big bre", 8))
    }

    // endregion

    // region resolve

    @Test
    fun `a bare word offers every kind`() {
        val prefix = SuggestionQuery.resolve("foot", 4)
        assertNotNull(prefix)
        assertNull(prefix!!.type)
        assertEquals("foot", prefix.query)
    }

    @Test
    fun `a namespace restricts the kind`() {
        val prefix = SuggestionQuery.resolve("artist:foo", 10)
        assertEquals(TagKind.ARTIST, prefix!!.type)
        assertEquals("foo", prefix.query)
    }

    @Test
    fun `every tag namespace maps through`() {
        assertEquals(TagKind.GROUP, SuggestionQuery.resolve("group:fo", 8)!!.type)
        assertEquals(TagKind.CHARACTER, SuggestionQuery.resolve("character:ja", 12)!!.type)
        assertEquals(TagKind.PARODY, SuggestionQuery.resolve("parody:ka", 9)!!.type)
        assertEquals(TagKind.LANGUAGE, SuggestionQuery.resolve("language:ch", 11)!!.type)
        assertEquals(TagKind.CATEGORY, SuggestionQuery.resolve("category:do", 11)!!.type)
        assertEquals(TagKind.TAG, SuggestionQuery.resolve("tag:fo", 6)!!.type)
    }

    @Test
    fun `an unknown namespace keeps the value and offers every kind`() {
        // `foo:ba` is a plausible typo for a namespace, and the word after it is
        // still worth completing.
        val prefix = SuggestionQuery.resolve("nonsense:foot", 13)
        assertNull(prefix!!.type)
        assertEquals("foot", prefix.query)
    }

    @Test
    fun `one character is below the threshold`() {
        assertNull(SuggestionQuery.resolve("f", 1))
        assertNull(SuggestionQuery.resolve("artist:f", 8))
    }

    @Test
    fun `numeric and title fields are not tags`() {
        assertNull(SuggestionQuery.resolve("pages:12", 8))
        assertNull(SuggestionQuery.resolve("favorites:100", 13))
        assertNull(SuggestionQuery.resolve("uploaded:3d", 11))
        assertNull(SuggestionQuery.resolve("title:chitose", 13))
        assertNull(SuggestionQuery.resolve("jtitle:ちとせ", 13))
    }

    @Test
    fun `a negated fragment resolves as its positive half`() {
        // The minus is kept for the rewrite but says nothing about which kind.
        val prefix = SuggestionQuery.resolve("-foot", 5)
        assertEquals("foot", prefix!!.query)
        assertNull(prefix.type)
    }

    @Test
    fun `an empty box resolves to nothing`() {
        assertNull(SuggestionQuery.resolve("", 0))
        assertNull(SuggestionQuery.resolve("   ", 3))
    }

    // endregion

    // region apply

    @Test
    fun `picking a tag rewrites the fragment it belongs to`() {
        val applied = SuggestionQuery.apply("big foot bar", 8, tag())!!
        assertEquals("big tag:footjob bar", applied.text)
        assertEquals("big tag:footjob".length, applied.caret)
    }

    @Test
    fun `the whole term is replaced, including the namespace`() {
        // The user typed `foot` under `artist:`; the rewrite is an artist filter, and
        // it replaces the namespace rather than nesting a second one inside it --
        // `artist:artist:footaro` would be a query nobody meant.
        val applied = SuggestionQuery.apply("artist:foot", 11, artist())!!
        assertEquals("artist:footaro", applied.text)
    }

    @Test
    fun `a value needing quotes is quoted`() {
        val applied = SuggestionQuery.apply("foot", 4, tag("foot licking"))!!
        assertEquals("tag:\"foot licking\"", applied.text)
    }

    @Test
    fun `a negated fragment stays negated`() {
        val applied = SuggestionQuery.apply("-foot", 5, tag())!!
        assertEquals("-tag:footjob", applied.text)
    }

    @Test
    fun `apply onto an empty fragment does nothing`() {
        assertNull(SuggestionQuery.apply("", 0, tag()))
    }

    @Test
    fun `every insertion parses without error`() {
        val cases = listOf(
            "foot" to listOf(tag(), tag("foot licking"), artist()),
            "artist:foot" to listOf(artist(), artist("foot croft")),
            "big foot" to listOf(tag("foot licking")),
            "-foot" to listOf(tag()),
            "character:jack" to listOf(
                Tag(3L, TagKind.CHARACTER, "jack the ripper", "jack-the-ripper", 172, null),
            ),
        )

        cases.forEach { (text, tags) ->
            val caret = text.length
            tags.forEach { candidate ->
                val applied = SuggestionQuery.apply(text.substring(0, caret), caret, candidate)
                    ?: return@forEach
                val parsed = SearchQueryParser.parse(applied.text)
                assertTrue(
                    "'${applied.text}' should parse cleanly, got ${parsed.errors}",
                    parsed.isValid,
                )
            }
        }
    }

    @Test
    fun `a quoted value already in the box is rewritten cleanly`() {
        val applied = SuggestionQuery.apply("tag:\"big bre\"", 11, tag("big breasts"))!!
        assertEquals("tag:\"big breasts\"", applied.text)
        val parsed = SearchQueryParser.parse(applied.text)
        assertTrue(
            "'${applied.text}' should parse cleanly, got ${parsed.errors}",
            parsed.isValid,
        )
    }

    @Test
    fun `a negated quoted value preserves negation and replaces whole term`() {
        val applied = SuggestionQuery.apply("-tag:\"big bre\"", 12, tag("big breasts"))!!
        assertEquals("-tag:\"big breasts\"", applied.text)
    }

    @Test
    fun `apply clamps out-of-bounds caret safely`() {
        assertNull(SuggestionQuery.apply("foot", -5, tag()))
        val applied = SuggestionQuery.apply("foot", 99, tag())!!
        assertEquals("tag:footjob", applied.text)
    }

    // endregion

    // region applyKeyword

    @Test
    fun `the typed word becomes the title, quoted and closed`() {
        val applied = SuggestionQuery.applyKeyword("foot", 4, "title:\"")
        assertEquals("title:\"foot\"", applied.text)
        // Inside the closing quote, so the next keystroke extends the title rather
        // than starting a new term after it.
        assertEquals("title:\"foot\"".length - 1, applied.caret)
    }

    @Test
    fun `an existing field name is dropped and its value kept`() {
        // `artist:foot` -- the words are what the user meant as a title; the
        // namespace is the field they are switching away from.
        val applied = SuggestionQuery.applyKeyword("artist:foot", 11, "title:\"")
        assertEquals("title:\"foot\"", applied.text)
    }

    @Test
    fun `a minus is not carried over`() {
        val applied = SuggestionQuery.applyKeyword("-foot", 5, "title:\"")
        assertEquals("title:\"foot\"", applied.text)
    }

    @Test
    fun `only the term under the caret is rewritten`() {
        // The fragment is whitespace-delimited, matching `apply`: a title search
        // replaces the word being typed, not the sentence around it. `boy` becomes
        // the title and `girl,` stays where it was.
        val applied = SuggestionQuery.applyKeyword("girl, boy", 9, "title:\"")
        assertEquals("girl, title:\"boy\"", applied.text)
    }

    @Test
    fun `a title field after other terms`() {
        val applied = SuggestionQuery.applyKeyword("artist:foo foot", 15, "jtitle:\"")
        assertEquals("artist:foo jtitle:\"foot\"", applied.text)
    }

    @Test
    fun `the result always parses cleanly`() {
        listOf("foot", "artist:foot", "-foot", "girl, boy", "title:\"chit").forEach { text ->
            val applied = SuggestionQuery.applyKeyword(text, text.length, "title:\"")
            val parsed = SearchQueryParser.parse(applied.text)
            assertTrue(
                "'${applied.text}' should parse cleanly, got ${parsed.errors}",
                parsed.isValid,
            )
        }
    }

    @Test
    fun `a field swap keeps the text it was given`() {
        // Half-written `title:"chit`, swapped to the Japanese field: the words are
        // still what the user wants to search for, only in the other title.
        val applied = SuggestionQuery.applyKeyword("title:\"chit", 11, "jtitle:\"")
        assertEquals("jtitle:\"chit\"", applied.text)
    }

    @Test
    fun `an empty box produces just the keyword`() {
        val applied = SuggestionQuery.applyKeyword("", 0, "title:\"")
        assertEquals("title:\"", applied.text)
    }

    @Test
    fun `applyKeyword replaces whole quoted value containing spaces`() {
        val applied = SuggestionQuery.applyKeyword("title:\"foo bar\"", 14, "jtitle:\"")
        assertEquals("jtitle:\"foo bar\"", applied.text)
        assertEquals("jtitle:\"foo bar\"".length - 1, applied.caret)
    }

    // endregion
}
