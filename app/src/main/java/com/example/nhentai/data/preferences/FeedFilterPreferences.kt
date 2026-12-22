package com.example.nhentai.data.preferences

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.model.PageCondition
import com.example.nhentai.domain.model.PageOperator
import com.example.nhentai.domain.model.UploadedRange
import com.example.nhentai.domain.repository.GallerySortOrder
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One DataStore instance per process, as the delegate requires. */
private val Context.feedFilterDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "feed_filter",
)

/**
 * Persists the home feed's filter.
 *
 * # Why a separate store from the reader/theme preferences
 *
 * Different lifetime and different meaning. These values describe "what the feed
 * shows" and are expected to survive restarts -- someone who only reads Chinese
 * translations should not have to re-pick that on every launch. Clearing the
 * theme must not reset the feed, and vice versa.
 *
 * # Why every value is stored separately
 *
 * A single serialised blob would be simpler to write, but then an unreadable file
 * loses *everything* at once. One key per field means a corrupt or unknown value
 * degrades to the default for that field alone: a removed sort option falls back
 * to newest and leaves the language filter intact.
 */
@Singleton
class FeedFilterPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val dataStore = context.feedFilterDataStore

    /**
     * Outlives any screen.
     *
     * Used only by [saveInBackground] so a filter committed right before the home
     * view model is cleared still finishes writing to DataStore.
     */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Conflated single-writer queue so rapid `saveInBackground()` calls persist
     * sequentially in order and coalesce to the newest filter snapshot.
     */
    private val pendingSaves = Channel<FeedFilter>(Channel.CONFLATED)

    init {
        scope.launch {
            for (nextFilter in pendingSaves) {
                try {
                    save(nextFilter)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "could not persist feed filter", e)
                }
            }
        }
    }

    /** The stored filter, or [FeedFilter]'s defaults when nothing has been chosen. */
    val filter: Flow<FeedFilter> = dataStore.data
        .catch { throwable ->
            // A corrupt file must not break the feed; fall back to defaults and let
            // the next write repair it.
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs -> prefs.toFilter() }
        .distinctUntilChanged()

    /** One-shot read, for the initial load. */
    suspend fun current(): FeedFilter = filter.first()

    /** Writes the whole filter. */
    suspend fun save(filter: FeedFilter) {
        dataStore.edit { prefs ->
            if (filter.languageTagId == null) {
                prefs.remove(KEY_LANGUAGE_ID)
                prefs.remove(KEY_LANGUAGE_VALUE)
                prefs.remove(KEY_LANGUAGE_LABEL)
            } else {
                prefs[KEY_LANGUAGE_ID] = filter.languageTagId
                prefs[KEY_LANGUAGE_VALUE] = filter.languageValue.orEmpty()
                prefs[KEY_LANGUAGE_LABEL] = filter.languageLabel.orEmpty()
            }

            if (filter.pages == null) {
                prefs.remove(KEY_PAGES_OPERATOR)
                prefs.remove(KEY_PAGES_VALUE)
                prefs.remove(KEY_PAGES_MIN)
                prefs.remove(KEY_PAGES_MAX)
            } else {
                prefs[KEY_PAGES_OPERATOR] = filter.pages.operator.name
                prefs[KEY_PAGES_VALUE] = filter.pages.value ?: 0
                prefs[KEY_PAGES_MIN] = filter.pages.min ?: 0
                prefs[KEY_PAGES_MAX] = filter.pages.max ?: 0
            }

            if (filter.uploadedWithin == null) {
                prefs.remove(KEY_UPLOADED)
            } else {
                prefs[KEY_UPLOADED] = filter.uploadedWithin.name
            }

            prefs[KEY_SORT] = filter.sort.name
        }
    }

    /**
     * Persists [filter] on a store-owned scope so navigating away or clearing
     * the calling view model cannot cancel an in-flight DataStore write.
     *
     * Conflated onto a single sequential writer so rapid updates never land
     * out of order and write failures are logged instead of crashing the app.
     */
    fun saveInBackground(filter: FeedFilter) {
        pendingSaves.trySend(filter)
    }

    /**
     * Rebuilds a filter from stored keys.
     *
     * Every read is defensive: an enum name that no longer exists (a sort option
     * removed in a later build) falls back to the default for that field rather
     * than failing the whole read.
     */
    private fun Preferences.toFilter(): FeedFilter {
        val languageId = this[KEY_LANGUAGE_ID]

        val pages = this[KEY_PAGES_OPERATOR]
            ?.let { name -> PageOperator.entries.firstOrNull { it.name == name } }
            ?.let { operator ->
                PageCondition(
                    operator = operator,
                    value = this[KEY_PAGES_VALUE]?.takeIf { it > 0 },
                    min = this[KEY_PAGES_MIN]?.takeIf { it > 0 },
                    max = this[KEY_PAGES_MAX]?.takeIf { it > 0 },
                )
            }
            // A stored condition whose numbers are gone is not usable; drop it
            // rather than issuing `pages:` with no value.
            ?.takeIf { it.isComplete }

        val uploaded = this[KEY_UPLOADED]
            ?.let { name -> UploadedRange.entries.firstOrNull { it.name == name } }

        val sort = this[KEY_SORT]
            ?.let { name -> GallerySortOrder.entries.firstOrNull { it.name == name } }
            ?: GallerySortOrder.DATE

        return FeedFilter(
            languageTagId = languageId,
            languageValue = if (languageId != null) this[KEY_LANGUAGE_VALUE] else null,
            languageLabel = if (languageId != null) this[KEY_LANGUAGE_LABEL] else null,
            pages = pages,
            uploadedWithin = uploaded,
            sort = sort,
        )
    }

    private companion object {
        const val TAG = "FeedFilterPreferences"

        val KEY_LANGUAGE_ID = longPreferencesKey("language_tag_id")
        val KEY_LANGUAGE_VALUE = stringPreferencesKey("language_value")
        val KEY_LANGUAGE_LABEL = stringPreferencesKey("language_label")

        val KEY_PAGES_OPERATOR = stringPreferencesKey("pages_operator")
        val KEY_PAGES_VALUE = intPreferencesKey("pages_value")
        val KEY_PAGES_MIN = intPreferencesKey("pages_min")
        val KEY_PAGES_MAX = intPreferencesKey("pages_max")

        val KEY_UPLOADED = stringPreferencesKey("uploaded_range")
        val KEY_SORT = stringPreferencesKey("sort")
    }
}
