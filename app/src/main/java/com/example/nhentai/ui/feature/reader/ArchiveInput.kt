package com.example.nhentai.ui.feature.reader

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import me.zhanghai.android.libarchive.Archive

/** The provider's grant belongs to this descriptor. Never reopen its path. */
internal suspend fun withArchive(context: Context, uri: Uri, read: suspend (ComicArchive) -> Unit) {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) throw ArchiveReadException(ArchiveFailure.ACCESS)
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw ArchiveReadException(ArchiveFailure.ACCESS)
    descriptor.use {
        val seekable = try {
            Os.lseek(it.fileDescriptor, 0, OsConstants.SEEK_SET)
            true
        } catch (error: ErrnoException) {
            if (error.errno != OsConstants.ESPIPE) throw error
            false
        }
        if (seekable) {
            withSeekableArchive(it, read)
        } else {
            // Only non-seekable pipes need a temporary copy. Do not allow an unbounded
            // provider stream to fill storage just by sending an ACTION_VIEW intent.
            val temp = try {
                File.createTempFile("reader-", ".zip", context.cacheDir)
            } catch (_: IOException) {
                throw ArchiveReadException(ArchiveFailure.CACHE)
            }
            try {
                cachePipe(temp, it)
                ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use { local ->
                    temp.delete()
                    withSeekableArchive(local, read)
                }
            } finally {
                temp.delete()
            }
        }
    }
}

internal suspend fun withSeekableArchive(
    descriptor: ParcelFileDescriptor,
    read: suspend (ComicArchive) -> Unit,
) {
    val size = descriptor.statSize
    val fd = descriptor.fileDescriptor
    // Avoid narrowing ZIP64 sizes to a 32-bit size_t. Some providers implement seek
    // but not mmap; libarchive can also seek on the original descriptor directly.
    val address = if (size > 0 && Process.is64Bit()) {
        try {
            Os.mmap(0, size, OsConstants.PROT_READ, OsConstants.MAP_PRIVATE, fd, 0)
        } catch (_: ErrnoException) {
            null
        }
    } else null
    try {
        ComicArchive { handle ->
            if (address != null) {
                Archive.readOpenMemoryUnsafe(handle, address, size)
            } else {
                Os.lseek(fd, 0, OsConstants.SEEK_SET)
                Archive.readOpenFd(handle, descriptor.fd, 64 * 1024L)
            }
        }.use { read(it) }
    } finally {
        if (address != null) Os.munmap(address, size)
    }
}

private suspend fun cachePipe(file: File, descriptor: ParcelFileDescriptor) {
    val context = currentCoroutineContext()
    try {
        runInterruptible {
            ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                file.outputStream().use { output -> copyPipe(input, output, context) }
            }
        }
    } catch (failure: IOException) {
        if (failure is ArchiveReadException) throw failure
        throw ArchiveReadException(ArchiveFailure.CACHE)
    }
}

internal fun copyPipe(
    input: InputStream,
    output: OutputStream,
    context: CoroutineContext,
    limit: Long = 1024L * 1024 * 1024,
) {
    val bytes = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        context.ensureActive()
        val count = input.read(bytes)
        if (count < 0) break
        total += count
        if (total > limit) throw ArchiveReadException(ArchiveFailure.STREAM_LIMIT)
        output.write(bytes, 0, count)
    }
}
