package com.example.nhentai.domain.search

import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import java.util.Locale

/**
 * Works out what to ask the tag autocomplete for, and what to write back.
 *
 * The query box is a small language, so "what the user is typing" is not the same
 * as "the text in the field": the caret may sit in the middle of a term, inside a
 * quoted value, or after a namespace that narrows what a suggestion *means*. This
 * object is the only place that interpretation happens, so the view model and the
 * two screens that show suggestions cannot disagree about it.
 *
 * # Why a namespace is sent as a filter
 *
 * `POST /tags/search` takes an optional `type`. Sending the namespace the user has
 * already typed keeps `artist:foo` from offering tags, and it is also what makes an
 * empty value meaningful -- `type=artist` with an empty query is the popular artists
 * rather than the popular everything.
 *
 * # What claims no suggestion at all
 *
 * `pages:`, `favorites:` and `uploaded:` take numbers and units, and `title:` /
 * `jtitle:` are free-text title searches; none of them is a tag. A suggestion list
 * under `pages:1` would be offering the wrong vocabulary.
 */
object SuggestionQuery {

    /**
     * Shortest value worth a request.
     *
     * One character matches thousands of tags in a ranked order the user cannot
     * predict, so the list reads as noise; it also doubles the request count on the
     * way to a word. Two is where a prefix starts to mean something.
     */
    const val MIN_PREFIX_LENGTH = 2

    /** Fields whose values are not tags. */
    private val NON_TAG_FIELDS = setOf(
        "pages",
        "favorites",
        "uploaded",
        "title",
        "jtitle",
    )

    /** What to ask for: an optional type filter and the prefix itself. */
    data class TagPrefix(
        /** Null when the fragment names no namespace, so every kind is offered. */
        val type: TagKind?,
        val query: String,
    )

    /** A rewritten query and where the caret belongs after it. */
    data class Applied(val text: String, val caret: Int)

    /**
     * The whitespace-delimited fragment the caret sits in.
     *
     * Inside a quoted value the fragment is the value alone, without its namespace
     * or quotes: `tag:"big bre|asts"` yields `big bre`. That is what the endpoint
     * matches on -- it knows nothing of the prefix syntax.
     *
     * A minus is part of the fragment, because it belongs to the token.
     */
    private fun isInsideQuotes(text: String, endIndex: Int): Boolean {
        var count = 0
        for (i in 0 until endIndex) {
            if (text[i] == '"') count++
        }
        return count % 2 == 1
    }

    fun fragmentAt(text: String, caret: Int): String {
        val end = caret.coerceIn(0, text.length)
        if (end == 0) return ""

        // An odd number of quotes before the caret means it is inside one. Counting
        // forward is the only way to know: the opening quote sits *before* the space
        // that a backwards scan would stop at, so a backwards scan cannot find it.
        //
        // Everything from the opening quote onward is the value, which is why the
        // colon is not consulted here: `tag:"big bre` and `"big bre` both yield the
        // value, and neither should carry the namespace or the quote character into
        // a request the endpoint matches by prefix.
        if (isInsideQuotes(text, end)) {
            val openQuote = text.lastIndexOf('"', startIndex = end - 1)
            return text.substring(openQuote + 1, end)
        }

        var start = end
        while (start > 0 && !text[start - 1].isWhitespace()) start--
        return text.substring(start, end)
    }

    /**
     * Where the whole term containing the caret begins.
     *
     * Distinct from the fragment: the fragment is the *value* a request is made
     * with, while a rewrite has to replace the namespace and any minus as well --
     * otherwise `artist:foot` would become `artist:artist:footaro`, and
     * `tag:"big bre"` would become `tag:"big tag:"big breasts"`.
     */
    private fun termStart(text: String, caret: Int): Int {
        val clamped = caret.coerceIn(0, text.length)
        var i = clamped
        if (isInsideQuotes(text, clamped)) {
            val openQuote = text.lastIndexOf('"', startIndex = (clamped - 1).coerceAtLeast(0))
            if (openQuote >= 0) i = openQuote
        }
        while (i > 0 && !text[i - 1].isWhitespace()) i--
        return i
    }

    /**
     * Where that term ends, so a rewrite does not leave its tail behind.
     *
     * Inside an open quote the term runs to the closing quote, because the spaces in
     * between are part of the value. Otherwise it runs to the next space.
     */
    private fun termEnd(text: String, caret: Int): Int {
        val start = caret.coerceIn(0, text.length)
        if (start >= text.length) return text.length

        if (isInsideQuotes(text, start)) {
            val close = text.indexOf('"', startIndex = start)
            if (close >= 0) return close + 1
        }

        var i = start
        while (i < text.length && !text[i].isWhitespace()) i++
        return i
    }

    /** Joins [replacement] into [text] over the term at [caret]. */
    private fun splice(text: String, caret: Int, replacement: String): Applied {
        val start = termStart(text, caret)
        val end = termEnd(text, caret)
        val before = text.substring(0, start)

        // A trailing space when the term ran into more text, so the result is a term
        // of its own rather than something glued to its neighbour. No leading space is
        // ever needed: a term start is either index 0 or just past a space.
        val rest = text.substring(end)
        val tail = if (rest.isEmpty() || rest.first().isWhitespace()) rest else " $rest"

        return Applied(text = before + replacement + tail, caret = before.length + replacement.length)
    }

