package com.example.nhentai.data.repository

import com.example.nhentai.data.mapper.toDomain
import com.example.nhentai.data.remote.NhentaiApi
import com.example.nhentai.data.remote.apiCall
import com.example.nhentai.data.remote.dto.AutocompleteRequestDto
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.GallerySortOrder
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default [GalleryRepository].
 *
 * Responsibilities beyond plain forwarding:
 * - resolves every image URL through [ImageUrlBuilderProvider] (which tracks `/config`)
 * - keeps favourites consistent by always returning the server's new state
 */
@Singleton
class GalleryRepositoryImpl @Inject constructor(
    private val api: NhentaiApi,
    private val imageUrlBuilderProvider: ImageUrlBuilderProvider,
) : GalleryRepository {

    private fun images() = imageUrlBuilderProvider.current()

    /**
     * The newest-first listing.
     *
     * `sort` is accepted and then ignored, and the parameter stays on the
     * interface only so callers can pass the feed filter through without caring
     * which branch they took. `GET /api/v2/galleries` does **not** honour it: the
     * request goes through with `?sort=popular-today` and the server answers with
     * the same id-descending list as a request with no `sort` at all -- verified
     * against the live API, and against `/search`, which does rank the identical
     * `sort` values by favourites. Anything that needs an order other than newest
     * must go through `/search`.
     */
    override suspend fun getLatestGalleries(
        page: Int,
        sort: GallerySortOrder,
        perPage: Int,
    ): Result<Paged<Gallery>> =
        apiCall { api.getAllGalleries(page = page, perPage = perPage) }
            .map { it.toDomain(page) { dto -> dto.toDomain(images()) } }

    /**
     * Short-lived detail cache.
     *
     * The detail screen and the reader both need the same payload — the reader
     * needs `pages[]`, the detail screen needs everything else — and they are
     * always opened one after the other. Without this the reader issued a second
     * identical request immediately after the detail screen's, which doubled the
     * per-endpoint rate-limit cost of simply opening a gallery.
     *
     * Time-bounded rather than invalidated explicitly: the favourite flag changes
     * when the user taps the heart, and a stale value would be wrong. Two minutes
     * is long enough to cover detail → reader navigation and short enough that a
     * stale favourite flag cannot survive a realistic session.
     */
    private val detailCache = object : LinkedHashMap<Long, CacheEntry>(CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, CacheEntry>): Boolean =
            size > CACHE_CAPACITY
    }

    private data class CacheEntry(val value: GalleryDetail, val fetchedAtNanos: Long)

    private val invalidationVersions = HashMap<Long, Long>()

    override suspend fun getGalleryDetail(galleryId: Long): Result<GalleryDetail> {
        val now = System.nanoTime()
        val versionBeforeFetch: Long
        synchronized(detailCache) {
            versionBeforeFetch = invalidationVersions[galleryId] ?: 0L
            detailCache[galleryId]
                ?.takeIf { now - it.fetchedAtNanos in 0L until CACHE_TTL_NANOS }
                ?.let { return Result.success(it.value) }
        }

        return apiCall { api.getGallery(galleryId = galleryId) }
            .map { dto ->
                dto.toDomain(images()).also { detail ->
                    synchronized(detailCache) {
                        val currentVersion = invalidationVersions[galleryId] ?: 0L
                        if (currentVersion == versionBeforeFetch) {
                            detailCache[galleryId] = CacheEntry(detail, System.nanoTime())
                        }
                    }
                }
            }
    }

    /** Drops a cached detail and bumps its version so in-flight fetches cannot restore stale state. */
    private fun invalidateDetail(galleryId: Long) {
        synchronized(detailCache) {
            invalidationVersions[galleryId] = (invalidationVersions[galleryId] ?: 0L) + 1L
            detailCache.remove(galleryId)
        }
    }

    override suspend fun search(
        query: String,
        sort: GallerySortOrder,
        page: Int,
    ): Result<Paged<Gallery>> = apiCall {
        api.search(query = query, sort = sort.apiValue, page = page)
    }.map { it.toDomain(page) { dto -> dto.toDomain(images()) } }

    override suspend fun suggestTags(
        query: String,
        type: TagKind?,
        limit: Int,
    ): Result<List<Tag>> = apiCall {
        api.searchTags(
            AutocompleteRequestDto(
                query = query,
                // `UNKNOWN` has no namespace the server knows, so sending it would
                // filter everything out rather than fall back to "any kind".
                type = type?.takeIf { it != TagKind.UNKNOWN }?.apiValue,
                limit = limit,
            ),
        )
    }.map { list -> list.map { it.toDomain() } }

    // region favourites

    override suspend fun getFavorites(query: String?, page: Int): Result<Paged<Gallery>> =
        apiCall { api.getFavorites(q = query, page = page) }
            .map { it.toDomain(page) { dto -> dto.toDomain(images()) } }

    override suspend fun isFavorited(galleryId: Long): Result<Boolean> =
        apiCall { api.getFavoriteStatus(galleryId) }.map { it.favorited }

    override suspend fun setFavorite(galleryId: Long, favorite: Boolean): Result<Boolean> =
        apiCall {
            if (favorite) api.addFavorite(galleryId) else api.removeFavorite(galleryId)
        }.map { it.favorited }
            // The cached detail still carries the old `isFavorited`; drop it so the
            // next read reflects what just happened.
            .also { invalidateDetail(galleryId) }

    private companion object {
        /** Covers detail → reader navigation without letting a stale flag linger. */
        const val CACHE_TTL_NANOS = 2 * 60 * 1_000_000_000L

        /** Enough for the screen behind plus a couple of back-stack entries. */
        const val CACHE_CAPACITY = 4
    }
}
