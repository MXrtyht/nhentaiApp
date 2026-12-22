package com.example.nhentai.domain.model

import java.util.Locale

/**
 * A gallery's language, resolved from the ids of its `language:*` tags.
 *
 * nhentai has no dedicated language field: language is just another tag, and a
 * gallery list only carries `tag_ids`. The tag ids are global and stable (they
 * come from the site's fixed taxonomy), so they are pinned here as constants.
 * That makes resolution a pure map lookup — no extra request, no caching layer,
 * and it works offline for already-loaded pages.
 *
 * Ids verified against `GET /api/v2/tags/language`.
 */
enum class Language(
    /** Stable nhentai tag id for this language. */
    val tagId: Long,
    val displayName: String,
    /**
     * ISO 3166-1 alpha-2 region used to build the flag emoji, or null when no
     * single country represents the language (derived languages, "textless", ...).
     */
    val regionCode: String?,
) {
    ENGLISH(12227, "English", "GB"),
    JAPANESE(6346, "Japanese", "JP"),
    CHINESE(29963, "Chinese", "CN"),
    ARABIC(141693, "Arabic", "SA"),
    CZECH(142066, "Czech", "CZ"),
    TURKISH(145530, "Turkish", "TR"),
    UKRAINIAN(145695, "Ukrainian", "UA"),
    GREEK(156976, "Greek", "GR"),
    ROMANIAN(158626, "Romanian", "RO"),
    HEBREW(160067, "Hebrew", "IL"),
    KHMER(163209, "Khmer", "KH"),

    /** No dialogue; flagged differently in the UI rather than with a country. */
    TEXTLESS(165194, "Textless", null),
    TEXTLESS_NARRATIVE(165826, "Textless narrative", null),

    /**
     * "translated" is a marker, not a language: a gallery carrying it has been
     * translated into some other language. It is deliberately not rendered as a
     * flag, otherwise it would hide the real language tag next to it.
     */
    TRANSLATED(17249, "Translated", null),
    ;

    /**
     * Flag emoji built from the region's two letters.
     *
     * Regional indicator symbols are `0x1F1E6 + (letter - 'A')`, and a pair of
     * them renders as a flag. Returns null for languages without a region so the
     * UI can fall back to text.
     */
    val flag: String?
        get() = regionCode?.takeIf { it.length == 2 }?.let { region ->
            buildString {
                region.uppercase(Locale.ROOT).forEach { char -> appendCodePoint(0x1F1E6 + (char - 'A')) }
            }
        }

    companion object {
        private val byTagId: Map<Long, Language> = entries.associateBy { it.tagId }

        /**
         * Finds the display language among a gallery's tag ids.
         *
         * `TRANSLATED` is skipped because it says nothing about which language the
         * text is actually in.
         */
        fun fromTagIds(tagIds: Collection<Long>): Language? =
            tagIds.asSequence()
                .mapNotNull(byTagId::get)
                .firstOrNull { it != TRANSLATED }
    }
}
