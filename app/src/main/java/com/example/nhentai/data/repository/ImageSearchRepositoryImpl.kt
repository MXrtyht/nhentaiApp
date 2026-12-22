package com.example.nhentai.data.repository

import android.util.Log
import com.example.nhentai.BuildConfig
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.SoutubotApi
import com.example.nhentai.data.remote.apiCall
import com.example.nhentai.data.remote.dto.SoutubotJobStatusDto
import com.example.nhentai.data.remote.dto.SoutubotPathSegmentDto
import com.example.nhentai.data.remote.dto.SoutubotResultDto
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.ImageSearchMatch
import com.example.nhentai.domain.model.Language
import com.example.nhentai.domain.repository.ImageSearchRepository
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Default [ImageSearchRepository] backed by soutubot.moe.
 *
 * The site's API is asynchronous: a client-generated UUID is posted with the
 * image and polled until `completed`, then the result payload is read either
 * inline or from `/api/results/{result_id}`. Unlike SauceNAO's nhentai index,
 * soutubot paths carry the nhentai gallery id directly, so no title search
 * against nhentai is needed: hits are filtered to `source_key == "nhentai"`,
 * deduplicated by gallery id, and sorted by the returned similarity score.
 */
@Singleton
class ImageSearchRepositoryImpl @Inject constructor(
    private val soutubotApi: SoutubotApi,
) : ImageSearchRepository {

    override suspend fun searchByImage(
        imageBytes: ByteArray,
        fileName: String,
        mimeType: String,
    ): Result<List<ImageSearchMatch>> {
        if (imageBytes.isEmpty()) {
            return Result.failure(
                ApiException.BadRequest(code = 400, message = EMPTY_IMAGE_MESSAGE),
            )
        }

        val mediaType = mimeType.toMediaTypeOrNull() ?: IMAGE_JPEG_MEDIA_TYPE
        val filePart = MultipartBody.Part.createFormData(
            name = "file",
            filename = fileName,
            body = imageBytes.toRequestBody(mediaType),
        )
        val jobId = UUID.randomUUID().toString()

        val submitResult = apiCall {
            soutubotApi.submitSearchJob(
                jobId = jobId,
                file = filePart,
                imageProcessingEnabled = SoutubotApi.IMAGE_PROCESSING_ENABLED.toRequestBody(TEXT_PLAIN_MEDIA_TYPE),
                factor = SoutubotApi.DEFAULT_FACTOR.toRequestBody(TEXT_PLAIN_MEDIA_TYPE),
                metadataMode = SoutubotApi.METADATA_MODE_DISPLAY.toRequestBody(TEXT_PLAIN_MEDIA_TYPE),
                topK = SoutubotApi.DEFAULT_TOP_K.toRequestBody(TEXT_PLAIN_MEDIA_TYPE),
            )
        }
        val initialStatus = submitResult.getOrElse { return Result.failure(it) }

        val payload = awaitResult(jobId, initialStatus).getOrElse { return Result.failure(it) }

        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "Soutubot result=${payload.resultId}, status=${payload.status}, " +
                    "partial=${payload.partial}, results=${payload.results.size}",
            )
        }

        return Result.success(extractMatches(payload))
    }

    /**
     * Polls the job until it reaches a terminal state. The response may inline
     * the result payload, or only carry `result_id` for a second request.
     */
    private suspend fun awaitResult(
        jobId: String,
        initialStatus: SoutubotJobStatusDto,
    ): Result<SoutubotResultDto> {
        var status = initialStatus
        var polls = 0
        var consecutiveTransientErrors = 0

        while (true) {
            when (status.state) {
                SoutubotApi.STATE_COMPLETED -> return loadResult(status)
                SoutubotApi.STATE_FAILED -> return Result.failure(
                    ApiException.Server(
                        code = 502,
                        message = status.error.asMessage() ?: JOB_FAILED_MESSAGE,
                    ),
                )
                SoutubotApi.STATE_QUEUED,
                SoutubotApi.STATE_UPLOADING,
                SoutubotApi.STATE_RUNNING,
                -> Unit
                else -> return Result.failure(
                    ApiException.Serialization(
                        IllegalStateException("Unexpected soutubot job state: '${status.state}'"),
                    ),
                )
            }

            if (polls >= MAX_POLL_ATTEMPTS) {
                return Result.failure(
                    ApiException.Server(code = 504, message = JOB_TIMEOUT_MESSAGE),
                )
            }

            delay(POLL_INTERVAL_MS)
            polls++
            val pollResult = apiCall { soutubotApi.getSearchJob(jobId) }
            val nextStatus = pollResult.getOrNull()
            if (nextStatus != null) {
                consecutiveTransientErrors = 0
                status = nextStatus
            } else {
                val error = pollResult.exceptionOrNull()
                val retryable = error is ApiException && error.isRetryable
                if (retryable && consecutiveTransientErrors < MAX_TRANSIENT_POLL_ERRORS && polls < MAX_POLL_ATTEMPTS) {
                    consecutiveTransientErrors++
                    continue
                }
                return Result.failure(error ?: ApiException.Unknown())
            }
        }
    }

    private suspend fun loadResult(status: SoutubotJobStatusDto): Result<SoutubotResultDto> {
        status.result?.let { return Result.success(it) }

        val resultId = status.resultId?.trim()?.takeIf { it.isNotEmpty() }
            ?: return Result.failure(
                ApiException.Serialization(
                    IllegalStateException("Soutubot job completed without a result"),
                ),
            )

        return apiCall { soutubotApi.getResult(resultId) }
    }

    /**
     * Keeps only nhentai paths with a score matching the site's own main-results
     * cutoff (it folds hits below 28 into a hidden "low similarity" section),
     * collapses duplicate gallery ids to their best score, and sorts descending.
     */
    internal fun extractMatches(payload: SoutubotResultDto): List<ImageSearchMatch> {
        val bestByGalleryId = LinkedHashMap<Long, ImageSearchMatch>()

        for (hit in payload.results) {
            val score = hit.score.toFloat()
            if (!score.isFinite() || score < MIN_SIMILARITY) continue

            for (segment in hit.pathSegments) {
                val sourceKey = segment.sourceKey?.trim()?.takeIf { it.isNotEmpty() }
                    ?: segment.metadata?.source?.key?.trim()?.takeIf { it.isNotEmpty() }
                if (!SOURCE_NHENTAI.equals(sourceKey, ignoreCase = true)) continue

                val galleryId = segment.externalId?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                    ?: segment.metadata?.source?.id?.trim()?.toLongOrNull()?.takeIf { it > 0L }
                    ?: continue

                val existing = bestByGalleryId[galleryId]
                if (existing != null && score <= existing.similarity) continue

                bestByGalleryId[galleryId] = ImageSearchMatch(
                    gallery = buildGallery(galleryId, segment),
                    similarity = score,
                    similarityText = formatSimilarity(score),
                )
            }
        }

        return bestByGalleryId.values
            .sortedByDescending { it.similarity }
            .take(MAX_MATCHES)
    }

    private fun buildGallery(
        galleryId: Long,
        segment: SoutubotPathSegmentDto,
    ): Gallery {
        val primaryTitle = segment.metadata?.title?.primary
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val aliasTitle = segment.metadata?.title?.japaneseOrAlias
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val title = primaryTitle ?: aliasTitle ?: "nhentai #$galleryId"

        return Gallery(
            id = galleryId,
            title = title,
            japaneseTitle = aliasTitle?.takeIf { it != title },
            thumbnailUrl = segment.thumbnailUrl?.trim().orEmpty(),
            thumbnailWidth = 0,
            thumbnailHeight = 0,
            pageCount = (segment.metadata?.facts?.pageCount ?: 0).coerceAtLeast(0),
            favoriteCount = 0,
            tagIds = emptyList(),
            isBlacklisted = false,
            language = segment.metadata?.facts?.language?.let(::parseLanguage),
            isFavorited = false,
        )
    }

    private fun parseLanguage(rawLanguage: String): Language? {
        val language = rawLanguage.trim()
        if (language.isEmpty()) return null
        val normalized = language.replace(' ', '_').replace('-', '_')
        return Language.entries.firstOrNull {
            it != Language.TRANSLATED &&
                (it.name.equals(normalized, ignoreCase = true) ||
                    it.displayName.equals(language, ignoreCase = true))
        }
    }

    private fun formatSimilarity(similarity: Float): String =
        String.format(Locale.US, "%.1f%%", similarity)

    private fun JsonElement?.asMessage(): String? {
        val primitive = this as? JsonPrimitive
        if (primitive != null) {
            return primitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
        }
        val obj = this as? JsonObject ?: return null
        for (key in ERROR_MESSAGE_KEYS) {
            val value = (obj[key] as? JsonPrimitive)?.contentOrNull?.trim()
            if (!value.isNullOrEmpty()) return value
        }
        return null
    }

    companion object {
        private const val TAG = "ImageSearchRepo"
        private const val SOURCE_NHENTAI = "nhentai"
        private const val EMPTY_IMAGE_MESSAGE = "Image is empty"
        private const val JOB_FAILED_MESSAGE = "Soutubot search failed"
        private const val JOB_TIMEOUT_MESSAGE = "Soutubot search timed out"
        private val IMAGE_JPEG_MEDIA_TYPE = "image/jpeg".toMediaTypeOrNull()
        private val TEXT_PLAIN_MEDIA_TYPE = "text/plain".toMediaTypeOrNull()
        private val ERROR_MESSAGE_KEYS = listOf("detail", "message", "error")

        internal const val MIN_SIMILARITY = 28.0f
        internal const val MAX_MATCHES = 50
        internal const val POLL_INTERVAL_MS = 1_000L
        internal const val MAX_POLL_ATTEMPTS = 60
        internal const val MAX_TRANSIENT_POLL_ERRORS = 2
    }
}
