package com.example.nhentai.data.remote

import com.example.nhentai.domain.model.CdnConfig

/**
 * Assembles image URLs from the CDN hosts returned by `GET /config`.
 *
 * nhentai serves media from several interchangeable subdomains (`i1`/`i2`/`i3`
 * for pages, `t1`/`t2`/`t3` for thumbnails). Hard-coding one of them is fragile,
 * so every URL goes through here.
 *
 * Path layouts:
 * - cover/thumbnail: `{thumbServer}/galleries/{mediaId}/cover.{ext}`
 * - page image:      `{imageServer}/galleries/{mediaId}/{page.path}`
 * - page thumbnail:  `{thumbServer}/galleries/{mediaId}/{page.thumbnail}`
 */
class ImageUrlBuilder(private val config: CdnConfig = CdnConfig.Fallback) {

    private val imageServers: List<String> = config.imageServers
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }

    private val thumbServers: List<String> = config.thumbServers
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }

    /** Deterministic host pick, so the same gallery keeps hitting the same CDN. */
    private fun imageHost(key: String): String =
        pick(imageServers, key) ?: FALLBACK_IMAGE_HOST

    private fun thumbHost(key: String): String =
        pick(thumbServers, key) ?: FALLBACK_THUMB_HOST

    /**
     * @param thumbnail the `thumbnail` field from `GalleryListItem`, already a
     *   relative path such as `galleries/123456/cover.jpg`.
     *
     * Paths from the API already carry their extension, so nothing is appended.
     * `GalleryDetailResponse.thumbnail.path` is used for the cover, and appending
     * a suffix there produced `cover.webp.webp`.
     */
    fun thumbnailUrl(mediaId: String, thumbnail: String): String =
        resolveUrl(mediaId, thumbnail, ::thumbHost)

    /** Full-size page image. [path] is `PageInfo.path`. */
    fun pageImageUrl(mediaId: String, path: String): String =
        resolveUrl(mediaId, path, ::imageHost)

    /** Downscaled page image. [thumbnail] is `PageInfo.thumbnail`. */
    fun pageThumbnailUrl(mediaId: String, thumbnail: String): String =
        resolveUrl(mediaId, thumbnail, ::thumbHost)

    private inline fun resolveUrl(
        mediaId: String,
        rawPath: String,
        hostFor: (String) -> String,
    ): String {
        val trimmed = rawPath.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.isAbsoluteHttpUrl()) return trimmed
        return "${hostFor(mediaId)}/${trimmed.trimStart('/')}"
    }

    private fun String.isAbsoluteHttpUrl(): Boolean =
        startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)

    /**
     * Cover image path from `GalleryDetailResponse.cover.path`.
     *
     * The API currently returns a doubled extension here (`cover.webp.webp`)
     * while every other path is correct, so the tail is normalised. nhentai's CDN
     * tolerates the duplicate, but relying on that would break the moment they fix
     * it, and it pollutes the disk cache with a second entry per cover.
     */
    fun coverUrl(mediaId: String, coverPath: String): String =
        thumbnailUrl(mediaId, collapseDuplicatedExtension(coverPath))

    /**
     * Reduces `cover.webp.webp` to `cover.webp`.
     *
     * Only collapses when the *whole trailing segment* repeats, so genuine names
     * containing dots (e.g. `page.001.jpg`) are left alone.
     */
    private fun collapseDuplicatedExtension(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return trimmed

        val suffixIndex = trimmed.indexOfAny(QUERY_OR_FRAGMENT_CHARS)
        val base = if (suffixIndex >= 0) trimmed.substring(0, suffixIndex) else trimmed
        val suffix = if (suffixIndex >= 0) trimmed.substring(suffixIndex) else ""

        val slashIndex = base.lastIndexOf('/')
        val lastDot = base.lastIndexOf('.')
        if (lastDot <= slashIndex + 1 || lastDot == base.lastIndex) return trimmed

        val secondLastDot = base.lastIndexOf('.', lastDot - 1)
        if (secondLastDot <= slashIndex + 1) return trimmed

        val extLen = base.length - (lastDot + 1)
        if (extLen <= 0 || lastDot - (secondLastDot + 1) != extLen) return trimmed
        if (!base.regionMatches(secondLastDot + 1, base, lastDot + 1, extLen, ignoreCase = true)) {
            return trimmed
        }

        return base.substring(0, lastDot) + suffix
    }

    private fun pick(hosts: List<String>, key: String): String? = when {
        hosts.isEmpty() -> null
        hosts.size == 1 -> hosts.first()
        else -> {
            val index = (key.hashCode().toLong() and 0x7fffffffL) % hosts.size
            hosts[index.toInt()]
        }
    }

    private companion object {
        const val FALLBACK_IMAGE_HOST = "https://i1.nhentai.net"
        const val FALLBACK_THUMB_HOST = "https://t1.nhentai.net"
        val QUERY_OR_FRAGMENT_CHARS = charArrayOf('?', '#')
    }
}
