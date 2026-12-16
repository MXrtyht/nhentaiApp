package com.example.nhentai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/**
 * Job status returned by soutubot.moe's `/api/search/jobs/{jobId}` endpoints.
 *
 * The completed response may inline the full result payload in [result]; when
 * it only carries [resultId] the result must be fetched from
 * `/api/results/{resultId}`.
 */
@Serializable
data class SoutubotJobStatusDto(
    @SerialName("job_id") val jobId: String = "",
    val state: String = "",
    @SerialName("queue_position") val queuePosition: Int? = null,
    @SerialName("active_count") val activeCount: Int? = null,
    @SerialName("active_limit") val activeLimit: Int? = null,
    @SerialName("result_id") val resultId: String? = null,
    val result: SoutubotResultDto? = null,
    /**
     * Failure detail on `failed` jobs. Kept as a raw JSON element because the
     * endpoint has returned both an object (`{"detail": "..."}`) and a plain
     * string across responses.
     */
    val error: JsonElement? = null,
)

/**
 * Search result payload returned inline by a completed job or from
 * `GET /api/results/{result_id}`.
 *
 * Only the fields the app consumes are declared; the payload is much larger
 * (query metadata, image processing details, API timings, ...), and unknown
 * keys are ignored by the JSON configuration.
 */
@Serializable
data class SoutubotResultDto(
    @SerialName("result_id") val resultId: String = "",
    val status: String = "ok",
    val partial: Boolean = false,
    val results: List<SoutubotSearchResultDto> = emptyList(),
)

/** One indexed image hit, carrying a 0–100 [score] and its source paths. */
@Serializable
data class SoutubotSearchResultDto(
    val score: Double = 0.0,
    @SerialName("path_segments") val pathSegments: List<SoutubotPathSegmentDto> = emptyList(),
)

/**
 * One source path for a hit.
 *
 * `nhentai` paths carry `external_id` = gallery id, `source_key` = `"nhentai"`,
 * a page-scoped thumbnail and display metadata (title, page count, language).
 */
@Serializable
data class SoutubotPathSegmentDto(
    @SerialName("external_id") val externalId: String? = null,
    @SerialName("page_no") val pageNo: Int? = null,
    @SerialName("source_key") val sourceKey: String? = null,
    @SerialName("source_url") val sourceUrl: String? = null,
    @SerialName("metadata_status") val metadataStatus: String? = null,
    @SerialName("thumbnail_url") val thumbnailUrl: String? = null,
    val metadata: SoutubotMetadataDto? = null,
)

/** Display metadata for a path segment. */
@Serializable
data class SoutubotMetadataDto(
    val source: SoutubotSourceDto? = null,
    val title: SoutubotTitleDto? = null,
    val facts: SoutubotFactsDto? = null,
)

@Serializable
data class SoutubotSourceDto(
    val id: String? = null,
    val key: String? = null,
    val name: String? = null,
    val url: String? = null,
)

@Serializable
data class SoutubotTitleDto(
    val primary: String? = null,
    @SerialName("japanese_or_alias") val japaneseOrAlias: String? = null,
)

@Serializable
data class SoutubotFactsDto(
    val category: String? = null,
    val language: String? = null,
    @SerialName("page_count") val pageCount: Int? = null,
)
