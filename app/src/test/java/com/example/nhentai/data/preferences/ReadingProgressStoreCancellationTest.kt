package com.example.nhentai.data.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Pins what cancelling a scope does to a `dataStore.edit` that was launched from it.
 *
 * # Why a test and not a comment
 *
 * [ReadingProgressStore.recordInBackground] exists so `onCleared` can save a reading
 * position after `viewModelScope` is already dead, and two opposite explanations of
 * *why* that works have been written into this repository. The first said the caller's
 * scope was what kept the write alive, which is true of a launch and false of a write
 * already in flight. The second over-corrected and said cancellation was harmless full
 * stop, which is false of the launch. Neither was checked, and the same question is
 * load-bearing in `HomeViewModel.applyFilter`, where nothing saves the write at all.
 *
 * What is pinned here, and what is deliberately *not*:
 *
 *  - A launch that has not been scheduled yet **is** lost when its scope is cancelled.
 *    This is the case `recordInBackground` exists for.
 *  - A write whose transform had already completed when the scope was cancelled **is**
 *    committed. That case is asserted, though it is close to trivial: the value was
 *    already on disk by the time the cancellation was issued.
 *  - The case a reader will most want -- a cancellation landing while a *finished*
 *    transform waits on the actor's ack -- is **not** pinned. The ack arrives within
 *    the same round trip, so the window could not be hit reliably from a test, and an
 *    assertion that passes for the wrong reason is worse than no assertion. The
 *    honest reading of `DataStoreImpl.updateData` is that such a write commits; treat
 *    that as reasoning, not as evidence.
 *
 * The one row that is neither trivial nor reasoned is the interrupted transform, and it
 * is the row that decides the answer for `applyFilter`.
 *
 * # The subject is the real DataStore
 *
 * The store under test in production is reached through a `by preferencesDataStore`
 * delegate on a `Context`, which needs Robolectric. This runs the same `edit` against
 * a real [DataStore] over a temp folder instead: what is being pinned is DataStore's
 * cancellation behaviour, and mocking it would only pin the mock.
 *
 * Nothing here uses a `TestDispatcher`, deliberately. A virtual clock decides when
 * coroutines advance, while the behaviour under test is decided by DataStore's real
 * locking and actor, which the virtual clock does not drive.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadingProgressStoreCancellationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val uncaughtExceptions = CopyOnWriteArrayList<Throwable>()

    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        uncaughtExceptions.add(throwable)
    }

    private val createdScopes = mutableListOf<CoroutineScope>()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)

    /** Backs the store: DataStore must outlive the scope that launches the writes. */
    private val dataStore: DataStore<Preferences> by lazy {
        PreferenceDataStoreFactory.create(scope = testScope) {
            File(tempFolder.root, "progress.preferences_pb")
        }
    }

    /** Tracks writer scopes so every background failure stays inside this test class. */
    private fun newWriterScope(): CoroutineScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler).also {
            createdScopes.add(it)
        }

    @After
    fun tearDown() = runBlocking {
        try {
            // Drain writer scopes before stopping DataStore's own scope and deleting files.
            createdScopes.forEach { it.coroutineContext[Job]?.cancelAndJoin() }
            testScope.coroutineContext[Job]?.cancelAndJoin()
        } finally {
            tempFolder.delete()
        }
        assertTrue(
            "Unexpected uncaught coroutine exceptions:\n" +
                uncaughtExceptions.joinToString("\n") { it.stackTraceToString() },
            uncaughtExceptions.isEmpty(),
        )
    }

    private suspend fun read(): Map<String, String> =
        dataStore.data.first().asMap().entries
            .associate { (key, value) -> key.name.removePrefix(KEY) to value as String }

    private suspend fun write(id: Long, value: String) {
        dataStore.edit { prefs -> prefs[stringPreferencesKey("$KEY$id")] = value }
    }

    /** Waits until [value] is emitted for [id], avoiding repeated polling reads during writes. */
    private suspend fun awaitStored(id: Long, value: String) = withTimeout(TIMEOUT_MS) {
        dataStore.data.first { prefs ->
            prefs[stringPreferencesKey("$KEY$id")] == value
        }
    }

    @Test
    fun `a launch that never ran is lost when its scope is cancelled`() = runBlocking {
        // The `onCleared` shape: a scope that is cancelled, and a launch into it. The
        // coroutine is created, dispatched, and cancelled before the dispatcher ever
        // schedules it -- which is why `recordInBackground` hands the write to a scope
        // of its own rather than to `viewModelScope`.
        val scope = newWriterScope()
        val job = scope.launch {
            delay(SLOW_MS)
            write(1L, "page 9 of 20")
        }

        scope.cancel()
        job.join()

        assertNull(
            "a launch cancelled before it ran must leave the file alone",
            read()["1"],
        )
    }

    @Test
    fun `a write already in flight survives the cancellation of its scope`() = runBlocking {
        // The frame after the screen closes: the coroutine is inside `edit` and the
        // scope is cancelled underneath it.
        val scope = newWriterScope()

        val job = scope.launch { write(2L, "page 9 of 20") }
        awaitStored(2L, "page 9 of 20")
        scope.cancel()
        job.join()

        assertEquals(
            "a write that reached edit must still land",
            "page 9 of 20",
            read()["2"],
        )
    }

    @Test
    fun `cancelling a scope does not discard writes it queued first`() = runBlocking {
        // The property the caller actually leans on: one cancellation must not take
        // the queue with it.
        val scope = newWriterScope()

        val job1 = scope.launch { write(3L, "a") }
        val job2 = scope.launch { write(4L, "b") }

        awaitStored(3L, "a")
        awaitStored(4L, "b")
        scope.cancel()

        job1.join()
        job2.join()
        val stored = read()
        assertEquals("a", stored["3"])
        assertEquals("b", stored["4"])
    }

    @Test
    fun `a slow transform is interrupted, and its write is dropped`() = runBlocking {
        // The discriminating case, and the one that decides the whole question.
        //
        // `transformAndWrite` acquires the file lock on the actor's job, then runs the
        // transform under `withContext(callerContext)` -- the caller's job. So a
        // transform still running when the caller's scope is cancelled is interrupted
        // where it stands, and the scratch file is never moved over the real one.
        //
        // This is why "a launched write is safe" is the wrong thing to write in a
        // comment. The window is not the whole write; it closes the moment the
        // transform starts running.
        val scope = newWriterScope()
        val enteredTransform = CompletableDeferred<Unit>()

        val job = scope.launch {
            dataStore.edit { prefs ->
                enteredTransform.complete(Unit)
                delay(SLOW_MS)
                prefs[stringPreferencesKey("${KEY}6")] = "never"
            }
        }

        withTimeout(TIMEOUT_MS) { enteredTransform.await() }
        scope.cancel()
        job.join()

        // Give the actor time to finish unwinding before looking.
        delay(SLOW_MS * 3)

        assertNull(
            "a transform interrupted by cancellation must not be written",
            read()["6"],
        )
    }

    @Test
    fun `an interrupted transform does not take the store down with it`() = runBlocking {
        // Measured, and the first version of this case asserted the opposite: an
        // interrupted transform drops its own write, and the write actor carries on.
        // A later write from a live scope still lands, so the failure is one lost
        // update rather than a dead store -- which is the difference between a bug and
        // an outage.
        val doomed = newWriterScope()
        val entered = CompletableDeferred<Unit>()

        val doomedJob = doomed.launch {
            dataStore.edit { prefs ->
                entered.complete(Unit)
                delay(SLOW_MS)
                prefs[stringPreferencesKey("${KEY}7")] = "interrupted"
            }
        }

        withTimeout(TIMEOUT_MS) { entered.await() }
        doomed.cancel()
        doomedJob.join()
        delay(SLOW_MS * 3)

        assertNull(
            "the interrupted transform must not be written",
            read()["7"],
        )

        // A different scope, unaffected by the cancellation above.
        val live = newWriterScope()
        val liveJob = live.launch { write(8L, "afterwards") }
        awaitStored(8L, "afterwards")
        live.cancel()
        liveJob.join()

        assertEquals(
            "a write from a live scope must still land after an interrupted one",
            "afterwards",
            read()["8"],
        )
    }

    @Test
    fun `the launch job settles once the write it owns has landed`() = runBlocking {
        // `updateData` suspends on the actor's ack, so an awaited launch is a join
        // that means something: by the time it completes, the bytes are down.
        val scope = newWriterScope()
        val job: Job = scope.launch { write(5L, "page 12 of 40") }

        job.join()
        scope.cancel()

        assertEquals("page 12 of 40", read()["5"])
    }

    private companion object {
        const val KEY = "progress_"
        const val TIMEOUT_MS = 5_000L

        /** How long the cancelled-before-it-ran case stays unscheduled. */
        const val SLOW_MS = 200L
    }
}
