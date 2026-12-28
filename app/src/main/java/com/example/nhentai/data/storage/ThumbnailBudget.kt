package com.example.nhentai.data.storage

import com.example.nhentai.data.preferences.StorageLimit
import com.example.nhentai.data.storage.DiskCacheBudgetResolver.MIB

/** A zero MB setting explicitly selects unlimited. Disabled is a separate, reversible choice. */
data class ThumbnailPolicy(val enabled: Boolean = true, val megabytes: Int = 256) {
    init { require(megabytes >= 0) }

    fun effectiveBytes(total: StorageLimit, downloads: Long, images: Long, used: Long, free: Long): Long {
        if (!enabled) return 0L
        val requested = if (megabytes == 0) Long.MAX_VALUE else megabytes * MIB
        val remaining = (total.bytes - downloads.coerceAtLeast(0)).coerceAtLeast(0)
        val quota = (remaining - images.coerceAtLeast(0)).coerceAtLeast(0)
        // Existing bytes already occupy disk. Keep a reserve even in unlimited mode.
        val growth = (free - 128 * MIB).coerceAtLeast(0)
        return minOf(requested, quota, used.coerceIn(0, Long.MAX_VALUE - growth) + growth)
    }
}

internal fun trimTarget(limit: Long): Long = limit - limit / 10
