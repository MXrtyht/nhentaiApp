package com.example.nhentai.ui.feature.reader

import com.example.nhentai.data.preferences.OverviewColumns
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.GalleryPage
import java.io.File

/**
 * One page as the reader will draw it.
 *
 * [source] is whatever Coil should load: a downloaded [File] when the page is on
 * disk, a local archive entry, or the network URL. Resolving it once here rather than inside the
 * composable keeps the decision testable and stops every recomposition from
 * touching the filesystem.
 *
 * Everything else is carried over from [GalleryPage] so the reader can reserve a
 * page's slot before its bitmap decodes.
 */
data class ReaderPage(
    val number: Int,
    /** A local [File], a [ComicArchive.Page], or an image URL string. */
    val source: Any,
    val width: Int,
    val height: Int,
    val thumbnailUrl: String? = null,
) {
    /** True when this page is being read from disk rather than the network. */
    val isLocal: Boolean get() = source is File || source is ComicArchive.Page

    /**
     * Height divided by width, used to reserve the page's slot before it loads.
     *
     * Note this is the inverse of what `Modifier.aspectRatio` takes; see
     * [wordAspectRatio].
     */
    val heightToWidthRatio: Float
        get() = if (width > 0) height.toFloat() / width else 1.4f
}

/**
 * State of the full-screen reader.
 *
 * [pages] is the whole page list, held as metadata only -- the bitmaps are owned
 * by Coil and bounded by its cache, so a ten-thousand-page gallery costs a few
 * hundred kilobytes here rather than gigabytes.
 */
data class ReaderUiState(
    val isLoading: Boolean = true,
    /** 0-based index of the page currently shown. */
    val currentIndex: Int = 0,
    val pages: List<ReaderPage> = emptyList(),
    val galleryTitle: String = "",
    val error: ApiException? = null,
    /**
     * True when the reader was opened for a download whose folder no longer
     * exists.
     *
     * A flag rather than an [ApiException]: every other failure here is a network
     * or server problem with a server-authored description, whereas this one is a
     * local fact with a fixed, translateable explanation.
     */
    val isDownloadMissing: Boolean = false,
    /**
     * When true the system bars are hidden and the chrome overlay is gone, leaving
     * only artwork. Toggled by tapping the image.
     */
    val isImmersive: Boolean = false,
    /**
     * Draws a 45% black mask over the artwork.
     *
     * Mirrored from [com.example.nhentai.data.preferences.ReaderSettings.dimEnabled]
     * rather than read from the preference directly at the draw site. The screen
     * already has this state object, and a second subscription to the same
     * DataStore inside the reader would be two flows describing one value -- with
     * no guarantee they arrive in the same frame.
     */
    val dimEnabled: Boolean = false,
    val overviewColumns: List<Int> = OverviewColumns.defaults,
) {
    val pageCount: Int get() = pages.size
    val hasPages: Boolean get() = pages.isNotEmpty()

    /** 1-based page number for display. */
    val currentPageNumber: Int get() = (currentIndex + 1).coerceAtMost(pageCount)

    val canGoPrevious: Boolean get() = currentIndex > 0
    val canGoNext: Boolean get() = currentIndex < pageCount - 1

    /** Human-readable indicator, e.g. "12 / 180". */
    val pageLabel: String
        get() = if (hasPages) "$currentPageNumber / $pageCount" else ""
}

/**
 * One-shot events that must not replay on recomposition.
 *
 * [ShowMessage] carries no payload: the reader has exactly one thing to announce,
 * and it is a string resource the screen resolves itself. A finished string here
 * would be frozen in the language that was selected when it was raised.
 */
sealed interface ReaderEffect {
    data object ShowMessage : ReaderEffect
}
