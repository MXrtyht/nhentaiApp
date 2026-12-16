package com.example.nhentai.testutil

import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.DownloadProgress
import com.example.nhentai.domain.model.DownloadedGallery
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.GalleryPage
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.repository.DownloadRepository
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.GallerySortOrder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Collaborators that fail on every call.
 *
 * A view model has several dependencies a given test does not care about. Handing
 * it a working fake for each would be more code than the behaviour under test, and
 * one that quietly returned empty data would let a test pass while exercising
 * nothing.
 *
 * They return a failed [Result] rather than throwing. That is not incidental: the
 * repository contract says every method folds its failures into `Result`, and a
 * fake that threw instead would exercise a path the real implementation never
 * takes. The first version of this file did throw, and the tests failed on an
 * exception escaping `viewModelScope` rather than on the assertion.
 */
private fun offline(method: String): ApiException =
    ApiException.Network(java.io.IOException("$method not stubbed"))

/** Every call fails with a network error. */
class FailingGalleryRepository : GalleryRepository {

    override suspend fun getLatestGalleries(
        page: Int,
        sort: GallerySortOrder,
        perPage: Int,
    ): Result<Paged<Gallery>> = Result.failure(offline("getLatestGalleries"))

    override suspend fun getGalleryDetail(galleryId: Long): Result<GalleryDetail> =
        Result.failure(offline("getGalleryDetail"))

    override suspend fun search(
        query: String,
        sort: GallerySortOrder,
        page: Int,
    ): Result<Paged<Gallery>> = Result.failure(offline("search"))

    override suspend fun suggestTags(
        query: String,
        type: TagKind?,
        limit: Int,
    ): Result<List<Tag>> = Result.failure(offline("suggestTags"))

    override suspend fun getFavorites(query: String?, page: Int): Result<Paged<Gallery>> =
        Result.failure(offline("getFavorites"))

    override suspend fun isFavorited(galleryId: Long): Result<Boolean> =
        Result.failure(offline("isFavorited"))

    override suspend fun setFavorite(galleryId: Long, favorite: Boolean): Result<Boolean> =
        Result.failure(offline("setFavorite"))
}

/** Reports nothing downloaded, and refuses to queue anything. */
class FailingDownloadRepository : DownloadRepository {

    override fun downloadedGalleries(): Flow<List<DownloadedGallery>> = MutableStateFlow(emptyList())

    override fun activeDownloads(): Flow<List<DownloadProgress>> = MutableStateFlow(emptyList())

    override suspend fun download(galleryId: Long, restart: Boolean): Result<Unit> =
        Result.failure(offline("download"))

    override suspend fun cancel(galleryId: Long): Result<Unit> = Result.success(Unit)
    override suspend fun delete(galleryId: Long): Result<Unit> = Result.success(Unit)
    override suspend fun deleteAll(): Result<Unit> = Result.success(Unit)
    override suspend fun downloadedGalleriesCount(): Int = 0
    override suspend fun isDownloaded(galleryId: Long): Boolean = false
    override suspend fun refreshDownloads() = Unit
    override suspend fun totalBytes(): Long = 0L
}

/** A page with the fields the reader cares about. */
fun testPage(number: Int, width: Int = 1200, height: Int = 1700): GalleryPage = GalleryPage(
    number = number,
    imageUrl = "https://example.invalid/pages/$number.webp",
    thumbnailUrl = "https://example.invalid/thumbs/$number.webp",
    width = width,
    height = height,
    thumbnailWidth = width / 4,
    thumbnailHeight = height / 4,
)

/** A list item with everything the feed renders. */
fun testGallery(id: Long, pageCount: Int = 20): Gallery = Gallery(
    id = id,
    title = "Gallery $id",
    japaneseTitle = null,
    thumbnailUrl = "https://example.invalid/galleries/$id/cover.webp",
    thumbnailWidth = 350,
    thumbnailHeight = 500,
    pageCount = pageCount,
    favoriteCount = 0,
    tagIds = emptyList(),
    isBlacklisted = false,
)
