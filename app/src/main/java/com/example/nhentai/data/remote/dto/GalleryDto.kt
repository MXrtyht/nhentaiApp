package com.example.nhentai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GalleryListItem` — lightweight gallery used by every list endpoint
 * (`/galleries`, `/search`, `/favorites`, ...).
 *
 * Note that only `tag_ids` is present. List cards derive the language badge from
 * those ids; full tag objects are only returned by the detail endpoint.
 */
@Serializable
data class GalleryListItemDto(
    val id: Long,
    @SerialName("media_id") val mediaId: String,
    @SerialName("english_title") val englishTitle: String,
    @SerialName("japanese_title") val japaneseTitle: String? = null,
    val thumbnail: String,
    @SerialName("thumbnail_width") val thumbnailWidth: Int,
    @SerialName("thumbnail_height") val thumbnailHeight: Int,
    @SerialName("num_pages") val numPages: Int = 0,
    @SerialName("num_favorites") val numFavorites: Int = 0,
    @SerialName("tag_ids") val tagIds: List<Long> = emptyList(),
    /** Server-side flag derived from the caller's blacklist; always false for anonymous calls. */
    val blacklisted: Boolean = false,
    val suggestion: GallerySuggestionRefDto? = null,
)

/** `GallerySuggestionRef` — the open suggestion a gallery is listed under with `sort=pending`. */
@Serializable
data class GallerySuggestionRefDto(
    val id: String,
    val score: Int,
    @SerialName("voter_count") val voterCount: Int,
    @SerialName("my_vote") val myVote: Int? = null,
)

/** `GalleryTitle` — title in multiple languages. */
@Serializable
data class GalleryTitleDto(
    val english: String,
    val japanese: String? = null,
    /** Pre-formatted display title, falls back to the Japanese title when present. */
    val pretty: String,
)

/** `CoverInfo` — cover/thumbnail image with path and dimensions. */
@Serializable
data class CoverInfoDto(
    val path: String,
    val width: Int,
    val height: Int,
)

/** `PageInfo` — a single reader page. */
@Serializable
data class PageInfoDto(
    val number: Int,
    val path: String,
    val width: Int,
    val height: Int,
    val thumbnail: String,
    @SerialName("thumbnail_width") val thumbnailWidth: Int,
    @SerialName("thumbnail_height") val thumbnailHeight: Int,
)

/**
 * `GalleryDetailResponse` — full gallery detail.
 *
 * The optional blocks (`comments`, `related`, `isFavorited`, ...) are only
 * populated when the matching values are passed in the `include` query
 * parameter: `comments,related,favorite,suggestions`.
 */
@Serializable
data class GalleryDetailDto(
    val id: Long,
    @SerialName("media_id") val mediaId: String,
    val title: GalleryTitleDto,
    val cover: CoverInfoDto,
    val thumbnail: CoverInfoDto,
    val scanlator: String = "",
    @SerialName("upload_date") val uploadDate: Long,
    val tags: List<TagDto>,
    @SerialName("num_pages") val numPages: Int,
    @SerialName("num_favorites") val numFavorites: Int,
    val pages: List<PageInfoDto> = emptyList(),
    val comments: List<CommentDto>? = null,
    @SerialName("comment_count") val commentCount: Int? = null,
    val related: List<GalleryListItemDto>? = null,
    @SerialName("is_favorited") val isFavorited: Boolean? = null,
    val suggestions: GallerySuggestionsBundleDto? = null,
)

/** `GallerySuggestionsBundle` — the tag suggestion blocks returned with `include=suggestions`. */
@Serializable
data class GallerySuggestionsBundleDto(
    val trending: List<GallerySuggestionDto> = emptyList(),
    val recent: List<GallerySuggestionDto> = emptyList(),
)

/** A single tag suggestion attached to a gallery. */
@Serializable
data class GallerySuggestionDto(
    val id: String,
    val type: String? = null,
    val name: String? = null,
    val score: Int = 0,
    @SerialName("voter_count") val voterCount: Int = 0,
    @SerialName("my_vote") val myVote: Int? = null,
    @SerialName("created_at") val createdAt: Long? = null,
)
