package com.example.nhentai.data.remote

import com.example.nhentai.data.remote.dto.SoutubotJobStatusDto
import com.example.nhentai.data.remote.dto.SoutubotResultDto
import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path

/**
 * Retrofit bindings for the soutubot.moe reverse image search API.
 *
 * The flow is asynchronous (`app.js` + live capture, 2026-12-16):
 *
 * 1. `POST /api/search/jobs/{jobId}` with a client-generated UUID v4 and a
 *    multipart image payload returns the initial job status.
 * 2. `GET /api/search/jobs/{jobId}` is polled while the state is `queued`,
 *    `uploading` or `running`.
 * 3. Once the state is `completed`, the result payload is either inlined in
 *    the job response (`result`) or fetched from
 *    `GET /api/results/{result_id}`.
 *
 * Request headers are applied by
 * [com.example.nhentai.data.remote.interceptor.SoutubotHeadersInterceptor] on the
 * dedicated soutubot OkHttp client, not on these methods.
 */
interface SoutubotApi {

    @Multipart
    @POST("api/search/jobs/{jobId}")
    suspend fun submitSearchJob(
        @Path("jobId") jobId: String,
        @Part file: MultipartBody.Part,
        @Part("image_processing_enabled") imageProcessingEnabled: RequestBody,
        @Part("factor") factor: RequestBody,
        @Part("metadata_mode") metadataMode: RequestBody,
        @Part("top_k") topK: RequestBody,
    ): SoutubotJobStatusDto

    @GET("api/search/jobs/{jobId}")
    suspend fun getSearchJob(
        @Path("jobId") jobId: String,
    ): SoutubotJobStatusDto

    @GET("api/results/{resultId}")
    suspend fun getResult(
        @Path("resultId") resultId: String,
    ): SoutubotResultDto

    companion object {
        const val BASE_URL = "https://soutubot.moe/"

        /** Standard matching (the site's "strict" mode is `1.4`). */
        const val DEFAULT_FACTOR = "1.2"
        const val METADATA_MODE_DISPLAY = "display"

        /**
         * Maximum `top_k` the site exposes. The client filters to `nhentai`
         * results itself, so asking for more candidates improves recall of the
         * site's nhentai hits.
         */
        const val DEFAULT_TOP_K = "50"

        const val IMAGE_PROCESSING_ENABLED = "true"

        const val STATE_QUEUED = "queued"
        const val STATE_UPLOADING = "uploading"
        const val STATE_RUNNING = "running"
        const val STATE_COMPLETED = "completed"
        const val STATE_FAILED = "failed"
    }
}
