package com.example.nhentai.data.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.storage.StorageQuota
import com.example.nhentai.data.storage.ThumbnailPolicy
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class StoragePreferencesSnapshotTest {

    @Test fun thumbnailPolicySurvivesReopeningIncludingDisabledAndUnlimited() = runTest {
        val store = ScriptedDataStore()
        val prefs = StoragePreferences(store, null)
        assertEquals(ThumbnailPolicy(), prefs.thumbnailPolicy())
        for (policy in listOf(ThumbnailPolicy(true, 300), ThumbnailPolicy(false, 300), ThumbnailPolicy(true, 0))) {
            prefs.setThumbnailPolicy(policy)
            assertEquals(policy, StoragePreferences(store, null).thumbnailPolicy())
        }
        assertEquals(StorageLimit.GB2, prefs.currentLimit())
    }

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class ScriptedDataStore(
        initial: Preferences = emptyPreferences(),
    ) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state

        var failWith: Throwable? = null
        var afterTransform: (() -> Unit)? = null

        override suspend fun updateData(
            transform: suspend (t: Preferences) -> Preferences,
        ): Preferences {
            val updated = transform(state.value)
            afterTransform?.invoke()
            failWith?.let { throw it }
            state.value = updated
            return updated
        }
    }

    private class FakeSharedPreferences : SharedPreferences {
        private val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = values[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) pending[key] = null
            }
            override fun clear(): SharedPreferences.Editor = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) values.clear()
                pending.forEach { (k, v) ->
                    if (v == null) values.remove(k) else values[k] = v
                }
            }
        }

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private fun contextWithPrefs(prefs: SharedPreferences): Context {
        val filesDir = tempFolder.newFolder("files_${System.nanoTime()}")
        return mockk(relaxed = true) {
            every { applicationContext } returns this
            every { getSharedPreferences(any(), any()) } returns prefs
            every { this@mockk.filesDir } returns filesDir
        }
    }

    @Test
    fun `persists limit and downloaded bytes snapshots across cold restarts without blocking`() = runTest {
        val sharedPrefs = FakeSharedPreferences()
        val firstRunPrefs = StoragePreferences(contextWithPrefs(sharedPrefs))

        assertEquals(StorageLimit.Default, firstRunPrefs.cachedLimit())
        assertEquals(0L, firstRunPrefs.cachedDownloadedBytes())

        firstRunPrefs.setLimit(StorageLimit.GB6)
        firstRunPrefs.updateCachedDownloadedBytes(1_234_567_890L)

        // Simulate next process cold start reading from the same SharedPreferences
        val secondRunPrefs = StoragePreferences(contextWithPrefs(sharedPrefs))
        assertEquals(StorageLimit.GB6, secondRunPrefs.cachedLimit())
        assertEquals(1_234_567_890L, secondRunPrefs.cachedDownloadedBytes())
    }

    @Test
    fun `setLimit keeps cachedLimit and persisted snapshot unchanged when DataStore write throws IOException`() = runTest {
        val sharedPrefs = FakeSharedPreferences()
        val dataStore = ScriptedDataStore()
        val prefs = StoragePreferences(dataStore, sharedPrefs)

        prefs.setLimit(StorageLimit.GB1)
        assertEquals(StorageLimit.GB1, prefs.cachedLimit())

        val failure = IOException("disk full")
        dataStore.failWith = failure

        var thrown: IOException? = null
        try {
            prefs.setLimit(StorageLimit.GB6)
            fail("Expected IOException to propagate")
        } catch (e: IOException) {
            thrown = e
        }

        assertSame(failure, thrown)
        assertEquals(StorageLimit.GB1, prefs.cachedLimit())
        assertEquals(StorageLimit.GB1, StoragePreferences(dataStore, sharedPrefs).cachedLimit())
        assertEquals(StorageLimit.GB1, prefs.currentLimit())
    }

    @Test
    fun `setLimit keeps cachedLimit and persisted snapshot unchanged when DataStore write is cancelled`() = runTest {
        val sharedPrefs = FakeSharedPreferences()
        val dataStore = ScriptedDataStore()
        val prefs = StoragePreferences(dataStore, sharedPrefs)

        prefs.setLimit(StorageLimit.GB1)
        val cancellation = CancellationException("write cancelled")
        dataStore.failWith = cancellation

        var thrown: CancellationException? = null
        try {
            prefs.setLimit(StorageLimit.GB10)
            fail("Expected CancellationException to propagate")
        } catch (e: CancellationException) {
            thrown = e
        }

        assertSame(cancellation, thrown)
        assertEquals(StorageLimit.GB1, prefs.cachedLimit())
        assertEquals(StorageLimit.GB1, StoragePreferences(dataStore, sharedPrefs).cachedLimit())
        assertEquals(StorageLimit.GB1, prefs.currentLimit())
    }

    @Test
    fun `setLimit updates cachedLimit only after DataStore edit commits`() = runTest {
        val sharedPrefs = FakeSharedPreferences()
        val dataStore = ScriptedDataStore()
        val prefs = StoragePreferences(dataStore, sharedPrefs)

        prefs.setLimit(StorageLimit.GB1)
        var snapshotBeforeCommit: StorageLimit? = null
        dataStore.afterTransform = { snapshotBeforeCommit = prefs.cachedLimit() }

        prefs.setLimit(StorageLimit.GB6)

        assertEquals(StorageLimit.GB1, snapshotBeforeCommit)
        assertEquals(StorageLimit.GB6, prefs.cachedLimit())
        assertEquals(StorageLimit.GB6, StoragePreferences(dataStore, sharedPrefs).cachedLimit())
    }

    @Test
    fun `StorageQuota measure refreshes cachedDownloadedBytes snapshot`() = runTest {
        val externalRoot = tempFolder.newFolder("external")
        val cacheDir = tempFolder.newFolder("cache")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns externalRoot
            every { this@mockk.cacheDir } returns cacheDir
        }
        val paths = DownloadPaths(context)
        val galleryDir = paths.galleryDir(42L).apply { mkdirs() }
        File(galleryDir, "001.webp").writeBytes(ByteArray(4096) { 0x11 })

        val preferences = mockk<StoragePreferences>(relaxed = true)
        val quota = StorageQuota(context, paths, preferences)

        val usage = quota.measure()

        assertEquals(4096L, usage.downloadsBytes)
        verify(exactly = 1) { preferences.updateCachedDownloadedBytes(4096L) }
    }

    @Test
    fun `StorageQuota measure uses completed meta totalBytes fast-path without scanning pages`() = runTest {
        val externalRoot = tempFolder.newFolder("external_meta")
        val cacheDir = tempFolder.newFolder("cache_meta")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns externalRoot
            every { this@mockk.cacheDir } returns cacheDir
        }
        val paths = DownloadPaths(context)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val metaStore = DownloadMetaStore(paths, json)

        // Write completed metadata claiming 50_000L page bytes without writing individual page files
        metaStore.write(
            DownloadMeta(
                galleryId = 99L,
                mediaId = "m99",
                title = DownloadTitle(english = "G99", pretty = "G99"),
                pageCount = 10,
                downloadedPages = 10,
                totalBytes = 50_000L,
                completedAtEpochSeconds = 1_700_000_000L,
            ),
        )
        val metaLen = paths.metaFile(99L).length()
        val preferences = mockk<StoragePreferences>(relaxed = true)
        val quota = StorageQuota(context, paths, preferences, metaStore)

        val usage = quota.measure()

        assertEquals(50_000L + metaLen, usage.downloadsBytes)
        verify(exactly = 1) { preferences.updateCachedDownloadedBytes(50_000L + metaLen) }
    }

    @Test
    fun `shouldPruneWork throttles WorkManager pruning to once per interval`() {
        val sharedPrefs = FakeSharedPreferences()
        val prefs = StoragePreferences(contextWithPrefs(sharedPrefs))
        val dayMs = 24L * 60L * 60L * 1000L

        assertTrue(prefs.shouldPruneWork(nowMs = 1_000L, intervalMs = dayMs))
        assertFalse(prefs.shouldPruneWork(nowMs = 1_000L + dayMs - 1L, intervalMs = dayMs))
        assertTrue(prefs.shouldPruneWork(nowMs = 1_000L + dayMs, intervalMs = dayMs))
    }

    @Test
    fun `shouldPruneWork recovers instead of stalling when clock moves backward`() {
        val sharedPrefs = FakeSharedPreferences()
        val prefs = StoragePreferences(contextWithPrefs(sharedPrefs))
        val dayMs = 24L * 60L * 60L * 1000L

        assertTrue(prefs.shouldPruneWork(nowMs = 10_000L, intervalMs = dayMs))
        assertFalse(prefs.shouldPruneWork(nowMs = 10_500L, intervalMs = dayMs))
        // Clock jumped behind lastPruned; prune must run and re-anchor timestamp.
        assertTrue(prefs.shouldPruneWork(nowMs = 5_000L, intervalMs = dayMs))
        assertFalse(prefs.shouldPruneWork(nowMs = 5_500L, intervalMs = dayMs))
        assertTrue(prefs.shouldPruneWork(nowMs = 5_000L + dayMs, intervalMs = dayMs))
    }
}
