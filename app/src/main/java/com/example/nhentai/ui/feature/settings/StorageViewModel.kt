package com.example.nhentai.ui.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import coil3.SingletonImageLoader
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.preferences.StoragePreferences
import com.example.nhentai.data.storage.DiskCacheBudget
import com.example.nhentai.data.storage.ArchiveThumbnailCache
import com.example.nhentai.data.storage.ThumbnailPolicy
import com.example.nhentai.data.storage.DiskCacheBudgetResolver
import com.example.nhentai.data.storage.DiskCacheConstraintSource
import com.example.nhentai.domain.repository.DownloadRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/** Everything the storage section of Settings shows. */
data class StorageUiState(
    /** Bytes occupied by downloaded galleries. */
    val downloadsBytes: Long = 0,
    /** How many galleries are on disk. */
    val downloadCount: Int = 0,
    /** Bytes occupied by Coil's image cache. */
    val imageCacheBytes: Long = 0,
    val thumbnailBytes: Long = 0,
    val thumbnailPolicy: ThumbnailPolicy = ThumbnailPolicy(),
    val thumbnailCap: Long = 0,
    /** Effective disk-cache cap resolved for the current limit and device storage. */
    val effectiveImageCacheCapBytes: Long = 0,
    /** Active disk-cache maxSize configured on the running Coil ImageLoader instance. */
    val activeImageCacheCapBytes: Long = 0,
    /** Which limit rule currently governs [effectiveImageCacheCapBytes]. */
    val imageCacheConstraintSource: DiskCacheConstraintSource = DiskCacheConstraintSource.ConfiguredStorageLimit,
    /** How many galleries have a remembered reading position. */
    val trackedProgressCount: Int = 0,
    /** The cap the user has chosen, or [StorageLimit.Unlimited]. */
    val limit: StorageLimit = StorageLimit.Default,
    /** Whether background downloads pause when the battery is low. */
    val pauseDownloadsOnLowBattery: Boolean = false,
    /** True while a measurement or a clear is running. */
    val isBusy: Boolean = false,
) {
    val totalBytes get() = downloadsBytes + imageCacheBytes + thumbnailBytes
    val hasDownloads: Boolean get() = downloadCount > 0
    val hasImageCache: Boolean get() = imageCacheBytes > 0
    val hasProgress: Boolean get() = trackedProgressCount > 0

    /** True when the chosen limit has been reached, so new downloads will be refused. */
    val isOverLimit: Boolean
        get() = !limit.isUnlimited && totalBytes > limit.bytes
}

/**
 * Backs the storage section of Settings.
 *
 * Kept separate from [com.example.nhentai.ui.feature.settings.account.AccountViewModel]
 * because the two have nothing in common: one is about a remote identity, the other
 * about bytes on this device, and merging them would mean every account refresh
 * touched the storage numbers as well.
 */
