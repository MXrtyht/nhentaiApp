package com.example.nhentai

import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.preferences.StoragePreferences
import com.example.nhentai.data.storage.DiskCacheBudgetResolver
import com.example.nhentai.data.storage.DiskCacheConstraintSource
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DiskCacheBudgetTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var storagePreferences: StoragePreferences
    private lateinit var app: NhentaiApplication

    @Before
    fun setUp() {
        storagePreferences = mockk()
        app = NhentaiApplication().apply {
            this.storagePreferences = this@DiskCacheBudgetTest.storagePreferences
        }
    }

    private fun fakeCacheDir(
        parentTotalSpaceBytes: Long,
        parentUsableSpaceBytes: Long = 100L * 1024 * 1024 * 1024,
    ): File {
        val parent = mockk<File> {
            every { totalSpace } returns parentTotalSpaceBytes
            every { usableSpace } returns parentUsableSpaceBytes
        }
        return mockk {
            every { parentFile } returns parent
            every { listFiles() } returns null
        }
    }

    @Test
    fun `unlimited storage limit caps disk cache at 6 GiB when device disk allows`() {
        every { storagePreferences.cachedLimit() } returns StorageLimit.Unlimited
        // 256 GiB disk -> 3% is 7.68 GiB, so Unlimited budgetCap (6 GiB) wins
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = 256L * 1024 * 1024 * 1024)

        val resolved = app.resolveDiskCacheMaxBytes(cacheDir)

        assertEquals(6L * 1024 * 1024 * 1024, resolved)
        verify(exactly = 0) { cacheDir.listFiles() }
    }

    @Test
    fun `higher finite storage tiers scale disk cache ceiling proportionally at 50 percent`() {
        every { storagePreferences.cachedDownloadedBytes() } returns 0L
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = 256L * 1024 * 1024 * 1024)

        every { storagePreferences.cachedLimit() } returns StorageLimit.GB2
        assertEquals(1L * 1024 * 1024 * 1024, app.resolveDiskCacheMaxBytes(cacheDir))

        every { storagePreferences.cachedLimit() } returns StorageLimit.GB4
        assertEquals(2L * 1024 * 1024 * 1024, app.resolveDiskCacheMaxBytes(cacheDir))

        every { storagePreferences.cachedLimit() } returns StorageLimit.GB6
        assertEquals(3L * 1024 * 1024 * 1024, app.resolveDiskCacheMaxBytes(cacheDir))

        every { storagePreferences.cachedLimit() } returns StorageLimit.GB10
        assertEquals(5L * 1024 * 1024 * 1024, app.resolveDiskCacheMaxBytes(cacheDir))
    }

    @Test
    fun `finite storage limit subtracts downloaded bytes from configured quota`() {
        every { storagePreferences.cachedLimit() } returns StorageLimit.GB1 // 1024 MiB
        every { storagePreferences.cachedDownloadedBytes() } returns 400L * 1024 * 1024 // 400 MiB
        // Remaining budget = 624 MiB; 3% of 200 GiB = 6 GiB -> 624 MiB wins
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = 200L * 1024 * 1024 * 1024)

        val resolved = app.resolveDiskCacheMaxBytes(cacheDir)

        assertEquals(624L * 1024 * 1024, resolved)
    }

    @Test
    fun `high tier subtracts downloaded bytes and respects scaled tier ceiling`() {
        every { storagePreferences.cachedLimit() } returns StorageLimit.GB10 // 10 GiB -> 5 GiB ceiling
        // 3 GiB downloaded -> 7 GiB remaining -> clamped to 5 GiB tier ceiling
        every { storagePreferences.cachedDownloadedBytes() } returns 3L * 1024 * 1024 * 1024
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = 256L * 1024 * 1024 * 1024)
        assertEquals(5L * 1024 * 1024 * 1024, app.resolveDiskCacheMaxBytes(cacheDir))

        // 7 GiB downloaded -> 3 GiB remaining -> 3 GiB wins
        every { storagePreferences.cachedDownloadedBytes() } returns 7L * 1024 * 1024 * 1024
        assertEquals(3L * 1024 * 1024 * 1024, app.resolveDiskCacheMaxBytes(cacheDir))
    }

    @Test
    fun `clamps disk cache to 128 MiB floor when downloads exceed configured limit`() {
        every { storagePreferences.cachedLimit() } returns StorageLimit.MB512
        every { storagePreferences.cachedDownloadedBytes() } returns 800L * 1024 * 1024
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = 200L * 1024 * 1024 * 1024)

        val resolved = app.resolveDiskCacheMaxBytes(cacheDir)

        assertEquals(128L * 1024 * 1024, resolved)
    }

    @Test
    fun `caps disk cache at 3 percent of total space on smaller partitions`() {
        every { storagePreferences.cachedLimit() } returns StorageLimit.GB10
        every { storagePreferences.cachedDownloadedBytes() } returns 0L
        // 20 GiB disk -> 3% is 614.4 MiB, which is smaller than 5 GiB budgetCap
        val totalSpace = 20L * 1024 * 1024 * 1024
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = totalSpace)

        val resolved = app.resolveDiskCacheMaxBytes(cacheDir)

        assertEquals((totalSpace * 0.03).toLong(), resolved)
    }

    @Test
    fun `caps disk cache at 25 percent of remaining free space when device storage is tight`() {
        every { storagePreferences.cachedLimit() } returns StorageLimit.GB10
        every { storagePreferences.cachedDownloadedBytes() } returns 0L
        // 256 GiB partition, but only 1 GiB free -> 25% is 256 MiB
        val cacheDir = fakeCacheDir(
            parentTotalSpaceBytes = 256L * 1024 * 1024 * 1024,
            parentUsableSpaceBytes = 1024L * 1024 * 1024,
        )

        val resolved = app.resolveDiskCacheMaxBytes(cacheDir)

        assertEquals(256L * 1024 * 1024, resolved)
    }

    @Test
    fun `falls back cleanly when snapshot reads throw and never walks cache directory`() {
        every { storagePreferences.cachedLimit() } throws IllegalStateException("snapshot error")
        every { storagePreferences.cachedDownloadedBytes() } throws RuntimeException("snapshot error")
        // Default limit is GB2 (2 GiB) -> 1 GiB; unknown totalSpace/usableSpace (0L) falls back to budgetCap
        val cacheDir = fakeCacheDir(parentTotalSpaceBytes = 0L, parentUsableSpaceBytes = 0L)

        val resolved = app.resolveDiskCacheMaxBytes(cacheDir)

        assertEquals(1024L * 1024 * 1024, resolved)
        verify(exactly = 0) { cacheDir.listFiles() }
    }

    @Test
    fun `resolver reports exact constraint source across all limit branches`() {
        val mib = 1024L * 1024L
        val gib = 1024L * mib
        val largeTotal = 256L * gib
        val largeUsable = 100L * gib

        // 1. Unlimited mode ceiling (6 GiB)
        val unlimited = DiskCacheBudgetResolver.resolve(
            configuredLimit = StorageLimit.Unlimited,
            downloadedBytes = 10L * gib,
            existingCacheBytes = 0L,
            totalDiskBytes = largeTotal,
            usableDiskBytes = largeUsable,
        )
        assertEquals(6L * gib, unlimited.effectiveMaxBytes)
        assertEquals(DiskCacheConstraintSource.UnlimitedCeiling, unlimited.constraintSource)

        // 2. Configured storage limit (2 GiB -> 1 GiB tier ceiling when no downloads)
        val configured = DiskCacheBudgetResolver.resolve(
            configuredLimit = StorageLimit.GB2,
            downloadedBytes = 0L,
            existingCacheBytes = 0L,
            totalDiskBytes = largeTotal,
            usableDiskBytes = largeUsable,
        )
        assertEquals(1L * gib, configured.effectiveMaxBytes)
        assertEquals(DiskCacheConstraintSource.ConfiguredStorageLimit, configured.constraintSource)

        // 3. Remaining storage quota after subtracting downloads (1 GiB limit - 400 MiB downloads = 624 MiB)
        val remaining = DiskCacheBudgetResolver.resolve(
            configuredLimit = StorageLimit.GB1,
            downloadedBytes = 400L * mib,
            existingCacheBytes = 0L,
            totalDiskBytes = largeTotal,
            usableDiskBytes = largeUsable,
        )
        assertEquals(624L * mib, remaining.effectiveMaxBytes)
        assertEquals(DiskCacheConstraintSource.RemainingStorageQuota, remaining.constraintSource)

        // 4. Minimum 128 MiB floor when downloads consume almost all or more than quota
        val floor = DiskCacheBudgetResolver.resolve(
            configuredLimit = StorageLimit.MB512,
            downloadedBytes = 450L * mib,
            existingCacheBytes = 0L,
            totalDiskBytes = largeTotal,
            usableDiskBytes = largeUsable,
        )
        assertEquals(128L * mib, floor.effectiveMaxBytes)
        assertEquals(DiskCacheConstraintSource.MinimumFloor, floor.constraintSource)

        // 5. Device total space (3% of 20 GiB partition)
        val smallPartition = 20L * gib
        val totalCap = DiskCacheBudgetResolver.resolve(
            configuredLimit = StorageLimit.GB10,
            downloadedBytes = 0L,
            existingCacheBytes = 0L,
            totalDiskBytes = smallPartition,
            usableDiskBytes = 15L * gib,
        )
        assertEquals((smallPartition * 0.03).toLong(), totalCap.effectiveMaxBytes)
        assertEquals(DiskCacheConstraintSource.DeviceTotalSpace, totalCap.constraintSource)

        // 6. Device free space (existing 50 MiB + 25% of 800 MiB free = 250 MiB)
        val freeCap = DiskCacheBudgetResolver.resolve(
            configuredLimit = StorageLimit.GB10,
            downloadedBytes = 0L,
            existingCacheBytes = 50L * mib,
            totalDiskBytes = largeTotal,
            usableDiskBytes = 800L * mib,
        )
        assertEquals(250L * mib, freeCap.effectiveMaxBytes)
        assertEquals(DiskCacheConstraintSource.DeviceFreeSpace, freeCap.constraintSource)
    }
}
