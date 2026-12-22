package com.example.nhentai.domain.model

import com.example.nhentai.domain.repository.GallerySortOrder
import java.util.Locale

/**
 * What the home feed is filtered by.
 *
 * The four groups are independent and each may be "not set", which is why every
 * field is nullable rather than carrying a sentinel like "any": a null is exactly
 * "the user expressed no preference here", and that has to be distinguishable from
 * "the user chose the first option".
 *
 * The whole thing composes into a single query string -- see [toSearchQuery]. That
 * is deliberate: the search endpoint is the only one that accepts all four filters
 * at once, and it also means the resulting feed is the same thing the user would
 * get by typing the query by hand.
 */
data class FeedFilter(
    /** A `language:*` tag id, or null for every language. */
    val languageTagId: Long? = null,
    /** Value used for the `language:` term, e.g. "chinese". */
    val languageValue: String? = null,
    /** Display name of [languageTagId], kept so the summary needs no lookup. */
    val languageLabel: String? = null,
    /** Page-count condition, or null for any length. */
    val pages: PageCondition? = null,
    /** How recently the gallery was uploaded, or null for any age. */
    val uploadedWithin: UploadedRange? = null,
    val sort: GallerySortOrder = GallerySortOrder.DATE,
) {

    /** True when nothing narrows the feed, so it is the plain newest-first listing. */
    val isDefault: Boolean
        get() = languageTagId == null &&
            pages == null &&
            uploadedWithin == null &&
            sort == GallerySortOrder.DATE

    /** How many groups the user has actually set, for the badge on the funnel. */
    val activeCount: Int
        get() = (if (languageTagId != null) 1 else 0) +
            (if (pages != null) 1 else 0) +
            (if (uploadedWithin != null) 1 else 0) +
            (if (sort != GallerySortOrder.DATE) 1 else 0)

    /**
     * The query this filter describes.
     *
     * Sort is *not* part of the query string -- it is a separate parameter -- so it
     * is applied by the caller rather than baked in here.
     *
     * Terms are joined with spaces, which the server reads as an AND. A gallery has
     * to satisfy every group at once, which is what the four rows in the sheet
     * imply.
     */
    fun toSearchQuery(): String {
        val parts = mutableListOf<String>()
        if (languageTagId != null) {
            languageValue?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += "language:$it" }
        }
        pages?.takeIf { it.isComplete }?.let { parts += it.toSearchTerm() }
        uploadedWithin?.let { parts += it.toSearchTerm() }
        return parts.joinToString(" ")
    }

    /** True when this filter narrows the feed by anything other than sort. */
    val hasQueryTerms: Boolean get() = toSearchQuery().isNotEmpty()
}

/**
 * A comparison on the number of pages.
 *
 * Mirrors the four forms the search syntax accepts (`pages:>=10`, `pages:>10`,
 * `pages:<10`, `pages:10`) plus the two-sided range, which the syntax has no form
 * for -- that one becomes two terms the server ANDs together.
 */
data class PageCondition(
    val operator: PageOperator,
    /** The value a single-sided condition compares against. */
    val value: Int? = null,
    /** Lower bound for [PageOperator.Range]; unused otherwise. */
    val min: Int? = null,
    /** Upper bound for [PageOperator.Range]; unused otherwise. */
    val max: Int? = null,
) {
    fun toSearchTerm(): String = when (operator) {
        PageOperator.Equal -> "pages:$value"
        PageOperator.GreaterThan -> "pages:>$value"
        PageOperator.LessThan -> "pages:<$value"
        // Two inequalities rather than one term: the syntax has no range form, and
        // two comparisons is exactly what a range means.
        PageOperator.Range -> "pages:>=${min ?: 0} pages:<=${max ?: 0}"
    }

    /** One-line description for the row, e.g. "> 20" or "20 – 50". */
    val label: String
        get() = when (operator) {
            PageOperator.Equal -> "= $value"
            PageOperator.GreaterThan -> "> $value"
            PageOperator.LessThan -> "< $value"
            PageOperator.Range -> "${min ?: 0} – ${max ?: 0}"
        }

    /** True when the numbers [toSearchTerm] needs are actually present and sane. */
    val isComplete: Boolean
        get() = when (operator) {
            PageOperator.Range -> {
                val low = min
                val high = max
                low != null && high != null && low > 0 && low <= high
            }

            else -> (value ?: 0) > 0
        }
}

/** The comparisons offered by the Pages sub-screen. */
enum class PageOperator(val label: String) {
    Equal("="),
    GreaterThan(">"),
    LessThan("<"),
    Range("Range"),
}

/**
 * Upload-age cut-offs offered by the date sub-screen.
 *
 * # Why every amount is 3 or more
 *
 * The server accepts `uploaded:<N><unit>` but mishandles `N = 1`: `<1d`, `<1w` and
 * `<1m` all come back empty even when the site clearly has galleries from the past
 * day, while `<2d`, `<3d`, `<2m` and `<3m` return results. Verified against the
 * live API both signed in and anonymously -- the empty answers were identical, so
 * it is the parameter being mishandled rather than a permission difference. An
 * option that always yields "no matches" is worse than not offering it, so the
 * three `1`-valued rungs were dropped rather than shipped broken.
 *
 * "Any time" is not a member: it is the absence of a filter, represented by a null
 * [FeedFilter.uploadedWithin].
 */
enum class UploadedRange(
    /** Short label on the row. */
    val label: String,
    /** Value for [toSearchTerm]. */
    val amount: Int,
    val unit: Char,
) {
    Days3("Past 3 days", 3, 'd'),
    Months3("Past 3 months", 3, 'm'),
    Months6("Past 6 months", 6, 'm'),
    ;

    /** `uploaded:<7d`. */
    fun toSearchTerm(): String = "uploaded:<$amount$unit"
}

/**
 * The languages the sheet offers.
 *
 * Taken from [Language] rather than being its own list: the ids there are pinned
 * from the live taxonomy, and a language the app cannot resolve for a badge should
 * not be offered as a filter either.
 */
val FeedLanguageOptions: List<Language> = listOf(
    Language.CHINESE,
    Language.ENGLISH,
    Language.JAPANESE,
    Language.TEXTLESS,
)

/** The value a `language:` term needs: the tag's name, lower-cased. */
fun Language.searchValue(): String = displayName.lowercase(Locale.ROOT).replace(" ", "-")
