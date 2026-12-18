package com.example.nhentai.data.local

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AuthTokenStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After
    fun tearDown() {
        testScope.cancel()
    }

    private class RecordingDataStore(
        private val delegate: DataStore<Preferences>,
    ) : DataStore<Preferences> {
        val updateCount = AtomicInteger(0)

        @Volatile
        var failWith: Throwable? = null

        override val data: Flow<Preferences> = delegate.data

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences {
            updateCount.incrementAndGet()
            failWith?.let { throw it }
            return delegate.updateData(transform)
        }
    }

    private fun newStore(): Pair<AuthTokenStore, RecordingDataStore> {
        val state = kotlinx.coroutines.flow.MutableStateFlow(
            androidx.datastore.preferences.core.emptyPreferences(),
        )
        val mutex = Mutex()
        val backing = object : DataStore<Preferences> {
            override val data: Flow<Preferences> = state
            override suspend fun updateData(
                transform: suspend (t: Preferences) -> Preferences,
            ): Preferences = mutex.withLock {
                val updated = transform(state.value)
                state.value = updated
                updated
            }
        }
        val recording = RecordingDataStore(backing)
        return AuthTokenStore(recording) to recording
    }

    @Test
    fun `saveSession writes all six keys in a single DataStore transaction without torn emissions`() =
        runBlocking {
            val (store, recording) = newStore()
            val oldTokens = AuthTokens("old-access", "old-refresh")
            val oldUser = CachedUser(1L, "alice", "alice-slug", "https://example.invalid/old.png")
            store.saveSession(oldTokens, oldUser)
            // Drain initial value before resetting counters and attaching collector.
            recording.data.first()
            recording.updateCount.set(0)

            val emissions = CopyOnWriteArrayList<Preferences>()
            val firstUpdateSeen = CompletableDeferred<Unit>()
            val collector = launch(Dispatchers.IO) {
                recording.data.drop(1).collect { prefs ->
                    emissions.add(prefs)
                    firstUpdateSeen.complete(Unit)
                }
            }

            // Ensure collector is subscribed before emitting the single atomic write.
            delay(50)

            val newTokens = AuthTokens("new-access", "new-refresh")
            val newUser = CachedUser(2L, "bob", "bob-slug", "https://example.invalid/new.png")
            store.saveSession(newTokens, newUser)

            withTimeout(2_000) { firstUpdateSeen.await() }
            delay(50)
            collector.cancel()

            assertEquals("saveSession must perform exactly one DataStore transaction", 1, recording.updateCount.get())
            assertEquals("observers must receive exactly one atomic state transition", 1, emissions.size)

            val committed = emissions.single()
            assertEquals(6, committed.asMap().size)
            assertEquals("new-access", committed[stringPreferencesKey("access_token")])
            assertEquals("new-refresh", committed[stringPreferencesKey("refresh_token")])
            assertEquals(2L, committed[longPreferencesKey("user_id")])
            assertEquals("bob", committed[stringPreferencesKey("user_name")])
            assertEquals("bob-slug", committed[stringPreferencesKey("user_slug")])
            assertEquals("https://example.invalid/new.png", committed[stringPreferencesKey("user_avatar")])

            assertEquals(newTokens, store.current())
            assertEquals(newUser, store.currentUser())
        }

    @Test
    fun `saveSession leaves previous session untouched when DataStore write fails`() = runBlocking {
        val (store, recording) = newStore()
        val oldTokens = AuthTokens("old-access", "old-refresh")
        val oldUser = CachedUser(1L, "alice", "alice-slug", "https://example.invalid/old.png")
        store.saveSession(oldTokens, oldUser)

        recording.failWith = IOException("disk full")

        val thrown = assertThrows(IOException::class.java) {
            runBlocking {
                store.saveSession(
                    AuthTokens("new-access", "new-refresh"),
                    CachedUser(2L, "bob", "bob-slug", "https://example.invalid/new.png"),
                )
            }
        }
        assertEquals("disk full", thrown.message)

        assertEquals(oldTokens, store.current())
        assertEquals(oldUser, store.currentUser())
    }
}
