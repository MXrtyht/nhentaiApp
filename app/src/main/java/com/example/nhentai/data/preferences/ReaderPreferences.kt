package com.example.nhentai.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** One DataStore instance per process, as the delegate requires. */
private val Context.readerDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "reader_preferences",
)

/** Settings that affect the reader. */
data class ReaderSettings(
    /**
     * How many pages ahead to warm.
     *
     * `0` disables prefetching entirely rather than meaning "warm the page you
     * are on" -- `PagePrefetcher` returns early on anything `<= 0`, and the
     * settings screen renders that value as an explicit "off" rather than as a
     * count of zero pages.
     *
     * Applies on whatever connection is in use. There used to be a separate
     * "Wi-Fi only" switch, but with it on, the count said nothing about what
     * actually happened on mobile data: the chips read 3 while the reader
     * prefetched nothing. One control that always describes the outcome beats
     * two that can contradict each other, and a reader who wants to spend no
     * traffic on prefetching picks `0`.
     */
    val prefetchPageCount: Int = 1,
    /**
     * Darkens the artwork in the reader.
     *
     * A 45% black scrim over the whole page area, for reading in the dark: a
     * white page at full brightness in a black room is painful, and the system
     * brightness slider is already at its floor for most people who want this. A
     * mask is the only control that goes below it.
     *
     * A switch rather than a slider on purpose. The useful range is narrow and
     * the whole setting exists for one situation, so a single step is the whole
     * choice; a slider would be a control to fiddle with in the dark rather than
     * a fix. The amount itself lives in the reader, as `DIM_ALPHA`.
     */
    val dimEnabled: Boolean = false,
    /**
     * Whether a search also applies the home feed's filter.
     *
     * On by default. This governs two things that cannot sensibly disagree: whether
     * the funnel button appears on the search screen, and whether the inherited
     * conditions are actually sent. A hidden button over results that were filtered
     * anyway would leave the user with no way to see or undo it.
     *
     * With it on, the search screen has no sort chips of its own -- the funnel's
     * panel is the sort control, carrying the same five options -- so one value is
     * set in one place. With it off, the chips come back and the screen behaves as
     * it did before any of this existed.
     */
    val showSearchFilter: Boolean = true,
    val overviewColumns: List<Int> = OverviewColumns.defaults,
)

/**
 * Reads and writes reader settings.
 *
 * Backed by DataStore rather than `SharedPreferences` because the values are read
 * from a composable and must be observable: changing the page count has to take
 * effect without a restart.
 */
@Singleton
class ReaderPreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val dataStore = context.readerDataStore

    val settings: Flow<ReaderSettings> = dataStore.data
        // A corrupt or unreadable file must not crash the reader; fall back to
        // defaults and let the next write repair it.
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs ->
            ReaderSettings(
                prefetchPageCount = (prefs[KEY_PREFETCH_COUNT] ?: 1).coerceIn(MIN_PREFETCH, MAX_PREFETCH),
                dimEnabled = prefs[KEY_DIM_ENABLED] ?: false,
                showSearchFilter = prefs[KEY_SHOW_SEARCH_FILTER] ?: true,
                overviewColumns = OverviewColumns.normalize(
                    prefs[KEY_OVERVIEW_COLUMNS].orEmpty().mapNotNull { it.toIntOrNull() },
                ),
            )
        }
        .distinctUntilChanged()

    suspend fun setPrefetchPageCount(count: Int) {
        dataStore.edit { it[KEY_PREFETCH_COUNT] = count.coerceIn(MIN_PREFETCH, MAX_PREFETCH) }
    }

    suspend fun setOverviewColumns(columns: List<Int>) {
        val selected = OverviewColumns.normalize(columns).map { it.toString() }.toSet()
        dataStore.edit { it[KEY_OVERVIEW_COLUMNS] = selected }
    }

    suspend fun setDimEnabled(enabled: Boolean) {
        dataStore.edit { it[KEY_DIM_ENABLED] = enabled }
    }

    suspend fun setShowSearchFilter(enabled: Boolean) {
        dataStore.edit { it[KEY_SHOW_SEARCH_FILTER] = enabled }
    }

    private companion object {
        val KEY_PREFETCH_COUNT = intPreferencesKey("prefetch_page_count")
        val KEY_OVERVIEW_COLUMNS = stringSetPreferencesKey("overview_columns")
        val KEY_DIM_ENABLED = booleanPreferencesKey("dim_enabled")
        val KEY_SHOW_SEARCH_FILTER = booleanPreferencesKey("show_search_filter")

        const val MIN_PREFETCH = 0
        const val MAX_PREFETCH = 3
    }
}
