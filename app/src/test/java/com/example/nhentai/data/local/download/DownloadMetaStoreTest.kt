package com.example.nhentai.data.local.download

import android.content.Context
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadMetaStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `unversioned downloads still load without page sizes`() {
        val legacy = """{
          "galleryId":42,"mediaId":"1234","title":{"english":"Sample","pretty":"Sample"},
          "page_count":10,"downloaded_pages":10,"total_bytes":2048,"completed_at":1
        }"""
        val meta = json.decodeFromString<DownloadMeta>(legacy)
        assertEquals(1, meta.schemaVersion)
        assertTrue(meta.pageSizes.isEmpty())
    }

    @Test
    fun `replaceFileWithBackup replaces target on direct rename success`() {
        val dir = tmp.newFolder("direct")
        val target = File(dir, ".meta.json").apply { writeText("""{"v":1}""") }
        val temp = File(dir, ".meta.json.tmp").apply { writeText("""{"v":2}""") }

        replaceFileWithBackup(temp, target)

        assertEquals("""{"v":2}""", target.readText())
        assertFalse(temp.exists())
        assertFalse(File(dir, ".meta.json.tmp.bak").exists())
    }

    @Test
    fun `replaceFileWithBackup moves target to bak and deletes bak on fallback success`() {
        val dir = tmp.newFolder("fallback")
        val target = File(dir, ".meta.json").apply { writeText("""{"v":1}""") }
        val temp = File(dir, ".meta.json.tmp").apply { writeText("""{"v":2}""") }
        var attempts = 0

        replaceFileWithBackup(temp, target) { from, to ->
            attempts++
            // Simulate a filesystem refusing direct rename onto an existing target.
            if (attempts == 1) false else from.renameTo(to)
        }

        assertEquals("""{"v":2}""", target.readText())
        assertFalse(temp.exists())
        assertFalse(File(dir, ".meta.json.tmp.bak").exists())
        assertEquals(3, attempts)
    }

    @Test
    fun `replaceFileWithBackup restores backup when replacement rename fails`() {
        val dir = tmp.newFolder("rollback")
        val target = File(dir, ".meta.json").apply { writeText("""{"v":1}""") }
        val temp = File(dir, ".meta.json.tmp").apply { writeText("""{"v":2}""") }
        var step = 0

        val error = runCatching {
            replaceFileWithBackup(temp, target) { from, to ->
                step++
                when (step) {
                    1 -> false // direct temp -> target fails
                    2 -> from.renameTo(to) // target -> .bak succeeds
                    3 -> false // temp -> target fails again
                    4 -> from.renameTo(to) // .bak -> target restore succeeds
                    else -> error("unexpected rename step $step")
                }
            }
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertEquals("""{"v":1}""", target.readText())
        assertTrue(temp.exists())
        assertFalse(File(dir, ".meta.json.tmp.bak").exists())
    }

    @Test
    fun `replaceFileWithBackup throws and keeps target untouched when backup move fails`() {
        val dir = tmp.newFolder("backup-fail")
        val target = File(dir, ".meta.json").apply { writeText("""{"v":1}""") }
        val temp = File(dir, ".meta.json.tmp").apply { writeText("""{"v":2}""") }

        val error = runCatching {
            replaceFileWithBackup(temp, target) { _, _ -> false }
        }.exceptionOrNull()

        assertTrue(error is IllegalStateException)
        assertEquals("""{"v":1}""", target.readText())
        assertFalse(File(dir, ".meta.json.tmp.bak").exists())
    }

    @Test
    fun `write persists readable metadata and cleans up temp file on failure`() = runTest {
        val root = tmp.newFolder("store")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns root
            every { filesDir } returns root
        }
        val paths = DownloadPaths(context)
        val store = DownloadMetaStore(paths, json)

        val meta = DownloadMeta(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            pageSizes = mapOf(1 to DownloadPageSize(1080, 1620), 10 to DownloadPageSize(800, 600)),
            galleryId = 42L,
            mediaId = "1234",
            title = DownloadTitle(english = "Sample", pretty = "Sample"),
            pageCount = 10,
            downloadedPages = 10,
            totalBytes = 2048L,
            completedAtEpochSeconds = 1_700_000_000L,
        )

        assertTrue(store.write(meta).isSuccess)
        assertEquals(meta, store.read(42L))
        assertEquals(meta, store.readNow(42L))
        assertFalse(paths.metaTempFile(42L).exists())

        // Force replacement to fail by occupying `.meta.json` with a non-empty directory.
        val failMeta = meta.copy(galleryId = 99L)
        val blockingDir = paths.metaFile(99L).apply { mkdirs() }
        File(blockingDir, "keep").writeText("occupied")

        val result = store.write(failMeta)
        assertTrue(result.isFailure)
        assertFalse(paths.metaTempFile(99L).exists())
        assertTrue(blockingDir.isDirectory)
        assertEquals("occupied", File(blockingDir, "keep").readText())
        assertFalse(File(blockingDir.parentFile, "${paths.metaTempFile(99L).name}.bak").exists())
        assertNull(store.read(99L))
    }

    @Test
    fun `read returns null for missing or corrupted metadata`() = runTest {
        val root = tmp.newFolder("corrupt")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns root
            every { filesDir } returns root
        }
        val paths = DownloadPaths(context)
        val store = DownloadMetaStore(paths, json)

        assertNull(store.read(77L))

        val dir = paths.galleryDir(77L).apply { mkdirs() }
        File(dir, ".meta.json").writeText("{not valid json")
        assertNull(store.read(77L))
    }

    @Test
    fun `read recovers backup metadata when primary file is missing`() = runTest {
        val root = tmp.newFolder("recover-bak")
        val context = mockk<Context>(relaxed = true) {
            every { getExternalFilesDir(null) } returns root
            every { filesDir } returns root
        }
        val paths = DownloadPaths(context)
        val store = DownloadMetaStore(paths, json)

        val meta = DownloadMeta(
            galleryId = 55L,
            mediaId = "5555",
            title = DownloadTitle(english = "Recovered", pretty = "Recovered"),
            pageCount = 4,
            downloadedPages = 4,
            totalBytes = 1024L,
            completedAtEpochSeconds = 1_700_000_000L,
        )
        val dir = paths.galleryDir(55L).apply { mkdirs() }
        val backup = File(dir, "${paths.metaTempFile(55L).name}.bak")
        backup.writeText(json.encodeToString(meta))

        assertEquals(meta, store.read(55L))
        assertTrue(paths.metaFile(55L).isFile)
        assertFalse(backup.exists())
    }
}
