package com.example.nhentai.domain.model

/**
 * Domain model for a gallery in a list.
 *
 * Deliberately free of `media_id`, CDN hosts and raw paths — those are a
 * transport concern. [thumbnailUrl] is fully resolved by the data layer so the
 * UI never has to know which CDN host is in use.
 */
data class Gallery(
    val id: Long,
    val title: String,
    val japaneseTitle: String?,
    val thumbnailUrl: String,
    val thumbnailWidth: Int,
    val thumbnailHeight: Int,
    val pageCount: Int,
    val favoriteCount: Int,
    val tagIds: List<Long>,
    val isBlacklisted: Boolean,
    /**
     * Language of the translation, resolved from the `language:*` tag.
     *
     * The list payload carries only `tag_ids`, so this is filled in by the
     * repository once the tag batch lookup completes; it is null until then and
     * when a gallery has no language tag at all.
     */
    val language: Language? = null,
    /**
     * Whether this gallery is in the signed-in user's favourites.
     *
     * Not part of the list payload -- `GalleryListItem` carries no such flag -- so
     * it is filled in by whichever screen knows the answer. The favourites screen
     * sets it to true for everything it loads, and flips it in place when the user
     * toggles the heart there.
     */
    val isFavorited: Boolean = false,
) {
    /**
     * Height divided by width, i.e. how many times taller the thumbnail is than it
     * is wide. Named explicitly because `Modifier.aspectRatio` expects the
     * *inverse* (width/height); mixing the two silently inverts the layout.
     */
    val heightToWidthRatio: Float
        get() = if (thumbnailWidth > 0 && thumbnailHeight > 0) {
            thumbnailHeight.toFloat() / thumbnailWidth
        } else {
            1.4f
        }
}

/** Domain model for a fully loaded gallery detail. */
data class GalleryDetail(
    val id: Long,
    /**
     * CDN path segment for this gallery's images.
     *
     * Kept because a download outlives the session that started it: reconstructing
     * an image URL later needs this, and only the API response carries it.
     */
    val mediaId: String = "",
    val title: String,
    val japaneseTitle: String?,
    val prettyTitle: String,
    val coverUrl: String,
    val thumbnailUrl: String,
    val coverWidth: Int,
    val coverHeight: Int,
    val scanlator: String,
    val uploadDateEpochSeconds: Long,
    val pageCount: Int,
    val favoriteCount: Int,
    val pages: List<GalleryPage>,
    val tags: List<Tag>,
    val isFavorited: Boolean?,
    val comments: List<Comment>?,
    val commentCount: Int?,
    val related: List<Gallery>?,
)

/** A single reader page with fully resolved image URLs. */
data class GalleryPage(
    val number: Int,
    val imageUrl: String,
    val thumbnailUrl: String,
    val width: Int,
    val height: Int,
    val thumbnailWidth: Int,
    val thumbnailHeight: Int,
) {
    /**
     * Height divided by width.
     *
     * Used to reserve the page's slot before the image decodes, so the list does
     * not jump as pages arrive. Note this is the *inverse* of what
     * `Modifier.aspectRatio` takes; see [com.example.nhentai.ui.feature.reader.wordAspectRatio].
     */
    val heightToWidthRatio: Float
        get() = if (width > 0 && height > 0) height.toFloat() / width else 1.4f
}
