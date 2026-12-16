package com.example.nhentai.domain.model

/**
 * A single nhentai gallery match produced by reverse image search.
 */
data class ImageSearchMatch(
    val gallery: Gallery,
    val similarity: Float,
    val similarityText: String,
)
