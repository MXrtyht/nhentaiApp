package com.example.nhentai.data.download

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream

class MangaDownloadWorkerRetryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `non-429 4xx responses are never retried even when URL contains 429`() {
        val error = HttpStatusException(
            code = 404,
            retryAfterMs = 1_000L,
            message = "HTTP 404 for https://i.example/galleries/429123/001.jpg",
        )

        assertNull(
            downloadRetryDelayMs(
                error = error,
                attempt = 0,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
    }

    @Test
    fun `429 honours Retry-After within cap and aborts when exceeding cap or overflowing`() {
        assertEquals(
            5_000L,
            downloadRetryDelayMs(
                error = HttpStatusException(code = 429, retryAfterMs = 5_000L),
                attempt = 0,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
        assertNull(
            downloadRetryDelayMs(
                error = HttpStatusException(code = 429, retryAfterMs = 60_001L),
                attempt = 0,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
        assertNull(
            downloadRetryDelayMs(
                error = HttpStatusException(code = 429, retryAfterMs = Long.MAX_VALUE),
                attempt = 0,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
    }

    @Test
    fun `429 without Retry-After uses rate limit backoff`() {
        assertEquals(
            3_000L,
            downloadRetryDelayMs(
                error = HttpStatusException(code = 429, retryAfterMs = null),
                attempt = 0,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
    }

    @Test
    fun `5xx responses back off linearly by attempt`() {
        assertEquals(
            1_000L,
            downloadRetryDelayMs(
                error = HttpStatusException(code = 503),
                attempt = 0,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
        assertEquals(
            2_000L,
            downloadRetryDelayMs(
                error = HttpStatusException(code = 500),
                attempt = 1,
                baseBackoffMs = 1_000L,
                rateLimitBackoffMs = 3_000L,
                maxRetryAfterMs = 60_000L,
            ),
        )
    }

    @Test
    fun `commitDownloadedFile moves temp file into target and returns byte count`() {
        val dir = tempFolder.newFolder("commit")
        val temp = File(dir, "001.jpg.part").apply { writeBytes("page-data".toByteArray()) }
        val target = File(dir, "001.jpg")

        val written = commitDownloadedFile(temp, target)

        assertEquals(9L, written)
        assertFalse(temp.exists())
        assertTrue(target.exists())
        assertArrayEquals("page-data".toByteArray(), target.readBytes())
    }

    @Test
    fun `writeValidatedStream deletes destination on empty body`() {
        val dest = File(tempFolder.newFolder("empty"), "001.jpg.part")

        assertThrows(IOException::class.java) {
            writeValidatedStream(
                input = ByteArrayInputStream(ByteArray(0)),
                destination = dest,
                contentLength = 0L,
                url = "https://i.example/1.jpg",
            )
        }
        assertFalse(dest.exists())
    }

    @Test
    fun `writeValidatedStream deletes destination on truncated body`() {
        val dest = File(tempFolder.newFolder("truncated"), "001.jpg.part")

        assertThrows(IOException::class.java) {
            writeValidatedStream(
                input = ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)),
                destination = dest,
                contentLength = 10L,
                url = "https://i.example/1.jpg",
            )
        }
        assertFalse(dest.exists())
    }

    @Test
    fun `writeValidatedStream deletes destination on mid-stream IOException`() {
        val dest = File(tempFolder.newFolder("iofail"), "001.jpg.part")
        val failingStream = object : InputStream() {
            private var count = 0
            override fun read(): Int {
                if (count++ >= 3) throw IOException("connection reset")
                return 0x42
            }
        }

        assertThrows(IOException::class.java) {
            writeValidatedStream(
                input = failingStream,
                destination = dest,
                contentLength = -1L,
                url = "https://i.example/1.jpg",
            )
        }
        assertFalse(dest.exists())
    }

    @Test
    fun `writeValidatedStream accepts exact or unknown content length when non-empty`() {
        val dir = tempFolder.newFolder("valid")
        val data = "hello-image".toByteArray()

        val exactDest = File(dir, "exact.jpg.part")
        assertEquals(
            data.size.toLong(),
            writeValidatedStream(
                input = ByteArrayInputStream(data),
                destination = exactDest,
                contentLength = data.size.toLong(),
                url = "https://i.example/exact.jpg",
            ),
        )
        assertArrayEquals(data, exactDest.readBytes())

        val chunkedDest = File(dir, "chunked.jpg.part")
        assertEquals(
            data.size.toLong(),
            writeValidatedStream(
                input = ByteArrayInputStream(data),
                destination = chunkedDest,
                contentLength = -1L,
                url = "https://i.example/chunked.jpg",
            ),
        )
        assertArrayEquals(data, chunkedDest.readBytes())
    }

    @Test
    fun `commitDownloadedFile falls back to copy when rename fails and removes temp`() {
        val dir = tempFolder.newFolder("copy-fallback-ok")
        val payload = "fallback-data".toByteArray()
        val temp = File(dir, "001.jpg.part").apply { writeBytes(payload) }
        val target = File(dir, "001.jpg")
        var renameCalled = false

        val written = commitDownloadedFile(
            temp = temp,
            target = target,
            rename = { _, _ ->
                renameCalled = true
                false
            },
        )

        assertTrue(renameCalled)
        assertEquals(payload.size.toLong(), written)
        assertFalse(temp.exists())
        assertTrue(target.exists())
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun `commitDownloadedFile deletes partial target and temp when copy throws IOException`() {
        val dir = tempFolder.newFolder("copy-fallback-io-fail")
        val temp = File(dir, "001.jpg.part").apply { writeBytes("full-page-data".toByteArray()) }
        val target = File(dir, "001.jpg")

        val error = assertThrows(IOException::class.java) {
            commitDownloadedFile(
                temp = temp,
                target = target,
                rename = { _, _ -> false },
                copy = { _, to ->
                    to.writeBytes("part".toByteArray())
                    throw IOException("disk full")
                },
            )
        }

        assertEquals("disk full", error.message)
        assertFalse(target.exists())
        assertFalse(temp.exists())
    }

    @Test
    fun `commitDownloadedFile deletes truncated target and temp when copied byte count mismatches`() {
        val dir = tempFolder.newFolder("copy-fallback-truncated")
        val temp = File(dir, "001.jpg.part").apply { writeBytes("full-page-data".toByteArray()) }
        val target = File(dir, "001.jpg")

        val error = assertThrows(IOException::class.java) {
            commitDownloadedFile(
                temp = temp,
                target = target,
                rename = { _, _ -> false },
                copy = { _, to ->
                    to.writeBytes("short".toByteArray())
                    to
                },
            )
        }

        assertTrue(
            "expected incomplete copy message, got: ${error.message}",
            error.message?.contains("Incomplete copy") == true,
        )
        assertFalse(target.exists())
        assertFalse(temp.exists())
    }
}
