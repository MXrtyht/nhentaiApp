package com.example.nhentai.ui.feature.detail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.GalleryPage
import com.example.nhentai.domain.model.AuthState
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.repository.AuthRepository
import com.example.nhentai.domain.repository.DownloadRepository
import com.example.nhentai.domain.repository.GalleryRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Gallery detail: metadata, tags, favorite state and the reader entry point.
 *
 * Network budget on a cold open is a single request, by design:
 * `GET /galleries/{id}?include=comments,related,favorite` — returns metadata,
 * tag objects, related galleries, and favorite status together.
 */
@HiltViewModel
class DetailViewModel @Inject constructor(
    private val galleryRepository: GalleryRepository,
    private val authRepository: AuthRepository,
    private val downloadRepository: DownloadRepository,
    private val downloadMetaStore: DownloadMetaStore,
    private val downloadPaths: DownloadPaths,
    private val readingProgress: ReadingProgressStore,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {

    val galleryId: Long = savedStateHandle.get<Long>(ARG_GALLERY_ID) ?: 0L

    /**
     * True when opened from the downloads screen.
     *
     * That screen exists to read what is already on disk, so its detail view
     * suppresses everything that needs the network -- the related strip above all,
     * which offline would be a row of unloadable covers.
     */
    private val isOffline: Boolean = savedStateHandle.get<Boolean>(ARG_OFFLINE) ?: false

    private val _uiState = MutableStateFlow(DetailUiState(isOffline = isOffline))
    val uiState: StateFlow<DetailUiState> = _uiState.asStateFlow()

    private val _effects = Channel<DetailEffect>(Channel.BUFFERED)
    val effects: Flow<DetailEffect> = _effects.receiveAsFlow()

    init {
        // Mirror the sign-in state for as long as this screen lives.
        //
        // Read as a flow rather than once in `load()`. A one-shot read races
        // every way the state can change while the screen is open -- the user
        // signing out from Settings, a session expiring mid-browse -- and the
        // favourite button would keep acting on a value that stopped being true
        // the moment the screen opened. `AuthRepository.authState` is the single
        // source of truth for "is there a usable credential"; nothing else may
        // keep a second copy of that answer.
        viewModelScope.launch {
            authRepository.authState.collect { state ->
                _uiState.update { it.copy(isSignedIn = state is AuthState.SignedIn) }
            }
        }

        load()
    }

    fun load() {
        _uiState.update {
            it.copy(
                isLoading = true,
                error = null,
            )
        }

        viewModelScope.launch {
            if (isOffline) {
                // Opened from the downloads tab, so the saved metadata is the
                // source. No request is made: this screen exists to read what is on
                // disk, and it has to open with the radio off.
                val saved = withContext(Dispatchers.IO) { downloadMetaStore.read(galleryId) }

                if (saved != null) {
                    // One directory listing feeds the cover, the preview strip and
                    // the detail page list. Calling existingPages()/coverFile()
                    // again for each of those multiplied the syscalls on FUSE
                    // storage and made this path scan the same folder up to five
                    // times per open.
                    val pageFiles = withContext(Dispatchers.IO) {
                        downloadPaths.existingPages(galleryId)
                            .filterValues { file -> file.length() > 0 }
                    }
                    val cover = pageFiles.minByOrNull { it.key }?.value

                    _uiState.update {
                        it.copy(
                            isLoading = false,
                            detail = saved.toDetail(pageFiles),
                            coverFile = cover,
                            // The preview strip draws from these, so opening a
                            // page from it works with the radio off.
                            pageFiles = pageFiles,
                            // Derived from the same listing; this avoids a second
                            // meta read and directory scan through isDownloaded().
                            isDownloaded = saved.pageCount > 0 && pageFiles.size >= saved.pageCount,
                            // Always empty offline; see the note on the field.
                            related = emptyList(),
                            error = null,
                        )
                    }
                    observeReadingProgress()
                } else {
                    // No metadata: the folder was removed while this screen was
                    // queued, or this is not actually a download. Either way there
                    // is nothing to show offline, so fall through to the network.
                    loadFromNetwork()
                }
            } else {
                // Opened by browsing: stream it, exactly as before. The disk is not
                // consulted, so a gallery that also happens to be saved looks no
                // different here than one that is not.
                loadFromNetwork()
            }
        }
    }

    private suspend fun loadFromNetwork() {
        // One request for the whole screen.
        //
        // `include=comments,related,favorite` returns the tag objects, the
        // related galleries and the favourite flag together, so there is nothing
        // to fan out afterwards. The old code issued a second call for `related`
        // and a third for tag names even though both were already in this payload.
        galleryRepository.getGalleryDetail(galleryId).fold(
            onSuccess = { detail ->
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        detail = detail,
                        related = detail.related.orEmpty(),
                        error = null,
                    )
                }
                refreshDownloadState()
                observeReadingProgress()
                // refreshDownloadState() loads the local cover when it detects a
                // completed download; calling loadLocalCoverIfPresent() here too
                // scanned the same folder twice.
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

    /**
     * Re-reads whether this gallery is already on disk.
     *
     * Separate from [load] so it can be called after a download finishes without
     * refetching the whole detail payload.
     */
    fun refreshDownloadState() {
        viewModelScope.launch {
            val downloaded = downloadRepository.isDownloaded(galleryId)
            _uiState.update { it.copy(isDownloaded = downloaded) }
            if (downloaded) loadLocalCoverIfPresent()
        }
    }

    /**
     * Points the cover at the first page on disk, when there is one.
     *
     * Runs whenever a completed download is detected, not only on the offline path:
     * the same gallery reached from browsing may also be downloaded, and the local
     * file is both cheaper and more reliable than the CDN copy. `coverFile` already
     * picks the lowest page number present, so an interrupted download still has a
     * cover as soon as one page is down.
     */
    private fun loadLocalCoverIfPresent() {
        viewModelScope.launch {
            val cover = withContext(Dispatchers.IO) { downloadPaths.coverFile(galleryId) }
            if (cover != null) {
                _uiState.update { it.copy(coverFile = cover) }
            }
        }
    }

    /**
     * Queues this gallery for offline reading.
     *
     * The repository returns as soon as the work is queued, not when the pages have
     * arrived -- the downloads screen is where progress is watched, and blocking
     * this screen on a multi-hundred-page transfer would be wrong.
     *
     * It can still fail immediately, though: `download` checks that the server is
     * reachable before queueing, so a device whose proxy has gone away finds out
     * here rather than through a worker that silently gives up later.
     */
    fun download() {
        val state = _uiState.value
        if (state.isDownloadStarting || state.isDownloaded || state.detail == null) return

        _uiState.update { it.copy(isDownloadStarting = true) }

        viewModelScope.launch {
            downloadRepository.download(galleryId).fold(
                onSuccess = {
                    _uiState.update { it.copy(isDownloadStarting = false) }
                    // No message on success. Download outcomes are shown on the
                    // downloads screen -- a card that turns into its finished state
                    // -- and nothing is announced over the rest of the app. Saying
                    // "queued" here as well would be the same news twice.
                },
                onFailure = { throwable ->
                    _uiState.update { it.copy(isDownloadStarting = false) }
                    // This one *is* local, and deliberately: the repository refused
                    // the request before queueing anything (unreachable server, or
                    // no room left), so no global event was emitted and nobody else
                    // will report it. The message names the reason on the button
                    // that was pressed.
                    _effects.send(DetailEffect.ShowMessage(throwable.toDownloadMessage()))
                },
            )
        }
    }

    fun toggleJapaneseTitle() {
        _uiState.update { it.copy(showJapaneseTitle = !it.showJapaneseTitle) }
    }

    /**
     * Reports that the title was put on the clipboard.
     *
     * The clipboard itself is written by the screen: `ClipboardManager` is an
     * Android object, and keeping it out of here leaves this class free of a
     * `Context` it would otherwise have to hold just for one call. What the view
     * model does own is the *notice*, because a long press with no feedback reads
     * as a gesture that did not register.
     *
     * The effects channel is buffered and every `send` here is wrapped in a
     * launch, for the same reason as everywhere else on this screen: `trySend`
     * would drop the message when the buffer was momentarily full, and a copy that
     * silently said nothing is exactly the case this is here to avoid.
     */
    fun onTitleCopied() {
        viewModelScope.launch { _effects.send(DetailEffect.ShowMessage(DetailMessage.TitleCopied)) }
    }

    /**
     * Adds [tag] to the selection, or removes it when it is already there.
     *
     * Picking a tag is also what *enters* selection mode -- see
     * [DetailUiState.selectedTagIds]. There is deliberately no separate "start
     * selecting" call: the gesture is a long press on a tag, and the tag it was
     * pressed on is already the first thing selected.
     *
     * Removing the last tag leaves selection mode, which is why an empty set is a
     * legal state rather than something to guard against: backing out of the mode
     * is the same operation as deselecting its last member.
     */
    fun toggleTagSelection(tag: Tag) {
        _uiState.update { state ->
            val next = if (tag.id in state.selectedTagIds) {
                state.selectedTagIds - tag.id
            } else {
                state.selectedTagIds + tag.id
            }
            state.copy(selectedTagIds = next)
        }
    }

    /** Leaves selection mode and drops the selection with it. */
    fun clearTagSelection() {
        _uiState.update { it.copy(selectedTagIds = emptySet()) }
    }

    /**
     * Opens a search for everything picked so far.
     *
     * The selection is cleared as the search is opened, not left behind: coming
     * back from the results should land on the gallery, not on a mode the user
     * has just finished with.
     */
    fun searchSelectedTags() {
        val query = _uiState.value.selectedTagsQuery
        if (query.isBlank()) return

        viewModelScope.launch {
            _effects.send(DetailEffect.OpenSearch(query))
            _uiState.update { it.copy(selectedTagIds = emptySet()) }
        }
    }

    /**
     * Flips the favorite state.
     *
     * The button is disabled while the request is in flight so rapid taps cannot
     * desynchronise the client from the server; the server's response is
     * authoritative and overwrites the optimistic value on completion.
     */
    fun toggleFavorite() {
        val state = _uiState.value
        if (state.isFavoriteUpdating || state.detail == null) return

        if (!authRepository.isSignedIn()) {
            viewModelScope.launch {
                _effects.send(DetailEffect.ShowMessage(DetailMessage.SignInRequired))
            }
            return
        }

        val target = !state.isFavorited
        _uiState.update { it.copy(isFavoriteUpdating = true) }

        viewModelScope.launch {
            galleryRepository.setFavorite(galleryId, target).fold(
                onSuccess = { favorited ->
                    _uiState.update { current ->
                        val detail = current.detail ?: return@update current
                        val delta = if (favorited) 1 else -1
                        current.copy(
                            isFavoriteUpdating = false,
                            detail = detail.copy(
                                isFavorited = favorited,
                                favoriteCount = (detail.favoriteCount + delta).coerceAtLeast(0),
                            ),
                        )
                    }
                },
                onFailure = { throwable ->
                    _uiState.update { it.copy(isFavoriteUpdating = false) }
                    val message = when (val error = throwable as? ApiException) {
                        is ApiException.Unauthorized -> DetailMessage.FavoriteUnauthorized
                        is ApiException.RateLimited -> DetailMessage.FavoriteRateLimited
                        else -> {
                            // Anything else is a case this screen has nothing
                            // specific to say about, so it defers to the server's
                            // own sentence -- the same one the error view shows.
                            error?.let { DetailMessage.FromError(it) }
                                ?: DetailMessage.FavoriteGeneric
                        }
                    }
                    _effects.send(DetailEffect.ShowMessage(message))
                },
            )
        }
    }

    /**
     * Opens the reader.
     *
     * With no argument, continues from where this gallery was left -- that is what
     * the Read button means once it shows a page number. A page tapped in the
     * preview strip passes its own number and opens there instead.
     */
    fun openReader(page: Int? = null) {
        val target = page ?: _uiState.value.resumePage ?: 1
        viewModelScope.launch {
            _effects.send(DetailEffect.OpenReader(galleryId, target, offline = isOffline))
        }
    }

    /**
     * Mirrors the remembered page into the UI state, for as long as this screen lives.
     *
     * Collected rather than read once, because the value is written by the reader as
     * it is torn down -- at the same moment this screen resumes. A single read races
     * that write and usually arrives first, so the button would show the position
     * from the previous visit and stay wrong until the screen was reopened. Watching
     * the flow means the label corrects itself either way.
     *
     * Started once; repeat calls are no-ops.
     */
    fun observeReadingProgress() {
        if (progressJob?.isActive == true) return

        progressJob = viewModelScope.launch {
            readingProgress.all.collect { progress ->
                val mine = progress[galleryId]
                _uiState.update {
                    it.copy(
                        resumePage = mine?.page,
                        isFinished = mine?.isFinished == true,
                    )
                }
            }
        }
    }

    /** Background observer of the progress store, kept so it is started only once. */
    private var progressJob: Job? = null

    /**
     * Builds a screen's worth of detail from the saved metadata.
     *
     * The pages come from the folder, with no URLs -- this gallery is being read
     * offline, so there is nothing for a URL to point at that the file does not
     * already provide. Everything the API would have supplied that is not stored
     * (cover dimensions, comment count, favourite flag) is left at its neutral
     * value, which the screen renders as "absent" rather than guessing.
     */
    private fun DownloadMeta.toDetail(pageFiles: Map<Int, java.io.File>): GalleryDetail {
        val pages = pageFiles.toSortedMap()
            .map { (number, _) ->
                GalleryPage(
                    number = number,
                    // Unused offline: the reader only needs the number to find
                    // the file.
                    imageUrl = "",
                    thumbnailUrl = "",
                    width = 0,
                    height = 0,
                    thumbnailWidth = 0,
                    thumbnailHeight = 0,
                )
            }

        return GalleryDetail(
            id = galleryId,
            mediaId = mediaId,
            title = title.english,
            japaneseTitle = title.japanese,
            prettyTitle = title.pretty,
            coverUrl = "",
            thumbnailUrl = "",
            coverWidth = 0,
            coverHeight = 0,
            scanlator = "",
            uploadDateEpochSeconds = uploadDateEpochSeconds,
            pageCount = pageCount,
            favoriteCount = favoriteCount,
            pages = pages,
            tags = tags.map { tag ->
                Tag(
                    id = tag.id,
                    type = TagKind.fromApi(tag.type),
                    name = tag.name,
                    slug = tag.slug,
                    // Neither is stored: a usage count would be stale the moment
                    // it was written, and a description is kilobytes of prose
                    // that browsing offline never needs.
                    count = 0,
                    description = null,
                )
            },
            isFavorited = null,
            comments = null,
            commentCount = null,
            related = null,
        )
    }

    companion object {
        /** Must match the navigation argument name in the graph. */
        const val ARG_GALLERY_ID = "gallery_id"

        /** Present and true when the screen was opened from the downloads tab. */
        const val ARG_OFFLINE = "offline"
    }
}

/**
 * Message for a download that could not be started.
 *
 * The transport failure is not shown verbatim: "Failed to connect to /127.0.0.1"
 * says nothing to anyone who is not debugging, whereas naming the likely cause
 * does. The repository's other refusals already phrase themselves for humans, so
 * those pass straight through.
 */
private fun Throwable.toDownloadMessage(): DetailMessage = when (this) {
    is java.net.ConnectException,
    is java.net.NoRouteToHostException,
    is java.net.SocketTimeoutException,
    is java.net.SocketException,
    -> DetailMessage.DownloadUnreachable

    else -> DetailMessage.DownloadGeneric
}
