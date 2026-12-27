package com.example.nhentai.ui.feature.reader

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal class ArchiveCacheFull : IOException("Not enough space to cache archive")

private const val STORAGE_RESERVE = 128L * 1024 * 1024
private const val CHECK_INTERVAL = 16L * 1024 * 1024

// A provider can return a pipe of unknown length. Keep room on the device
// without imposing a fixed size cap on the archive.
internal fun copyArchive(
    input: InputStream,
    output: OutputStream,
    freeSpace: () -> Long,
    checkActive: () -> Unit,
) {
    val buffer = ByteArray(64 * 1024)
    var budget = 0L
    while (true) {
        checkActive()
        val count = input.read(buffer)
        if (count < 0) break
        if (budget < count) {
            budget = minOf(CHECK_INTERVAL, freeSpace() - STORAGE_RESERVE)
            if (budget < count) throw ArchiveCacheFull()
        }
        output.write(buffer, 0, count)
        budget -= count
    }
}
