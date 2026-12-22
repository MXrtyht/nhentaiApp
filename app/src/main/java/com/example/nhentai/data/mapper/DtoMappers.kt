package com.example.nhentai.data.mapper

import com.example.nhentai.data.remote.ImageUrlBuilder
import com.example.nhentai.data.remote.dto.CommentDto
import com.example.nhentai.data.remote.dto.ConfigDto
import com.example.nhentai.data.remote.dto.GalleryDetailDto
import com.example.nhentai.data.remote.dto.GalleryListItemDto
import com.example.nhentai.data.remote.dto.PageInfoDto
import com.example.nhentai.data.remote.dto.PaginatedResponseDto
import com.example.nhentai.data.remote.dto.TagDto
import com.example.nhentai.domain.model.CdnConfig
import com.example.nhentai.domain.model.Comment
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.GalleryPage
import com.example.nhentai.domain.model.Language
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind

/**
 * DTO → domain mapping.
 *
 * All image URL resolution happens here so the domain models never leak raw CDN
 * paths to the UI.
 */
fun ConfigDto.toDomain(): CdnConfig = CdnConfig(
    imageServers = imageServers,
    thumbServers = thumbServers,
)

fun GalleryListItemDto.toDomain(images: ImageUrlBuilder): Gallery = Gallery(
    id = id,
    title = englishTitle.ifBlank { japaneseTitle.orEmpty() },
    japaneseTitle = japaneseTitle,
    thumbnailUrl = images.thumbnailUrl(mediaId = mediaId, thumbnail = thumbnail),
    thumbnailWidth = thumbnailWidth,
    thumbnailHeight = thumbnailHeight,
    pageCount = numPages,
    favoriteCount = numFavorites,
    tagIds = tagIds,
    isBlacklisted = blacklisted,
    // Resolved locally from the stable language tag ids — no extra request.
    language = Language.fromTagIds(tagIds),
)

fun GalleryDetailDto.toDomain(images: ImageUrlBuilder): GalleryDetail = GalleryDetail(
    id = id,
    mediaId = mediaId,
    title = title.english.ifBlank { title.pretty.ifBlank { title.japanese.orEmpty() } },
    japaneseTitle = title.japanese,
    prettyTitle = title.pretty,
    coverUrl = images.coverUrl(mediaId = mediaId, coverPath = cover.path),
    thumbnailUrl = images.thumbnailUrl(mediaId = mediaId, thumbnail = thumbnail.path),
    coverWidth = cover.width,
    coverHeight = cover.height,
    scanlator = scanlator,
    uploadDateEpochSeconds = uploadDate,
    pageCount = numPages,
    favoriteCount = numFavorites,
    pages = pages.map { it.toDomain(mediaId, images) }.sortedByNumberIfNeeded(),
    tags = tags.map { it.toDomain() },
    isFavorited = isFavorited,
    comments = comments?.map { it.toDomain() },
    commentCount = commentCount,
    related = related?.map { it.toDomain(images) },
)

fun PageInfoDto.toDomain(mediaId: String, images: ImageUrlBuilder): GalleryPage = GalleryPage(
    number = number,
    imageUrl = images.pageImageUrl(mediaId = mediaId, path = path),
    thumbnailUrl = images.pageThumbnailUrl(mediaId = mediaId, thumbnail = thumbnail),
    width = width,
    height = height,
    thumbnailWidth = thumbnailWidth,
    thumbnailHeight = thumbnailHeight,
)

fun TagDto.toDomain(): Tag = Tag(
    id = id,
    type = TagKind.fromApi(type),
    name = name,
    slug = slug,
    count = count,
    description = description,
)

fun CommentDto.toDomain(): Comment = Comment(
    id = id,
    galleryId = galleryId,
    authorName = poster.username,
    authorAvatarUrl = poster.avatarUrl,
    postedAtEpochSeconds = postDate,
    body = body,
)

/** Maps a paginated envelope, remembering which page was requested. */
fun <Dto, Domain> PaginatedResponseDto<Dto>.toDomain(
    requestedPage: Int,
    mapper: (Dto) -> Domain,
): Paged<Domain> = Paged(
    items = result.map(mapper),
    page = requestedPage,
    totalPages = numPages,
    total = total,
)

private fun List<GalleryPage>.sortedByNumberIfNeeded(): List<GalleryPage> {
    for (i in 1 until size) {
        if (this[i].number < this[i - 1].number) return sortedBy { it.number }
    }
    return this
}