@HiltViewModel
class StorageViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val downloadRepository: DownloadRepository,
    private val readingProgress: ReadingProgressStore,
    private val storagePreferences: StoragePreferences,
    private val thumbnails: ArchiveThumbnailCache,
) : ViewModel() {

    private val _uiState = MutableStateFlow(StorageUiState())
    val uiState: StateFlow<StorageUiState> = _uiState.asStateFlow()

    private val _effects = Channel<StorageEffect>(Channel.BUFFERED)
    val effects: Flow<StorageEffect> = _effects.receiveAsFlow()

    init {
        // Only the cap, not the sizes.
        //
        // This view model is constructed by the settings *list* as well as by the
        // storage section, and the list shows nothing but the cap. Measuring there
        // would walk the download tree twice and open the progress store every time
        // the Settings tab is opened -- work nobody asked for, on a screen that
        // shows none of it. The storage section calls [measure] itself.
        readLimit()
    }

    /** Reads the chosen cap and nothing else. One preference read. */
    fun refreshLimit() = readLimit()

    private fun readLimit() {
        viewModelScope.launch {
            val limit = storagePreferences.currentLimit()
            val pauseOnLowBattery = storagePreferences.currentPauseDownloadsOnLowBattery()
            _uiState.update {
                it.copy(
                    limit = limit,
                    pauseDownloadsOnLowBattery = pauseOnLowBattery,
                )
            }
        }
    }

    /**
     * Re-reads every size and resolves the current disk-cache budget.
     *
     * Called by the storage section, which is the only screen that displays these
     * numbers. All disk checks run inside a single [Dispatchers.IO] block:
     * [DownloadRepository.diskUsageSummary] computes both downloaded bytes and
     * gallery count in one directory pass, Coil reports its cache size from its
     * journal directly, and [DiskCacheBudgetResolver] computes the active cap.
     */
    fun measure() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }

            val snapshot = withContext(Dispatchers.IO) {
                val (totalBytes, count) = downloadRepository.diskUsageSummary()
                storagePreferences.updateCachedDownloadedBytes(totalBytes)
                val tracked = readingProgress.trackedCount()
                val diskCache = SingletonImageLoader.get(context).diskCache
                val cacheBytes = diskCache?.size ?: 0L
                val activeCapBytes = diskCache?.maxSize ?: 0L
                val currentLimit = storagePreferences.currentLimit()
                val pauseOnLowBattery = storagePreferences.currentPauseDownloadsOnLowBattery()
                thumbnails.trim()
                val thumbnailBytes = thumbnails.size()
                val thumbnailPolicy = try {
                    storagePreferences.thumbnailPolicy()
                } catch (_: IOException) {
                    ThumbnailPolicy(enabled = false)
                }
                val budget = DiskCacheBudgetResolver.resolve(
                    configuredLimit = currentLimit,
                    downloadedBytes = totalBytes + thumbnailBytes,
                    cacheDirFile = DiskCacheBudgetResolver.cacheDir(context),
                    existingCacheBytes = cacheBytes,
                )
                MeasurementSnapshot(
                    downloadsBytes = totalBytes,
                    downloadCount = count,
                    trackedProgressCount = tracked,
                    imageCacheBytes = cacheBytes,
                    thumbnailPolicy = thumbnailPolicy,
                    thumbnailBytes = thumbnailBytes,
                    thumbnailCap = thumbnailPolicy.effectiveBytes(
                        currentLimit, totalBytes, cacheBytes, thumbnailBytes, context.cacheDir.usableSpace,
                    ),
                    activeCacheCapBytes = activeCapBytes,
                    budget = budget,
                    limit = currentLimit,
                    pauseOnLowBattery = pauseOnLowBattery,
                )
            }

            _uiState.update {
                it.copy(
                    downloadsBytes = snapshot.downloadsBytes,
                    downloadCount = snapshot.downloadCount,
                    imageCacheBytes = snapshot.imageCacheBytes,
                    thumbnailBytes = snapshot.thumbnailBytes,
                    thumbnailPolicy = snapshot.thumbnailPolicy,
                    thumbnailCap = snapshot.thumbnailCap,
                    effectiveImageCacheCapBytes = snapshot.budget.effectiveMaxBytes,
                    activeImageCacheCapBytes = snapshot.activeCacheCapBytes,
                    imageCacheConstraintSource = snapshot.budget.constraintSource,
                    trackedProgressCount = snapshot.trackedProgressCount,
                    limit = snapshot.limit,
                    pauseDownloadsOnLowBattery = snapshot.pauseOnLowBattery,
                    isBusy = false,
                )
            }
        }
    }

    private data class MeasurementSnapshot(
        val downloadsBytes: Long,
        val downloadCount: Int,
        val trackedProgressCount: Int,
        val imageCacheBytes: Long,
        val thumbnailPolicy: ThumbnailPolicy,
        val thumbnailBytes: Long,
        val thumbnailCap: Long,
        val activeCacheCapBytes: Long,
        val budget: DiskCacheBudget,
        val limit: StorageLimit,
        val pauseOnLowBattery: Boolean,
    )

    /** Toggles whether queued downloads require battery not to be low. */
    fun setPauseDownloadsOnLowBattery(enabled: Boolean) {
        viewModelScope.launch {
            storagePreferences.setPauseDownloadsOnLowBattery(enabled)
            _uiState.update { it.copy(pauseDownloadsOnLowBattery = enabled) }
        }
    }

    fun setLimit(limit: StorageLimit) = updateStorage {
        storagePreferences.setLimit(limit)
        thumbnails.trim()
    }

    fun setThumbnailPolicy(policy: ThumbnailPolicy) = updateStorage {
        thumbnails.configure(policy)
    }

    fun clearThumbnails() = updateStorage {
        thumbnails.clear()
        _effects.send(StorageEffect.ShowMessage(StorageMessage.CacheCleared))
    }

    private fun updateStorage(action: suspend () -> Unit) {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            try {
                action()
            } catch (_: IOException) {
                _effects.send(StorageEffect.ShowMessage(StorageMessage.UpdateStorageFailed))
            } finally {
                measure()
            }
        }
    }

    /**
     * Drops Coil's memory and disk caches.
     *
     * Both, always: clearing only the disk leaves the images the user just freed
     * still resident in memory, so the apparent saving does not show up until the
     * process dies.
     */
    fun clearImageCache() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }

            withContext(Dispatchers.IO) {
                val loader = SingletonImageLoader.get(context)
                loader.memoryCache?.clear()
                loader.diskCache?.clear()
            }

            measure()
            _effects.send(StorageEffect.ShowMessage(StorageMessage.CacheCleared))
        }
    }

    /**
     * Forgets every remembered reading position.
     *
     * The downloads themselves are untouched: those are files the user chose to
     * keep, and forgetting a page number is not a reason to delete them.
     */
    fun clearReadingProgress() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            readingProgress.clearAll()
            measure()
            _effects.send(StorageEffect.ShowMessage(StorageMessage.ProgressCleared))
        }
    }

    /**
     * Removes every downloaded gallery from disk.
     *
     * Per gallery rather than by deleting the root folder, because each one also has
     * a running worker to cancel and a remembered reading position to forget. A
     * blanket delete would leave both behind: orphaned work that recreates the folder
     * it was cancelled from, and progress entries pointing at galleries that no
     * longer exist.
     */
    fun clearDownloads() {
        viewModelScope.launch {
            _uiState.update { it.copy(isBusy = true) }
            val result = downloadRepository.deleteAll()
            measure()
            _effects.send(
                StorageEffect.ShowMessage(
                    result.fold(
                        onSuccess = { StorageMessage.DownloadsDeleted },
                        onFailure = { StorageMessage.DeleteDownloadsFailed },
                    ),
                ),
            )
        }
    }
}

sealed interface StorageEffect {
    data class ShowMessage(val message: StorageMessage) : StorageEffect
}

/**
 * The outcomes the storage section can report.
 *
 * A closed type rather than a finished sentence: the view model has no context and
 * no business producing user-facing text, so it states *what happened* and the
 * snackbar host turns that into a string resource in whatever language is
 * selected. A message captured as a `String` here would be frozen in the language
 * that was current when the action ran.
 */
enum class StorageMessage {
    CacheCleared,
    ProgressCleared,
    DownloadsDeleted,
    DeleteDownloadsFailed,
    UpdateStorageFailed,
}
