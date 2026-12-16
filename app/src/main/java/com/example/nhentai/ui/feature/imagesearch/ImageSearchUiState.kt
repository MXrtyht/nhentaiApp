package com.example.nhentai.ui.feature.imagesearch

import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.ImageSearchMatch

/**
 * UI state for the reverse image search results screen.
 */
data class ImageSearchUiState(
    val imageUri: String = "",
    val isLoading: Boolean = true,
    val matches: List<ImageSearchMatch> = emptyList(),
    val error: ApiException? = null,
    val isImageReadError: Boolean = false,
    val hasSearched: Boolean = false,
) {
    val showEmptyResults: Boolean
        get() = hasSearched && !isLoading && error == null && matches.isEmpty()
}
