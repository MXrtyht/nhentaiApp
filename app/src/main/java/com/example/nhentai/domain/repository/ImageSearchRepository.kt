package com.example.nhentai.domain.repository

import com.example.nhentai.domain.model.ImageSearchMatch

/**
 * Reverse image search returning matching nhentai galleries.
 */
interface ImageSearchRepository {

    /**
     * Uploads [imageBytes] to soutubot.moe, waits for its asynchronous search job,
     * keeps only `nhentai` matches, deduplicates by gallery ID, and maps the
     * returned metadata onto [ImageSearchMatch]es.
     */
    suspend fun searchByImage(
        imageBytes: ByteArray,
        fileName: String = "search.jpg",
        mimeType: String = "image/jpeg",
    ): Result<List<ImageSearchMatch>>
}
