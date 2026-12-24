package com.example.nhentai.data.local.download

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The `.meta.json` written beside a gallery's pages.
 *
 * # Why it exists at all
 *
 * The filesystem has to be able to describe itself. A database row surviving a
 * deleted folder, or a folder surviving a cleared database, are both worse than
 * the file simply not being there -- so completeness is judged by this file, not
 * by a database.
 *
 * It also carries the tags, which is what makes the downloads screen usable
 * offline: without them, a downloaded gallery is just a folder of images with no
 * indication of what it is.
 *
 * # Why the tags are trimmed
 *
 * A full `TagResponse` carries a description that can run to kilobytes and a
 * usage count that goes stale the moment it is written. Neither is needed to
 * browse a local gallery. Keeping `id` matters though: jumping to a tag's
 * listings uses the id, and resolving one from a slug needs the network.
 */
@Serializable
data class DownloadMeta(
    /** Older records without a version are v1. */
    val schemaVersion: Int = 1,
    val galleryId: Long,
    val mediaId: String,
    val title: DownloadTitle,
    @SerialName("upload_date") val uploadDateEpochSeconds: Long = 0,
    @SerialName("num_favorites") val favoriteCount: Int = 0,
    @SerialName("page_count") val pageCount: Int,
    @SerialName("downloaded_pages") val downloadedPages: Int,
    @SerialName("total_bytes") val totalBytes: Long,
    @SerialName("completed_at") val completedAtEpochSeconds: Long,
    val tags: List<DownloadTag> = emptyList(),
    /** Keyed by API page number so gaps in a partial download never shift sizes. */
    @SerialName("page_sizes") val pageSizes: Map<Int, DownloadPageSize> = emptyMap(),
)

@Serializable
data class DownloadPageSize(
    @SerialName("w") val width: Int,
    @SerialName("h") val height: Int,
)

/** The three title forms the API returns, kept as-is so the UI can pick. */
@Serializable
data class DownloadTitle(
    val english: String,
    val japanese: String? = null,
    /** Pre-formatted display title; falls back to Japanese when present. */
    val pretty: String,
)

/** A tag, reduced to what browsing offline needs. */
@Serializable
data class DownloadTag(
    val id: Long,
    val type: String,
    val name: String,
    val slug: String,
)

/** Version 2 adds optional page sizes. */
const val CURRENT_SCHEMA_VERSION = 2
