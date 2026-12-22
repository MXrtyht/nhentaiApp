package com.example.nhentai.domain.search

import java.util.Locale

/**
 * Parses the nhentai search syntax into tokens the UI can colour and validate.
 *
 * The server understands a small query language, but it accepts anything and
 * simply returns nothing for a malformed term -- so a typo reads as "no results"
 * rather than "that syntax is wrong". Parsing locally means the query box can
 * point at the offending token instead.
 *
 * Supported forms, as documented:
 *
 * | Form                | Meaning                              |
 * |---------------------|--------------------------------------|
 * | `word`              | keyword                              |
 * | `"exact phrase"`    | phrase, matched whole                |
 * | `-word`             | exclude a keyword                    |
 * | `-"exact phrase"`   | exclude a phrase                     |
 * | `artist:name`       | tag filter by namespace              |
 * | `tag:"big breasts"` | tag filter whose value has a space   |
 * | `pages:>10`         | numeric comparison                   |
 * | `favorites:>=100`   | numeric comparison                   |
 * | `uploaded:<7d`      | date comparison, d/w/m/y units       |
 *
 * Pure and free of Android types so the whole grammar is unit-testable.
 */
object SearchQueryParser {

    /**
     * Namespaces the server accepts as filters.
     *
     * `title` and `jtitle` are here as well, and they are not tag namespaces: the
     * server accepts them as free-text searches against the two titles (verified
     * against the live API -- `title:"chitose"` returns 137 galleries and
     * `jtitle:"ちとせ"` returns 47). They belong in this set because its only job is
     * to decide whether `name:value` is a filter worth highlighting as one; without
     * them the two forms the app's own suggestion panel offers would be drawn as
     * ordinary keywords.
     */
    private val KNOWN_NAMESPACES = setOf(
        "artist",
        "character",
        "parody",
        "group",
        "language",
        "category",
        "tag",
        "title",
        "jtitle",
    )

    /** Numeric fields that take a comparison operator. */
    private val NUMERIC_FIELDS = setOf("pages", "favorites")

    /** The one field that takes a relative date. */
    private const val DATE_FIELD = "uploaded"

    private val NUMERIC_OPERATOR = Regex("^(>=|<=|>|<|=)?(\\d+)$")
    private val DATE_VALUE = Regex("^(>=|<=|>|<|=)?(\\d+)([dwmy])$")

    /**
     * Splits [input] into tokens.
     *
     * Whitespace separates tokens, except inside double quotes -- which is what
     * makes `tag:"big breasts"` a single token rather than two. An unterminated
     * quote consumes the rest of the input and is reported rather than silently
     * dropped, since dropping it would change what the user is searching for.
     */
    fun parse(input: String): ParsedQuery {
        if (input.isBlank()) return ParsedQuery(emptyList(), emptyList())

        val tokens = mutableListOf<SearchToken>()
        val errors = mutableListOf<TokenError>()

        var index = 0
        while (index < input.length) {
            if (input[index].isWhitespace()) {
                index++
                continue
            }

            val start = index
            val negated = input[index] == '-'
            if (negated) index++

            // A phrase, optionally negated.
            if (index < input.length && input[index] == '"') {
                val close = input.indexOf('"', startIndex = index + 1)
                if (close == -1) {
                    tokens += SearchToken(
                        text = input.substring(start),
                        range = start until input.length,
                        negated = negated,
                        kind = SearchTokenKind.Phrase,
                        validity = TokenValidity.Invalid(TokenError.UnclosedQuote),
                    )
                    errors += TokenError.UnclosedQuote
                    index = input.length
                    continue
                }

                val content = input.substring(index + 1, close)
                val token = if (content.isBlank()) {
                    SearchToken(
                        text = input.substring(start, close + 1),
                        range = start until close + 1,
                        negated = negated,
                        kind = SearchTokenKind.Phrase,
                        validity = TokenValidity.Invalid(TokenError.EmptyPhrase),
                    ).also { errors += TokenError.EmptyPhrase }
                } else {
                    SearchToken(
                        text = input.substring(start, close + 1),
                        range = start until close + 1,
                        negated = negated,
                        kind = SearchTokenKind.Phrase,
                    )
                }
                tokens += token
                index = close + 1
                continue
            }

            // A bare word, extended over a quoted value when the quote sits
            // directly after the namespace separator, as in `tag:"big breasts"`.
            //
            // The quote is looked for *inside* the word rather than at the end of
            // it: `findWordEnd` stops at the first space, so a naive check of the
            // trailing character sees `tag:"big` -- which ends with `g`, not `:`
            // -- and the phrase would be split in two.
            var end = findWordEnd(input, index)
            val quoteAt = input.indexOf('"', startIndex = index)
            if (quoteAt in index until end && input.getOrNull(quoteAt - 1) == ':') {
                val close = input.indexOf('"', startIndex = quoteAt + 1)
                if (close == -1) {
                    tokens += SearchToken(
                        text = input.substring(start),
                        range = start until input.length,
                        negated = negated,
                        kind = SearchTokenKind.Filter,
                        validity = TokenValidity.Invalid(TokenError.UnclosedQuote),
                    )
                    errors += TokenError.UnclosedQuote
                    index = input.length
                    continue
                }
                end = close + 1
            }

            val token = classify(
                raw = input.substring(start, end),
                range = start until end,
                negated = negated,
            )
            (token.validity as? TokenValidity.Invalid)?.let { errors += it.error }
            tokens += token
            index = end
        }

        return ParsedQuery(tokens, errors)
    }

