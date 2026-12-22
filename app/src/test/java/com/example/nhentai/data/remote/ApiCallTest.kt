package com.example.nhentai.data.remote

import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class ApiCallTest {

    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val plainType = "text/plain; charset=utf-8".toMediaType()

    @Test
    fun `parseRetryAfterSeconds normalizes invalid, non-positive, overflowing, and valid values`() {
        assertNull(parseRetryAfterSeconds(null))
        assertNull(parseRetryAfterSeconds(""))
        assertNull(parseRetryAfterSeconds("   "))
        assertNull(parseRetryAfterSeconds("-5"))
        assertNull(parseRetryAfterSeconds("0"))
        assertNull(parseRetryAfterSeconds("not-a-number"))
        assertNull(parseRetryAfterSeconds("999999999999999999999"))
        assertNull(parseRetryAfterSeconds(Long.MAX_VALUE.toString()))
        assertEquals(12L, parseRetryAfterSeconds("12"))
        assertEquals(45L, parseRetryAfterSeconds("  45  "))
    }

    @Test
    fun `readErrorMessage parses escaped quotes in valid and truncated json`() {
        val validBody = """{"message":"bad \"token\" value"}""".toResponseBody(jsonType)
        assertEquals(
            """bad "token" value""",
            validBody.readErrorMessage(listOf("message", "error")),
        )

        val truncatedBody = """{"message":"hello \"world\"","padding":"${"a".repeat(20_000)}"""
            .toResponseBody(jsonType)
        assertEquals(
            """hello "world"""",
            truncatedBody.readErrorMessage(listOf("message", "error")),
        )
    }

    @Test
    fun `readErrorMessage respects field priority and falls back cleanly`() {
        val body = """{"error":"fallback error","message":"primary message"}"""
            .toResponseBody(jsonType)
        assertEquals(
            "primary message",
            body.readErrorMessage(listOf("message", "error")),
        )

        val plainBody = "x".repeat(500).toResponseBody(plainType)
        assertEquals(200, plainBody.readErrorMessage()?.length)

        assertNull((null as ResponseBody?).readErrorMessage())
        assertNull("   \n\t  ".toResponseBody(plainType).readErrorMessage())
        assertNull("<!DOCTYPE html><html><body>502 Bad Gateway</body></html>".toResponseBody(plainType).readErrorMessage())
    }

    @Test
    fun `readErrorMessage bounds bytes read and closes body once`() {
        val maxBytes = 16 * 1024
        val bytesRead = AtomicLong(0L)
        val closeCount = AtomicInteger(0)

        val endlessSource = object : Source {
            private val chunk = ByteArray(1024) { 'a'.code.toByte() }
            override fun read(sink: Buffer, byteCount: Long): Long {
                val toWrite = minOf(byteCount, chunk.size.toLong()).toInt()
                sink.write(chunk, 0, toWrite)
                bytesRead.addAndGet(toWrite.toLong())
                return toWrite.toLong()
            }

            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }

        val buffered = endlessSource.buffer()
        val body = object : ResponseBody() {
            override fun contentType(): MediaType = plainType
            override fun contentLength(): Long = -1L
            override fun source(): BufferedSource = buffered
            override fun close() {
                closeCount.incrementAndGet()
                super.close()
            }
        }

        val message = body.readErrorMessage(maxBytes = maxBytes)

        assertEquals(200, message?.length)
        // OkHttp's BufferedSource prefetches up to one internal 8 KiB segment past read().
        assertTrue(
            "Expected bounded read near $maxBytes bytes, got ${bytesRead.get()}",
            bytesRead.get() <= maxBytes + 8 * 1024L,
        )
        assertEquals(1, closeCount.get())
    }
}
