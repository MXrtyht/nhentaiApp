package com.example.nhentai.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One DataStore instance per process, as the delegate requires. */
private val Context.readingProgressDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "reading_progress",
)

/** Where a gallery was left off. */
data class ReadingProgress(
    /** 1-based page number, as the reader displays it. */
    val page: Int,
    /** Total pages at the time of writing, so "finished" can be judged later. */
    val pageCount: Int,
    /** Epoch millis, used only to evict the oldest entries. */
    val updatedAt: Long,
) {
    /**
     * True when the last page read was the last page there is.
     *
     * Compared against the count recorded alongside rather than against the API's
     * current count: a gallery that gained pages since would otherwise stop being
     * "finished", and the reader would offer to continue from a page that is no
     * longer near the end.
     */
    val isFinished: Boolean get() = pageCount > 0 && page >= pageCount
}

/**
 * Remembers which page each gallery was left on.
 *
 * # Storage
 *
 * Preferences DataStore, one entry per gallery, keyed by id. A database table would
 * be the obvious alternative, but the queries are small and bounded: one gallery,
 * the whole retained map (at most [MAX_TRACKED_GALLERIES] entries) and its size.
 * A key-value store answers them without a schema, and eviction only sorts those
 * entries by age.
 *
 * # Eviction
 *
 * Capped at [MAX_TRACKED_GALLERIES] entries. Someone who reads hundreds of
 * galleries would otherwise accumulate a key for every one of them forever, and the
 * entries that matter -- the recent ones -- are last, so the oldest are dropped
 * first.
 */
@Singleton
class ReadingProgressStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val dataStore = context.readingProgressDataStore

    /**
     * Outlives any screen.
     *
     * Used only by [recordInBackground], whose caller is shutting down and can no
     * longer provide a scope of its own.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Progress for every tracked gallery, keyed by id. */
    val all: Flow<Map<Long, ReadingProgress>> = dataStore.data
        .catch { throwable ->
            // A corrupt file must not take the reader down with it; the next write
            // repairs it.
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs -> prefs.toProgressMap() }

    /**
     * Progress for one gallery, or null when it has never been opened.
     *
     * Suspending and read-once rather than a Flow: the only consumer wants the
     * value at the moment the screen opens, not a stream of updates.
     */
    suspend fun progressFor(galleryId: Long): ReadingProgress? =
        dataStore.data
            .catch { throwable ->
                if (throwable is IOException) emit(emptyPreferences()) else throw throwable
            }
            .map { prefs -> prefs.toProgressMap()[galleryId] }
            .first()

    /**
     * Records that [galleryId] was left on [page].
     *
     * Called once when the reader closes, not on every scroll: a write per page
     * would mean a disk write every few hundred milliseconds while scrolling, for
     * a value only ever read when the gallery is opened again.
     *
     * Two cases are filtered out here rather than at the call site, so every writer
     * gets the same treatment:
     *
     *  - **A short gallery counts as finished on opening it.** With [SHORT_GALLERY_PAGES]
     *    pages or fewer there is nothing to come back to -- the whole thing fits on
     *    one screen or two -- so it is stored as read to the end. Anything else would
     *    leave it marked "1 of 3" forever, which is less useful than knowing it is done.
     *  - **A few pages into a longer gallery is not progress.** Opening a gallery and
     *    backing out a moment later says nothing about having read it, and recording
     *    it would put an entry in the list -- and in the storage count -- for a
     *    gallery the user never actually read. The existing entry, if any, is left
     *    alone: falling back to the start of a gallery is not a reason to forget
     *    where the reader had previously got to.
     */
    suspend fun record(galleryId: Long, page: Int, pageCount: Int) {
        if (page <= 0 || pageCount <= 0) return

        val stored = pageToStore(page, pageCount) ?: return

        dataStore.edit { prefs ->
            prefs[prefKey(galleryId)] = encode(stored, pageCount, System.currentTimeMillis())
            evictOldest(prefs)
        }
    }

    /** Forgets one gallery, used when its download is deleted. */
    suspend fun forget(galleryId: Long) {
        dataStore.edit { prefs -> prefs.remove(prefKey(galleryId)) }
    }

    /** Forgets multiple galleries in a single DataStore transaction. */
    suspend fun forgetAll(galleryIds: Collection<Long>) {
        if (galleryIds.isEmpty()) return
        dataStore.edit { prefs ->
            galleryIds.forEach { id -> prefs.remove(prefKey(id)) }
        }
    }

    /**
     * Forgets every gallery.
     *
     * Offered from Settings because progress is otherwise only removable one
     * gallery at a time, and only for galleries that were downloaded. Someone who
     * read a lot of galleries online has no other way to start over.
     */
    suspend fun clearAll() {
        dataStore.edit { prefs ->
            prefs.clearProgressEntries()
        }
    }

    /** How many galleries currently keep a remembered position. */
    suspend fun trackedCount(): Int = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs -> prefs.toProgressMap().size }
        .first()

    /**
     * Records progress from a caller that is shutting down.
     *
     * `onCleared` runs after the view model's own scope is cancelled, so a coroutine
     * launched there is cancelled before it runs a line. That is certain, it is the
     * failure this method exists for, and handing the write to a store-level scope is
     * what fixes it.
     *
     * # The window closes later than "never", and sooner than "always"
     *
     * Two confident explanations of DataStore's cancellation behaviour have already
     * been written here, and neither was checked. What the three possible moments
     * actually do -- the first and third measured, see
     * `ReadingProgressStoreCancellationTest`:
     *
     *  - A launch whose scope is cancelled **before it is scheduled** never runs, so
     *    the write is lost. This is the case `recordInBackground` exists for.
     *  - A write cancelled **after its transform completed** is committed. Asserted in
     *    the test, but close to trivial: the bytes were already down.
     *  - A transform **still running** when the caller's scope is cancelled is
     *    interrupted where it stands, and its update is dropped rather than half
     *    written: `transformAndWrite` takes the file lock on the actor's job but runs
     *    the transform under `withContext(callerContext)`, which carries the caller's
     *    job. The store survives -- a later write from a live scope still lands.
     *
     * The second row is the one a reader will want most and the one not pinned: the
     * ack comes back inside the same round trip, so the window could not be hit
     * reliably and an assertion passing for the wrong reason would be worse than none.
     * `updateData` handing the transform to an actor on DataStore's own scope, then
     * suspending on that actor's ack, is the reason to expect it to commit -- that much
     * is reasoning rather than evidence.
     *
     * The window is real: a write that must not be cancelled should be awaited or
     * handed to a scope that outlives the view model -- which is what this method
     * does.
     */
    fun recordInBackground(galleryId: Long, page: Int, pageCount: Int) {
        scope.launch { record(galleryId, page, pageCount) }
    }

    /**
     * Drops the oldest entries once the cap is exceeded.
     *
     * Runs inside the write's own transaction, so the map cannot change between the
     * count and the removal.
     */
    private fun evictOldest(prefs: MutablePreferences) {
        val entries = prefs.toProgressMap()
        if (entries.size <= MAX_TRACKED_GALLERIES) return

        val excess = entries.size - MAX_TRACKED_GALLERIES
        entries.entries
            .sortedBy { it.value.updatedAt }
            .take(excess)
            .forEach { (id, _) -> prefs.remove(prefKey(id)) }
    }

    private fun Preferences.toProgressMap(): Map<Long, ReadingProgress> =
        asMap()
            .mapNotNull { (key, value) ->
                val id = key.name.substringAfterOrNull(KEY_PREFIX)?.toLongOrNull()
                    ?: return@mapNotNull null
                val encoded = value as? String ?: return@mapNotNull null
                val progress = decode(encoded) ?: return@mapNotNull null
                id to progress
            }
            .toMap()

    private fun prefKey(galleryId: Long) = stringPreferencesKey("$KEY_PREFIX$galleryId")

    /**
     * `page|pageCount|updatedAt`, stored as one string.
     *
     * Three keys per gallery would triple the entry count and make eviction a
     * three-way operation; one string keeps each gallery atomic.
     */
    private fun encode(page: Int, pageCount: Int, updatedAt: Long): String =
        "$page|$pageCount|$updatedAt"

    private fun decode(value: String): ReadingProgress? {
        val parts = value.split(SEPARATOR)
        if (parts.size != 3) return null
        return ReadingProgress(
            page = parts[0].toIntOrNull() ?: return null,
            pageCount = parts[1].toIntOrNull() ?: return null,
            updatedAt = parts[2].toLongOrNull() ?: return null,
        )
    }

    private companion object {
        const val KEY_PREFIX = PROGRESS_KEY_PREFIX
        const val SEPARATOR = "|"

        /**
         * How many galleries keep a remembered position.
         *
         * Enough that a heavy reader never loses a recent one, small enough that
         * the file stays a few kilobytes.
         */
        const val MAX_TRACKED_GALLERIES = 100
    }
}

