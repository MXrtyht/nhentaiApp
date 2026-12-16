package com.example.nhentai.domain.repository

import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind

/**
 * Read/write access to galleries, tags and favourites.
 *
 * Every method returns [Result] rather than throwing: callers render
 * [com.example.nhentai.data.remote.ApiException] variants to decide between
 * "no network", "rate limited, retry in 12s" and "not found".
 */
interface GalleryRepository {

    /**
     * The whole catalogue, 1-based [page], ordered by [sort].
     *
     * This is the unfiltered feed, which is still a listing the user can order.
     * `sort` was missing from this signature while the feed filter's sort row was
     * being ignored here, so a feed set to "popular today" with no other filter
     * came back newest-first. Every caller that orders a listing must pass it.
     *
     * It currently always receives [GallerySortOrder.DATE]: the endpoint behind this
     * ignores `sort`, so the feed only reaches it when the filter sets nothing at
     * all, and every other order goes through [search]. The parameter stays so that
     * a caller cannot quietly lose an order it was handed -- which is exactly the
     * shape of the bug it was added for.
     */
    suspend fun getLatestGalleries(
        page: Int,
        sort: GallerySortOrder = GallerySortOrder.DATE,
        perPage: Int = DEFAULT_PER_PAGE,
    ): Result<Paged<Gallery>>

    /** Full detail, including the reader page list. */
    suspend fun getGalleryDetail(galleryId: Long): Result<GalleryDetail>

    /** Free-form search; supports nhentai's query syntax. */
    suspend fun search(
        query: String,
        sort: GallerySortOrder = GallerySortOrder.DATE,
        page: Int = 1,
    ): Result<Paged<Gallery>>

    /**
     * Tag autocomplete by name prefix.
     *
     * [type] restricts the kinds offered and is what stops `artist:foo` from
     * suggesting ordinary tags; null searches every kind at once, which is the right
     * answer for a bare word.
     *
     * Not part of a pager: the panel shows a handful and the server ranks them, so
     * there is no page two anybody scrolls to.
     */
    suspend fun suggestTags(
        query: String,
        type: TagKind? = null,
        limit: Int = SUGGESTION_LIMIT,
    ): Result<List<Tag>>

    // region favourites

    /** The current user's favourites. Requires authentication. */
    suspend fun getFavorites(query: String? = null, page: Int = 1): Result<Paged<Gallery>>

    suspend fun isFavorited(galleryId: Long): Result<Boolean>

    /** Sets the favourite state and returns the new value. */
    suspend fun setFavorite(galleryId: Long, favorite: Boolean): Result<Boolean>

    // endregion

    companion object {
        const val DEFAULT_PER_PAGE = 25

        /** Rows a suggestion panel draws. Asking for more would only be discarded. */
        const val SUGGESTION_LIMIT = 6
    }
}

/** Sort order for gallery listings. */
enum class GallerySortOrder(val apiValue: String) {
    DATE("date"),
    POPULAR("popular"),
    POPULAR_TODAY("popular-today"),
    POPULAR_WEEK("popular-week"),
    POPULAR_MONTH("popular-month"),
}
