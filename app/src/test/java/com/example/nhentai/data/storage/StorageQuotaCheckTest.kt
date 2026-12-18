package com.example.nhentai.data.storage

import android.content.Context
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import coil3.disk.DiskCache
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.preferences.StoragePreferences
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(DelicateCoilApi::class)
class StorageQuotaCheckTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @After
    fun tearDown() {
        runCatching { SingletonImageLoader.reset() }
    }

    @Test
    fun `clearing the image cache does not re-scan the download tree`() = runTest {
        val externalRoot = tmp.newFolder("external")
        val cacheDir = tmp.newFolder("cache")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns externalRoot
            every { this@mockk.cacheDir } returns cacheDir
        }
        val paths = DownloadPaths(context)
        val galleryDir = paths.galleryDir(99L).apply { mkdirs() }
        File(galleryDir, "001.webp").writeBytes(ByteArray(4096))
        paths.metaFile(99L).writeText("{}")

        val meta = DownloadMeta(
            galleryId = 99L,
            mediaId = "m99",
            title = DownloadTitle(english = "G99", pretty = "G99"),
            pageCount = 10,
            downloadedPages = 10,
            totalBytes = 900L * 1024 * 1024,
            completedAtEpochSeconds = 1_700_000_000L,
        )
        val metaStore = mockk<DownloadMetaStore>()
        every { metaStore.readNow(99L) } returns meta

        var cacheSize = 200L * 1024 * 1024
        val imageLoader = mockk<ImageLoader>(relaxed = true)
        val diskCache = mockk<DiskCache>(relaxed = true)
        every { imageLoader.diskCache } returns diskCache
        every { diskCache.size } answers { cacheSize }
        every { diskCache.clear() } answers { cacheSize = 0L }
        SingletonImageLoader.setUnsafe(imageLoader)

        val preferences = mockk<StoragePreferences>(relaxed = true)
        coEvery { preferences.currentLimit() } returns StorageLimit.GB1
        every { preferences.updateCachedDownloadedBytes(any()) } returns Unit

        val quota = StorageQuota(context, paths, preferences, metaStore)
        val result = quota.check()

        assertTrue(result is QuotaCheck.FreedCache)
        result as QuotaCheck.FreedCache
        assertEquals(result.usageBefore.downloadsBytes, result.usageAfter.downloadsBytes)
        assertEquals(0L, result.usageAfter.imageCacheBytes)
        verify(exactly = 1) { metaStore.readNow(99L) }
    }

    @Test
    fun `does not clear image cache when downloads alone already exceed limit`() = runTest {
        val externalRoot = tmp.newFolder("external_over")
        val cacheDir = tmp.newFolder("cache_over")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns externalRoot
            every { this@mockk.cacheDir } returns cacheDir
        }
        val paths = DownloadPaths(context)
        val galleryDir = paths.galleryDir(100L).apply { mkdirs() }
        File(galleryDir, "001.webp").writeBytes(ByteArray(4096))
        paths.metaFile(100L).writeText("{}")

        val meta = DownloadMeta(
            galleryId = 100L,
            mediaId = "m100",
            title = DownloadTitle(english = "G100", pretty = "G100"),
            pageCount = 10,
            downloadedPages = 10,
            totalBytes = 1_100L * 1024 * 1024,
            completedAtEpochSeconds = 1_700_000_000L,
        )
        val metaStore = mockk<DownloadMetaStore>()
        every { metaStore.readNow(100L) } returns meta

        var cacheSize = 200L * 1024 * 1024
        val imageLoader = mockk<ImageLoader>(relaxed = true)
        val diskCache = mockk<DiskCache>(relaxed = true)
        every { imageLoader.diskCache } returns diskCache
        every { diskCache.size } answers { cacheSize }
        every { diskCache.clear() } answers { cacheSize = 0L }
        SingletonImageLoader.setUnsafe(imageLoader)

        val preferences = mockk<StoragePreferences>(relaxed = true)
        coEvery { preferences.currentLimit() } returns StorageLimit.GB1
        every { preferences.updateCachedDownloadedBytes(any()) } returns Unit

        val quota = StorageQuota(context, paths, preferences, metaStore)
        val result = quota.check()

        assertTrue(result is QuotaCheck.Exceeded)
        result as QuotaCheck.Exceeded
        assertEquals(200L * 1024 * 1024, result.usage.imageCacheBytes)
        verify(exactly = 0) { diskCache.clear() }
    }
}