    /** Index of the first whitespace at or after [from], or the input length. */
    private fun findWordEnd(input: String, from: Int): Int {
        var i = from
        while (i < input.length && !input[i].isWhitespace()) i++
        return i
    }

    /**
     * Works out what a bare (or namespace-prefixed) token means.
     *
     * `name:value` is only a filter when the name is one the server knows;
     * otherwise the whole thing stays a keyword. A search for `foo:bar` as plain
     * text is more likely than a typo'd filter, and the user can tell the
     * difference because it will not be highlighted as a filter.
     */
    private fun classify(raw: String, range: IntRange, negated: Boolean): SearchToken {
        val body = if (negated) raw.removePrefix("-") else raw

        val colon = body.indexOf(':')
        if (colon <= 0) {
            return SearchToken(raw, range, negated, SearchTokenKind.Keyword)
        }

        val field = body.substring(0, colon).lowercase(Locale.ROOT)
        val value = body.substring(colon + 1)

        // `tag:"..."` -- the quotes are part of the value and the server wants
        // them, so they are stripped only for validation.
        val unquoted = value.removeSurrounding("\"")

        return when {
            field in NUMERIC_FIELDS -> classifyNumeric(raw, range, negated, field, unquoted)
            field == DATE_FIELD -> classifyDate(raw, range, negated, unquoted)
            field in KNOWN_NAMESPACES -> {
                if (unquoted.isBlank()) {
                    SearchToken(
                        raw, range, negated, SearchTokenKind.Filter,
                        TokenValidity.Invalid(TokenError.MissingValue),
                    )
                } else {
                    SearchToken(raw, range, negated, SearchTokenKind.Filter)
                }
            }
            else -> SearchToken(raw, range, negated, SearchTokenKind.Keyword)
        }
    }

    private fun classifyNumeric(
        raw: String,
        range: IntRange,
        negated: Boolean,
        field: String,
        value: String,
    ): SearchToken {
        if (value.isBlank()) {
            return SearchToken(
                raw, range, negated, SearchTokenKind.NumericFilter,
                TokenValidity.Invalid(TokenError.MissingValue),
            )
        }
        val match = NUMERIC_OPERATOR.matchEntire(value)
            ?: return SearchToken(
                raw, range, negated, SearchTokenKind.NumericFilter,
                TokenValidity.Invalid(TokenError.NotANumber),
            )
        val parsedValue = match.groupValues[2].toLongOrNull()
            ?: return SearchToken(
                raw, range, negated, SearchTokenKind.NumericFilter,
                TokenValidity.Invalid(TokenError.NotANumber),
            )

        return SearchToken(
            raw, range, negated, SearchTokenKind.NumericFilter,
            numeric = NumericCondition(
                field = field,
                operator = NumericOperator.from(match.groupValues[1]),
                value = parsedValue,
            ),
        )
    }

