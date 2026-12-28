package com.example.nhentai.data.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.nhentai.data.storage.ThumbnailPolicy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One DataStore instance per process, as the delegate requires. */
private val Context.storageDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "storage_preferences",
)

/**
 * The sizes offered by the storage limit control.
 *
 * A fixed ladder rather than a free number: the value only ever needs to be "about
 * this much", and a slider that lands on 3.7 GB helps nobody. Ordered smallest
 * first, with [Unlimited] last.
 */
enum class StorageLimit(val bytes: Long) {
    MB512(512L * 1024 * 1024),
    GB1(1L * 1024 * 1024 * 1024),
    GB2(2L * 1024 * 1024 * 1024),
    GB4(4L * 1024 * 1024 * 1024),
    GB6(6L * 1024 * 1024 * 1024),
    GB10(10L * 1024 * 1024 * 1024),

    /** No cap. The app grows until the device runs out of space. */
    Unlimited(Long.MAX_VALUE),
    ;

    val isUnlimited: Boolean get() = this == Unlimited

    /** Short label for the settings row. */
    val label: String
        get() = when (this) {
            MB512 -> "512 MB"
            GB1 -> "1 GB"
            GB2 -> "2 GB"
            GB4 -> "4 GB"
            GB6 -> "6 GB"
            GB10 -> "10 GB"
            Unlimited -> "Unlimited"
        }

    companion object {
        /** Default combined cap balancing downloads and image cache headroom. */
        val Default = GB2

        /** Returns the exact matching rung for [bytes], or [Default] if unrecognized. */
        fun fromBytes(bytes: Long): StorageLimit =
            entries.firstOrNull { it.bytes == bytes } ?: Default
    }
}

/**
 * How much space the app is allowed to occupy.
 *
 * # What the limit covers
 *
 * Everything the app writes that is large and replaceable: the image cache and
 * the downloaded galleries. WorkManager's bookkeeping database and the
 * reading-progress file are not counted here.
 *
 * # Why a limit exists at all
 *
 * Downloads are the one thing here that grows without bound and is entirely under
 * the user's control, but the image cache is not far behind -- a few hundred
 * megabytes of it is normal. A single number is easier to reason about than "the
 * cache manages itself, the downloads do not".
 */
