package com.example.nhentai.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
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
private val Context.languageDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "language_preferences",
)

/**
 * The language the app's own UI is drawn in.
 *
 * Only the interface is translated. Gallery titles and tag names come from the
 * server in the language they were uploaded in, and translating those would mean
 * inventing a second name for every tag -- so they are left exactly as the API
 * returned them.
 *
 * There is deliberately no "follow the system" option: the app ships two locales,
 * and a device set to a third would silently fall back to English anyway. An
 * explicit choice says which of the two is meant.
 */
enum class AppLanguage {
    ENGLISH,
    CHINESE,
    ;

    /** BCP-47 language tag, as `Locale` and `LocaleListCompat` expect it. */
    val tag: String
        get() = when (this) {
            ENGLISH -> "en"
            CHINESE -> "zh"
        }

    /**
     * The language's own name.
     *
     * Written in the language itself rather than taken from a string resource: an
     * English speaker looking for Chinese has to recognise 中文, and a Chinese
     * speaker looking for English has to recognise English. Translating either one
     * into the *other* locale is precisely what makes a language picker unusable.
     */
    val displayName: String
        get() = when (this) {
            ENGLISH -> "English"
            CHINESE -> "中文"
        }

    companion object {
        fun fromName(name: String?): AppLanguage =
            entries.firstOrNull { it.name == name } ?: ENGLISH
    }
}

/**
 * Stores the user's interface-language choice.
 *
 * Read once at the root of the composition and applied by overriding
 * `LocalConfiguration`, so a change redraws every string in the app without
 * recreating the activity.
 */
@Singleton
class LanguagePreferences @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    private val dataStore = context.languageDataStore

    val language: Flow<AppLanguage> = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs -> AppLanguage.fromName(prefs[KEY_LANGUAGE]) }
        .distinctUntilChanged()

    suspend fun setLanguage(language: AppLanguage) {
        dataStore.edit { it[KEY_LANGUAGE] = language.name }
    }

    private companion object {
        val KEY_LANGUAGE = stringPreferencesKey("app_language")
    }
}
