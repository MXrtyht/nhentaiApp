package com.example.nhentai.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The name of the credentials DataStore, and therefore the file the backup rules
 * have to name.
 *
 * `res/xml/data_extraction_rules.xml` and `res/xml/backup_rules.xml` exclude this
 * one file by path -- `files/datastore/<name>.preferences_pb` -- because excluding
 * the whole `datastore/` directory also excluded every setting, which is the one
 * thing worth restoring. That makes this string load-bearing across a boundary the
 * compiler cannot check: rename it and the exclusion silently stops matching, and
 * the tokens start travelling to backups and to a new phone.
 *
 * `BackupRulesTest` pins it in both directions, so a rename fails a test instead of
 * leaking. Change this constant and that test together.
 */
const val AUTH_TOKEN_STORE_NAME = "auth_tokens"

/** One DataStore per process, as the delegate requires. */
private val Context.authDataStore: DataStore<Preferences> by preferencesDataStore(
    name = AUTH_TOKEN_STORE_NAME,
)

/** The token pair for the signed-in account. */
data class AuthTokens(
    val accessToken: String,
    val refreshToken: String,
) {
    val isComplete: Boolean get() = accessToken.isNotBlank() && refreshToken.isNotBlank()
}

/**
 * The signed-in account as last seen by the server.
 *
 * Cached alongside the tokens so the app can render a signed-in state at launch
 * without waiting for a request. The tokens carry no expiry and no identity, so
 * without this the only way to know who is signed in is to ask the server, which
 * made cold starts depend on the network.
 *
 * Treated as a cache, not as truth: it says who *was* signed in, and any 401
 * later replaces it.
 */
data class CachedUser(
    val id: Long,
    val username: String,
    val slug: String,
    val avatarUrl: String,
)

/**
 * Persists the user's access and refresh tokens.
 *
 * # Storage
 *
 * DataStore, in the app's private directory. On a non-rooted device no other app
 * can read it, but it is *not* encrypted at rest: someone with filesystem access
 * (root, an unlocked bootloader, a full backup) can read the tokens.
 *
 * That is a deliberate, documented trade-off rather than an oversight. Proper
 * protection means wrapping the values with a key from the Android Keystore,
 * which is a meaningful chunk of work. Until then the tokens are treated as
 * sensitive: never logged, never included in error reports, and never written
 * anywhere else.
 *
 * # Why a separate store from the reader preferences
 *
 * Different lifetime and different sensitivity. Clearing reader settings must not
 * sign the user out, and signing out must not reset their reading preferences.
 */
@Singleton
class AuthTokenStore internal constructor(
    private val dataStore: DataStore<Preferences>,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this(context.authDataStore)

    /** Emits the current pair, or null when signed out. */
    val tokens: Flow<AuthTokens?> = dataStore.data
        // A corrupt file must not crash the app on launch; treat it as signed out
        // and let the next write repair it.
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs ->
            val access = prefs[KEY_ACCESS].orEmpty()
            val refresh = prefs[KEY_REFRESH].orEmpty()
            val pair = AuthTokens(access, refresh)
            if (pair.isComplete) pair else null
        }

    /**
     * Emits the cached account, or null when signed out.
     *
     * Deliberately independent of [tokens]: a half-written state (user present,
     * tokens gone) is treated as signed out by the reader below rather than
     * producing a signed-in-looking UI with nothing behind it.
     */
    val cachedUser: Flow<CachedUser?> = dataStore.data
        .catch { throwable ->
            if (throwable is IOException) emit(emptyPreferences()) else throw throwable
        }
        .map { prefs ->
            val id = prefs[KEY_USER_ID]
            val username = prefs[KEY_USERNAME]
            if (id == null || username == null) return@map null
            CachedUser(
                id = id,
                username = username,
                slug = prefs[KEY_SLUG].orEmpty(),
                avatarUrl = prefs[KEY_AVATAR].orEmpty(),
            )
        }

    /** One-shot read, for callers that already run on a background dispatcher. */
    suspend fun current(): AuthTokens? = tokens.first()

    /** One-shot read of the cached account. */
    suspend fun currentUser(): CachedUser? = cachedUser.first()

    suspend fun save(tokens: AuthTokens) {
        dataStore.edit { prefs ->
            prefs[KEY_ACCESS] = tokens.accessToken
            prefs[KEY_REFRESH] = tokens.refreshToken
        }
    }

    /**
     * Stores the account alongside the tokens.
     *
     * Called wherever tokens are (re)issued, since the server returns the user in
     * the same response -- that is what keeps the cache from going stale after a
     * token refresh.
     */
    suspend fun saveUser(user: CachedUser) {
        dataStore.edit { prefs ->
            prefs[KEY_USER_ID] = user.id
            prefs[KEY_USERNAME] = user.username
            prefs[KEY_SLUG] = user.slug
            prefs[KEY_AVATAR] = user.avatarUrl
        }
    }

    /**
     * Stores the tokens and account together in a single DataStore transaction
     * so a process kill between writes cannot leave mismatched or half-written state.
     */
    suspend fun saveSession(tokens: AuthTokens, user: CachedUser) {
        dataStore.edit { prefs ->
            prefs[KEY_ACCESS] = tokens.accessToken
            prefs[KEY_REFRESH] = tokens.refreshToken
            prefs[KEY_USER_ID] = user.id
            prefs[KEY_USERNAME] = user.username
            prefs[KEY_SLUG] = user.slug
            prefs[KEY_AVATAR] = user.avatarUrl
        }
    }

    suspend fun clear() {
        dataStore.edit { prefs ->
            prefs.remove(KEY_ACCESS)
            prefs.remove(KEY_REFRESH)
            // The cached identity goes with the credential: leaving it behind would
            // make the next launch render a signed-in state for an account whose
            // tokens are gone.
            prefs.remove(KEY_USER_ID)
            prefs.remove(KEY_USERNAME)
            prefs.remove(KEY_SLUG)
            prefs.remove(KEY_AVATAR)
        }
    }

    private companion object {
        val KEY_ACCESS = stringPreferencesKey("access_token")
        val KEY_REFRESH = stringPreferencesKey("refresh_token")
        val KEY_USER_ID = longPreferencesKey("user_id")
        val KEY_USERNAME = stringPreferencesKey("user_name")
        val KEY_SLUG = stringPreferencesKey("user_slug")
        val KEY_AVATAR = stringPreferencesKey("user_avatar")
    }
}