@Singleton
class StoragePreferences internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val snapshotPrefs: SharedPreferences?,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(
        dataStore = context.storageDataStore,
        snapshotPrefs = try {
            context.getSharedPreferences(SNAPSHOT_PREFS_NAME, Context.MODE_PRIVATE)
        } catch (_: Throwable) {
            null
        },
    )

    @Volatile
    private var cachedLimitValue: StorageLimit =
        snapshotPrefs
            ?.getLong(KEY_CACHED_LIMIT_BYTES, StorageLimit.Default.bytes)
            ?.let(StorageLimit::fromBytes)
            ?: StorageLimit.Default

    @Volatile
    private var cachedDownloadedBytesValue: Long =
        (snapshotPrefs?.getLong(KEY_CACHED_DOWNLOADED_BYTES, 0L) ?: 0L).coerceAtLeast(0L)

    val limit: Flow<StorageLimit> = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs ->
            val resolved = StorageLimit.fromBytes(prefs[KEY_LIMIT_BYTES] ?: StorageLimit.Default.bytes)
            syncCachedLimit(resolved)
            resolved
        }

    suspend fun setLimit(limit: StorageLimit) {
        // Sync cached snapshot only after DataStore commits below.
        dataStore.edit { it[KEY_LIMIT_BYTES] = limit.bytes }
        syncCachedLimit(limit)
    }

    /** The current limit, read once. */
    suspend fun currentLimit(): StorageLimit = limit.first()

    /**
     * Non-blocking snapshot of the configured [StorageLimit] for cold-start initialization
     * on the main thread (where DataStore / disk walks must not block).
     */
    fun cachedLimit(): StorageLimit = cachedLimitValue

    /**
     * Non-blocking snapshot of total downloaded gallery bytes last observed on a worker thread.
     */
    fun cachedDownloadedBytes(): Long = cachedDownloadedBytesValue.coerceAtLeast(0L)

    /** Records the latest measured download footprint asynchronously for future cold starts. */
    fun updateCachedDownloadedBytes(bytes: Long) {
        val normalized = bytes.coerceAtLeast(0L)
        if (cachedDownloadedBytesValue == normalized) return
        cachedDownloadedBytesValue = normalized
        snapshotPrefs?.edit()
            ?.putLong(KEY_CACHED_DOWNLOADED_BYTES, normalized)
            ?.apply()
    }

    private fun syncCachedLimit(limit: StorageLimit) {
        if (cachedLimitValue == limit) return
        cachedLimitValue = limit
        snapshotPrefs?.edit()
            ?.putLong(KEY_CACHED_LIMIT_BYTES, limit.bytes)
            ?.apply()
    }

    suspend fun thumbnailPolicy(): ThumbnailPolicy {
        val data = dataStore.data.first()
        return ThumbnailPolicy(
            enabled = data[KEY_THUMBNAIL_ENABLED] ?: true,
            megabytes = data[KEY_THUMBNAIL_MB]?.takeIf { it in 0..Int.MAX_VALUE.toLong() }?.toInt() ?: 256,
        )
    }

    suspend fun setThumbnailPolicy(policy: ThumbnailPolicy) {
        dataStore.edit {
            it[KEY_THUMBNAIL_ENABLED] = policy.enabled
            it[KEY_THUMBNAIL_MB] = policy.megabytes.toLong()
        }
    }

    val pauseDownloadsOnLowBattery: Flow<Boolean> = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs ->
            prefs[KEY_PAUSE_DOWNLOADS_ON_LOW_BATTERY] ?: false
        }

    suspend fun setPauseDownloadsOnLowBattery(enabled: Boolean) {
        dataStore.edit { it[KEY_PAUSE_DOWNLOADS_ON_LOW_BATTERY] = enabled }
    }

    /** Whether downloads should pause when battery is low, read once. */
    suspend fun currentPauseDownloadsOnLowBattery(): Boolean =
        pauseDownloadsOnLowBattery.first()

    /**
     * Returns true when at least [intervalMs] has elapsed since the last WorkManager
     * history prune, atomically recording [nowMs] when true so cold starts and
     * back-to-back downloads do not repeatedly trigger SQLite pruning transactions.
     */
    @Synchronized
    fun shouldPruneWork(
        nowMs: Long = System.currentTimeMillis(),
        intervalMs: Long = WORK_PRUNE_INTERVAL_MS,
    ): Boolean {
        val lastPruned = snapshotPrefs?.getLong(KEY_LAST_WORK_PRUNE_MS, 0L) ?: 0L
        if (lastPruned > 0L && nowMs >= lastPruned && nowMs - lastPruned < intervalMs) return false
        snapshotPrefs?.edit()
            ?.putLong(KEY_LAST_WORK_PRUNE_MS, nowMs)
            ?.apply()
        return true
    }

    private companion object {
        const val SNAPSHOT_PREFS_NAME = "storage_preferences_snapshot"
        const val KEY_CACHED_LIMIT_BYTES = "cached_storage_limit_bytes"
        const val KEY_CACHED_DOWNLOADED_BYTES = "cached_downloaded_bytes"
        const val KEY_LAST_WORK_PRUNE_MS = "last_work_prune_ms"
        const val WORK_PRUNE_INTERVAL_MS = 24L * 60L * 60L * 1000L
        val KEY_THUMBNAIL_ENABLED = booleanPreferencesKey("archive_thumbnail_enabled")
        val KEY_THUMBNAIL_MB = longPreferencesKey("archive_thumbnail_mb")
        val KEY_LIMIT_BYTES = longPreferencesKey("storage_limit_bytes")
        val KEY_PAUSE_DOWNLOADS_ON_LOW_BATTERY =
            booleanPreferencesKey("pause_downloads_on_low_battery")
    }
}
