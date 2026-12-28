package com.example.nhentai.data.storage

import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.storage.DiskCacheBudgetResolver.MIB
import com.example.nhentai.ui.feature.settings.StorageUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ThumbnailBudgetTest {
    @Test fun defaultAndCustomCapsAreUpperBoundsNotReservations() {
        assertEquals(256 * MIB, ThumbnailPolicy().effectiveBytes(StorageLimit.GB2, 0, 0, 0, 2048 * MIB))
        assertEquals(300 * MIB, ThumbnailPolicy(true, 300).effectiveBytes(StorageLimit.GB2, 0, 0, 0, 2048 * MIB))
        assertEquals(0L, ThumbnailPolicy(false, 300).effectiveBytes(StorageLimit.GB2, 0, 0, 0, 2048 * MIB))
        assertThrows(IllegalArgumentException::class.java) { ThumbnailPolicy(true, -1) }
    }

    @Test fun totalBudgetCountsBothDownloadsAndCoilEvenInUncappedMode() {
        for (mb in listOf(0, 256, 4096)) {
            val policy = ThumbnailPolicy(true, mb)
            assertEquals(148 * MIB, policy.effectiveBytes(StorageLimit.GB2, 1500 * MIB, 400 * MIB, 0, 2048 * MIB))
            assertEquals(0, policy.effectiveBytes(StorageLimit.GB1, 1500 * MIB, 400 * MIB, 0, 2048 * MIB))
        }
    }

    @Test fun currentBytesAreCountedOnceAndFreeSpaceIsProtected() {
        val policy = ThumbnailPolicy(true, 0)
        assertEquals(100 * MIB, policy.effectiveBytes(StorageLimit.Unlimited, 0, 0, 100 * MIB, 120 * MIB))
        assertEquals(200 * MIB, policy.effectiveBytes(StorageLimit.Unlimited, 0, 0, 100 * MIB, 228 * MIB))
        assertTrue(policy.effectiveBytes(StorageLimit.Unlimited, 0, 0, 100 * MIB, Long.MAX_VALUE) > 0)
        assertEquals(90 * MIB, trimTarget(100 * MIB))
    }

    @Test fun usageAndSettingsAgreeAtTheLimit() {
        val usage = StorageUsage(400 * MIB, 100 * MIB, 12 * MIB)
        val ui = StorageUiState(
            downloadsBytes = usage.downloadsBytes, imageCacheBytes = usage.imageCacheBytes,
            thumbnailBytes = usage.thumbnailBytes, limit = StorageLimit.MB512,
        )
        assertEquals(512 * MIB, usage.totalBytes)
        assertEquals(usage.totalBytes, ui.totalBytes)
        assertTrue(!ui.isOverLimit)
        assertTrue(ui.copy(thumbnailBytes = usage.thumbnailBytes + 1).isOverLimit)
    }
}
