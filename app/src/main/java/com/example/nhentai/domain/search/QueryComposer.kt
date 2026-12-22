package com.example.nhentai.domain.search

import com.example.nhentai.domain.model.FeedFilter
import java.util.Locale

/**
 * Folds the filter panel's conditions into whatever the user typed.
 *
 * # Why the typed query wins
 *
 * The two are allowed to describe the same field: the panel offers a Language
 * row, and `language:` is also legal syntax in the box. Sending both would be
 * `language:chinese language:english`, which the server reads as an AND of two
 * mutually exclusive facts -- no gallery is in two languages -- so the result is
 * empty and nothing on screen explains why.
 *
 * The typed query is the one the user actually wrote, character by character, and
 * it is visible on screen while the panel's choices are behind a popup. When they
 * disagree, the visible one is the one to believe. The panel's whole group is
 * therefore dropped rather than the two being merged.
 *
 * # Why a whole group, not a whole token
 *
 * The granularity matters, and per-token would be wrong. `PageCondition.Range`
 * compiles to *two* tokens (`pages:>=20 pages:<=50`), which are meant to coexist.
 * Matching token by token against a typed `pages:>10` would drop one of the pair
 * and leave `pages:<=50` standing -- a range silently turned into a one-sided
 * bound, which is not what the user asked for. A group is dropped entirely or not
 * at all.
 *
 * # Not applied to sort
 *
 * Sort is a separate request parameter, not a query term, so the caller passes
 * it alongside the composed query (from `FeedFilter.sort` when the funnel is
 * enabled, or from the search screen's sort chips when it is off).
 */
object QueryComposer {

    /**
     * The query to send, given what is in the field and what the panel holds.
     *
     * [parsed] is passed in rather than parsed here so the caller does not pay for
     * a second parse of a string it has already parsed for highlighting.
     *
     * Returns [typed] unchanged when the panel narrows nothing, and the panel's
     * terms alone when nothing was typed. An all-blank result means neither
     * constrains the search.
     */
    fun compose(typed: String, filter: FeedFilter, parsed: ParsedQuery): String {
        val trimmed = typed.trim()

        // The fields the typed query already speaks for. Collected from the
        // parsed tokens rather than by searching the string: `artist:language`
        // is a keyword ending in the same letters, and a substring match would
        // drop the panel's language row for a query that never set one.
        val claimed = claimedFields(parsed)

        val parts = mutableListOf<String>()
        if (trimmed.isNotEmpty()) parts += trimmed

        // Each group is added only when the typed query says nothing about it.
        if (filter.languageTagId != null && FIELD_LANGUAGE !in claimed) {
            filter.languageValue?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "language:$it" }
        }
        if (filter.pages != null && FIELD_PAGES !in claimed) {
            filter.pages.takeIf { it.isComplete }?.let { parts += it.toSearchTerm() }
        }
        if (filter.uploadedWithin != null && FIELD_UPLOADED !in claimed) {
            parts += filter.uploadedWithin.toSearchTerm()
        }

        return parts.joinToString(" ")
    }

    /**
     * The filter fields the typed query already sets.
     *
     * Only `Filter`/`NumericFilter`/`DateFilter` tokens count: those are the ones
     * the parser recognised as a real field. A bare word that happens to read
     * `pages` is a keyword and claims nothing.
     */
    private fun claimedFields(parsed: ParsedQuery): Set<String> =
        parsed.tokens.mapNotNullTo(mutableSetOf()) { token ->
            // A negated term does not claim its field. `-language:english` says
            // "not English"; it does not say which language. The panel choosing
            // Chinese alongside it is a coherent request -- "Chinese, and not
            // English" -- and suppressing the panel there would silently drop a
            // constraint the user set on purpose.
            if (token.negated) return@mapNotNullTo null

            when (token.kind) {
                // `artist:foo` -- the field is the part before the colon.
                SearchTokenKind.Filter -> token.text
                    .substringBefore(':')
                    .lowercase(Locale.ROOT)
                    .takeIf { it.isNotEmpty() }

                // `pages:>10` -- the parser has already split out the field.
                SearchTokenKind.NumericFilter -> token.numeric?.field
                SearchTokenKind.DateFilter -> FIELD_UPLOADED
                SearchTokenKind.Keyword,
                SearchTokenKind.Phrase,
                -> null
            }
        }

    private const val FIELD_LANGUAGE = "language"
    private const val FIELD_PAGES = "pages"
    private const val FIELD_UPLOADED = "uploaded"
}
