package com.example.nhentai.ui.feature.reader

import android.graphics.BitmapFactory
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.repository.GalleryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject

/**
 * Reader screen: full-screen, page-by-page image viewing.
 *
 * Holds only page *metadata*. The bitmaps are decoded and cached by Coil, whose
 * memory cache is bounded, so the number of pages does not drive memory use --
 * only the number of pages visible at once does.
 *
 * Offline reading uses local files and their saved dimensions. Online reading
 * gets the image URLs and dimensions from the gallery API.
 */
@HiltViewModel
class ReaderViewModel @Inject constructor(
    private val galleryRepository: GalleryRepository,
    private val downloadPaths: DownloadPaths,
    private val downloadMetaStore: DownloadMetaStore,
    private val readingProgress: ReadingProgressStore,
    val preferences: com.example.nhentai.data.preferences.ReaderPreferences,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    private val galleryId: Long = savedStateHandle.get<Long>(ARG_GALLERY_ID) ?: 0L

    /**
     * An explicit page to open, or null when the caller did not choose one.
     *
     * Null matters: a caller passing 1 means "open the first page", which is not
     * the same as "open wherever I left off". Distinguishing the two lets the
     * remembered position apply to an ordinary open without overriding a specific
     * request -- tapping page 12 in the preview strip must still go to page 12.
     */
    private val requestedPage: Int? = savedStateHandle.get<Int>(ARG_PAGE)?.takeIf { it > 0 }

    /**
     * Which source to read from, decided by where the reader was opened.
     *
     * Opened from the downloads screen, the saved pages are the whole point and
     * the network is never touched. Opened from anywhere else, the gallery is being
     * streamed and the disk is irrelevant -- a gallery downloaded weeks ago should
     * not change what browsing it normally looks like.
     *
     * Deciding by entry point rather than by "is it on disk" keeps both paths
     * predictable: the same gallery does not silently switch sources because a
     * download happened to finish.
     */
    private val isOffline: Boolean = savedStateHandle.get<Boolean>(ARG_OFFLINE) ?: false

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    private val _effects = Channel<ReaderEffect>(Channel.BUFFERED)
    val effects: Flow<ReaderEffect> = _effects.receiveAsFlow()

    init {
        load()
        observeDim()
    }

    /**
     * Keeps [ReaderUiState.dimEnabled] in step with the preference.
     *
     * Subscribed here rather than read once at load: the reader can be left in the
     * back stack while the user changes the switch, and coming back to a screen
     * that still draws the old mask would be a setting that only half applied. The
     * flow is collected for the life of the view model and writes a single boolean,
     * so keeping it live costs nothing.
     *
     * The initial value would otherwise be `false` for one frame -- long enough to
     * draw the artwork undimmed and then blink a mask over it -- so the state is
     * updated as soon as DataStore emits, before the pages finish loading.
     */
    private fun observeDim() {
        viewModelScope.launch {
            preferences.settings
                .map { it.dimEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    _uiState.update { it.copy(dimEnabled = enabled) }
                }
        }
    }

    fun load() {
        _uiState.update { it.copy(isLoading = true, error = null) }

        viewModelScope.launch {
            if (isOffline) {
                // Opened from the downloads screen: the files are the source, full
                // stop. No request is made, so this works with the radio off and
                // does not spend traffic re-fetching what is already here.
                val onDisk = withContext(Dispatchers.IO) {
                    downloadPaths.existingPages(galleryId).filterValues { it.length() > 0 }
                }

                if (onDisk.isEmpty()) {
                    // The folder is gone or unreadable -- the download was deleted
                    // while this gallery was open, most likely. That is a real
                    // failure, and the only honest thing to show.
                    //
                    // A `NotFound` with no message: the screen renders this case
                    // from a resource ("This download is gone"), so any text put
                    // here would never be read -- and could not be translated.
                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            error = null,
                            isDownloadMissing = true,
                        )
                    }
                } else {
                    loadFromDisk(onDisk)
                }
            } else {
                // Opened by browsing: stream it. The disk is not consulted at all,
                // so a gallery that also happens to be saved looks exactly like a
                // gallery that is not.
                loadFromNetwork()
            }
        }
    }

    private suspend fun loadFromDisk(onDisk: Map<Int, File>) {
        val start = resolveStartIndex(onDisk.size)
        val meta = downloadMetaStore.read(galleryId)?.takeIf { it.galleryId == galleryId }
        val pages = withContext(Dispatchers.IO) {
            onDisk.toSortedMap().entries.mapIndexed { index, (number, file) ->
                val size = meta?.pageSizes?.get(number)
                when {
                    size != null && size.width > 0 && size.height > 0 ->
                        ReaderPage(number, file, size.width, size.height)
                    // For older downloads, reserve accurate slots around the
                    // resume position. Coil supplies the rest as pages enter view.
                    index in (start - HEADER_RADIUS)..(start + HEADER_RADIUS) -> {
                        val (width, height) = decodeImageBounds(file)
                        ReaderPage(number, file, width, height)
                    }
                    else -> ReaderPage(number, file, 0, 0)
                }
            }
        }

        _uiState.update {
            it.copy(
                isLoading = false,
                pages = pages,
                currentIndex = start,
                galleryTitle = meta?.title?.pretty.orEmpty(),
                error = null,
            )
        }
    }

    private fun decodeImageBounds(file: File): Pair<Int, Int> {
        val options = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
        return options.outWidth.coerceAtLeast(0) to options.outHeight.coerceAtLeast(0)
    }

    /**
     * Which page to open at.
     *
     * An explicit request wins -- tapping page 12 in the preview strip has to open
     * page 12. Otherwise the remembered position is used, so returning to a gallery
     * continues where it was left. Falling back to the first page covers a gallery
     * that has never been opened.
     *
     * A gallery remembered as *finished* also opens at the first page. Its stored
     * page is the last one, and honouring that literally would drop the reader at the
     * end of a book it has already read -- with no way back except scrolling. Starting
     * over is the only useful interpretation of "open the gallery I finished".
     */
    private suspend fun resolveStartIndex(pageCount: Int): Int {
        val remembered = readingProgress.progressFor(galleryId)
        val resumePage = if (remembered?.isFinished == true) null else remembered?.page

        val page = requestedPage ?: resumePage ?: 1
        return (page - 1).coerceIn(0, (pageCount - 1).coerceAtLeast(0))
    }

    /**
     * Opens a gallery from the API, for a reader opened by browsing.
     *
     * The saved folder is not consulted: this path exists for galleries that were
     * never downloaded, and mixing the two would mean the same gallery behaved
     * differently depending on whether a download had finished.
     */
    private suspend fun loadFromNetwork() {
        galleryRepository.getGalleryDetail(galleryId).fold(
            onSuccess = { detail ->
                val pages = detail.pages.map { page ->
                    ReaderPage(
                        number = page.number,
                        source = page.imageUrl,
                        width = page.width,
                        height = page.height,
                    )
                }

                _uiState.update {
                    it.copy(
                        isLoading = false,
                        pages = pages,
                        currentIndex = resolveStartIndex(pages.size),
                        galleryTitle = detail.title,
                        error = null,
                    )
                }
            },
            onFailure = { throwable ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        error = throwable as? ApiException ?: ApiException.Unknown(throwable),
                    )
                }
            },
        )
    }

    /** Called by the pager as the user settles on a new page. */
    fun onPageChanged(index: Int) {
        _uiState.update { current ->
            if (index == current.currentIndex) current else current.copy(currentIndex = index)
        }
    }

    /** Taps on the artwork toggle the immersive mode. */
    fun toggleImmersive() {
        _uiState.update { it.copy(isImmersive = !it.isImmersive) }
    }

    /**
     * Saves where the reader stopped, once the screen is going away.
     *
     * Written here rather than on every page change: scrolling a long gallery
     * would otherwise mean a disk write every few hundred milliseconds, for a value
     * that is only read the next time the gallery is opened.
     *
     * The write is handed to the store's own scope because `onCleared` runs after
     * `viewModelScope` is cancelled -- launching there would drop it.
     */
    override fun onCleared() {
        val state = _uiState.value
        if (state.pages.isEmpty()) return

        readingProgress.recordInBackground(
            galleryId = galleryId,
            page = state.currentIndex + 1,
            pageCount = state.pages.size,
        )
    }

    companion object {
        const val ARG_GALLERY_ID = "gallery_id"
        const val ARG_PAGE = "page"

        /** True when the reader was opened from the downloads screen. */
        const val ARG_OFFLINE = "offline"

        /** Maximum number of neighbours to probe on each side of the opening page. */
        private const val HEADER_RADIUS = 2
    }
}