/**
 * A gallery this short counts as finished the moment it is opened.
 *
 * Three pages fit on a screen or two -- there is no position to come back to --
 * so the useful thing to remember is "done", not "page 2 of 3".
 */
const val SHORT_GALLERY_PAGES = 3

/**
 * Pages at or before this are ignored in a longer gallery.
 *
 * Opening a gallery and backing straight out is not reading it. Recording those
 * would fill the progress list, and the storage count in Settings, with galleries
 * nobody has actually started.
 */
const val EARLY_PAGE_THRESHOLD = 3

/**
 * The page number to store, or null when this position is not worth remembering.
 *
 * Pure and separate from [ReadingProgressStore.record] so the rule can be tested
 * without an Android context or a DataStore on disk. The store decides *when* to
 * write; this decides *whether* and *what*.
 *
 * @param page 1-based page the reader was left on.
 * @param pageCount total pages in the gallery.
 */
fun pageToStore(page: Int, pageCount: Int): Int? = when {
    // Short enough to have read by opening it.
    pageCount <= SHORT_GALLERY_PAGES -> pageCount
    // A few pages into something longer is not a reading position.
    page <= EARLY_PAGE_THRESHOLD -> null
    else -> page
}

private const val PROGRESS_KEY_PREFIX = "progress_"

/**
 * Removes every entry whose key starts with [PROGRESS_KEY_PREFIX], including
 * corrupted values that fail decoding and are skipped by `toProgressMap()`.
 */
internal fun MutablePreferences.clearProgressEntries() {
    asMap().keys
        .filter { it.name.startsWith(PROGRESS_KEY_PREFIX) }
        .forEach { remove(it) }
}

/** Null when [this] does not start with [prefix]; otherwise the remainder. */
private fun String.substringAfterOrNull(prefix: String): String? =
    if (startsWith(prefix)) removePrefix(prefix) else null