    /**
     * What to ask for at [caret], or null when nothing should be asked.
     *
     * Null covers: an empty fragment, a value shorter than [MIN_PREFIX_LENGTH], a
     * numeric or title field, and a caret that is not in a term at all.
     */
    fun resolve(text: String, caret: Int): TagPrefix? {
        val fragment = fragmentAt(text, caret)
        if (fragment.isBlank()) return null

        val body = fragment.removePrefix("-")
        val colon = body.indexOf(':')

        if (colon < 0) {
            val value = body.trim()
            if (value.length < MIN_PREFIX_LENGTH) return null
            return TagPrefix(type = null, query = value)
        }

        val field = body.substring(0, colon).lowercase(Locale.ROOT)
        if (field in NON_TAG_FIELDS) return null

        // A leading quote survives an unclosed value, so both ends are stripped
        // rather than a matched pair.
        val value = body.substring(colon + 1).removePrefix("\"").removeSuffix("\"").trim()
        if (value.length < MIN_PREFIX_LENGTH) return null

        // An unrecognised namespace is still a plausible prefix (`foo:ba`), so it
        // keeps the value and simply offers every kind.
        val type = TagKind.fromApi(field).takeIf { it != TagKind.UNKNOWN }

        return TagPrefix(type = type, query = value)
    }

    /**
     * Writes [tag] over the fragment at [caret].
     *
     * The replacement comes from [Tag.toSearchQuery], so the namespace, the quoting
     * and the escaping are the same ones a tag tapped anywhere else produces -- a
     * second copy of those rules is how the two would drift.
     *
     * A minus survives: excluding an artist and then picking one leaves a negated
     * filter, not a positive one.
     *
     * Returns null when there is nothing to replace, so a caller with no suggestion
     * cannot end up inserting a tag at a caret in blank space.
     */
    fun apply(text: String, caret: Int, tag: Tag): Applied? {
        val safeCaret = caret.coerceIn(0, text.length)
        val fragment = fragmentAt(text, safeCaret)
        if (fragment.isBlank()) return null

        // The minus is read from the whole term, not from the fragment: inside a
        // quoted value the fragment is the value alone, and `-tag:"a b|` would lose
        // the negation.
        val negated = text.substring(termStart(text, safeCaret), safeCaret).startsWith("-")
        val replacement = if (negated) "-${tag.toSearchQuery()}" else tag.toSearchQuery()

        return splice(text, safeCaret, replacement)
    }

    /**
     * Turns what is in the box into a title search, keeping the text.
     *
     * `foot` becomes `title:"foot"`, and `title:"chit` becomes `title:"chit"` --
     * the value is carried across rather than dropped, because the reason someone
     * taps this row is that the words they just typed *are* the title they mean.
     * Replacing the whole term, which is what this used to do, threw that away.
     *
     * # What is dropped
     *
     * A namespace and a minus are not carried over: `artist:foot` becomes
     * `title:"foot"`. The namespace names a field the user is switching away from,
     * and a negated title search is not a thing anyone means to ask for by tapping
     * "search title".
     *
     * An ", " separator is preserved -- tapping the row with `girl, boy` in the box
     * gives `title:"girl, boy"` rather than gluing the two together.
     *
     * # The quote is closed
     *
     * `title:"foot"` and not `title:"foot`, because the value already exists and an
     * unclosed quote would make the query invalid -- the parser would underline the
     * term the user just asked for. The caret lands *inside* the closing quote, so
     * the next thing typed extends the title rather than starting a new term after
     * it.
     */
    fun applyKeyword(text: String, caret: Int, keyword: String): Applied {
        val end = caret.coerceIn(0, text.length)

        // The value being moved: what the user typed, minus the field it was under.
        val term = text.substring(termStart(text, end), end)
        val value = term
            .removePrefix("-")
            .let { body ->
                val colon = body.indexOf(':')
                // Only strip when the colon begins a field this query could have
                // had, so a stray colon in prose is left alone.
                if (colon >= 0 && body.substring(0, colon).all { it.isLetter() }) {
                    body.substring(colon + 1)
                } else {
                    body
                }
            }
            // Stripped one end at a time rather than with `removeSurrounding`: an
            // unclosed quote -- which is what half of these are, since the user is
            // mid-typing -- has an opening quote with no partner, and a paired strip
            // leaves it in the value. That was the `title:""chit"` bug.
            .removePrefix("\"")
            .removeSuffix("\"")
            .trim()

        // The trailing half of a quoted term is part of that term, not of what
        // follows it: `title:"chit|ose"` has to consume `ose"` or the rewrite leaves
        // it stranded.
        val tail = text.substring(termEnd(text, end))
        val replacement = if (value.isEmpty()) keyword else "$keyword$value\""

        val before = text.substring(0, termStart(text, end))
        val rest = if (tail.isEmpty() || tail.first().isWhitespace()) tail else " $tail"

        // Inside the quotes when there is a value, so typing continues the title;
        // after the opening quote when there is not, ready for one.
        val caretOut = if (value.isEmpty()) {
            before.length + replacement.length
        } else {
            before.length + replacement.length - 1
        }

        return Applied(text = before + replacement + rest, caret = caretOut)
    }
}