    private fun classifyDate(
        raw: String,
        range: IntRange,
        negated: Boolean,
        value: String,
    ): SearchToken {
        if (value.isBlank()) {
            return SearchToken(
                raw, range, negated, SearchTokenKind.DateFilter,
                TokenValidity.Invalid(TokenError.MissingValue),
            )
        }
        val match = DATE_VALUE.matchEntire(value)
            ?: return SearchToken(
                raw, range, negated, SearchTokenKind.DateFilter,
                TokenValidity.Invalid(TokenError.BadDateUnit),
            )
        val parsedAmount = match.groupValues[2].toLongOrNull()
            ?: return SearchToken(
                raw, range, negated, SearchTokenKind.DateFilter,
                TokenValidity.Invalid(TokenError.BadDateUnit),
            )

        return SearchToken(
            raw, range, negated, SearchTokenKind.DateFilter,
            date = DateCondition(
                operator = NumericOperator.from(match.groupValues[1]),
                amount = parsedAmount,
                unit = match.groupValues[3].first(),
            ),
        )
    }

    /**
     * Completions for the fragment the caret sits in.
     *
     * Only namespace prefixes are offered: they are the part of the grammar with a
     * fixed vocabulary, whereas tag values are open-ended and would need a
     * network round trip to suggest.
     *
     * # Not wired to anything
     *
     * No caller in the app uses this today. It is kept rather than deleted because
     * it is not dead code in the usual sense -- it is a finished, tested piece of
     * the grammar with three cases in `SearchQueryParserTest`, and the screen that
     * would use it exists. Removing it would delete working behaviour and its
     * coverage to tidy a file, and re-deriving it later is the same work again.
     *
     * It is deliberately *not* hooked into [com.example.nhentai.ui.feature.search]
     * yet: the search field highlights and reports errors as the user types, and a
     * suggestion popup competing with that for the same space is a design decision
     * nobody has made. Anyone adding one should start here.
     */
    fun completionsFor(input: String, caret: Int): List<String> {
        if (caret !in 0..input.length) return emptyList()

        var start = caret
        while (start > 0 && !input[start - 1].isWhitespace()) start--
        val fragment = input.substring(start, caret)

        // Nothing to complete once a value has begun, or after a minus.
        if (fragment.contains(':') || fragment.startsWith('-')) return emptyList()
        if (fragment.isEmpty()) return emptyList()

        return (KNOWN_NAMESPACES + NUMERIC_FIELDS + DATE_FIELD)
            .filter { it.startsWith(fragment, ignoreCase = true) && it != fragment }
            .sorted()
            .map { "$it:" }
    }
}

/** Result of parsing a query string. */
data class ParsedQuery(
    val tokens: List<SearchToken>,
    val errors: List<TokenError>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

/** One whitespace-delimited (or quoted) unit of the query. */
data class SearchToken(
    /** The token exactly as written, including any leading minus. */
    val text: String,
    /** Where it sits in the source string, for highlighting. */
    val range: IntRange,
    /** True when prefixed with `-`, meaning "exclude". */
    val negated: Boolean,
    val kind: SearchTokenKind,
    val validity: TokenValidity = TokenValidity.Valid,
    val numeric: NumericCondition? = null,
    val date: DateCondition? = null,
)

/** What a token is, which is what decides its colour. */
enum class SearchTokenKind {
    Keyword,
    Phrase,
    /** `namespace:value`, e.g. `artist:foo`. */
    Filter,
    /** `pages:>10`, `favorites:>=100`. */
    NumericFilter,
    /** `uploaded:<7d`. */
    DateFilter,
}

/** Whether a token is something the server will act on. */
sealed interface TokenValidity {
    data object Valid : TokenValidity
    data class Invalid(val error: TokenError) : TokenValidity
}

/** Ways a token can be malformed. */
enum class TokenError {
    UnclosedQuote,
    /** `""` -- a phrase with nothing in it. */
    EmptyPhrase,
    /** `pages:` with no value. */
    MissingValue,
    /** `pages:abc`. */
    NotANumber,
    /** `uploaded:7x` -- unit must be d, w, m or y. */
    BadDateUnit,
}

/** Comparison operator on a numeric or date filter. */
enum class NumericOperator(val symbol: String) {
    Greater(">"),
    GreaterOrEqual(">="),
    Less("<"),
    LessOrEqual("<="),
    Equal("=");

    companion object {
        /** Absent operator means equality, which is how the server reads it. */
        fun from(symbol: String): NumericOperator =
            entries.firstOrNull { it.symbol == symbol } ?: Equal
    }
}

/** `pages:>10`, `favorites:>=100`. */
data class NumericCondition(
    val field: String,
    val operator: NumericOperator,
    val value: Long,
)

/** `uploaded:<7d` -- within or beyond a relative amount of time. */
data class DateCondition(
    val operator: NumericOperator,
    val amount: Long,
    /** `d`, `w`, `m` or `y`. */
    val unit: Char,
)
