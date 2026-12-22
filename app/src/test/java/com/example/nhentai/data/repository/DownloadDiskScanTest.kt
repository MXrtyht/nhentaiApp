package com.example.nhentai.data.repository

import android.content.Context
import com.example.nhentai.data.download.DownloadEvents
import com.example.nhentai.data.download.galleryBytes
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.local.download.totalDownloadedBytesBlocking
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.data.preferences.StoragePreferences
import com.example.nhentai.data.storage.StorageQuota
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadDiskScanTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var paths: DownloadPaths
    private lateinit var metaStore: DownloadMetaStore
    private lateinit var repository: DownloadRepositoryImpl

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Before
    fun setUp() {
        val externalRoot = tempFolder.newFolder("external")
        val context = mockk<Context> {
            every { getExternalFilesDir(null) } returns externalRoot
        }
        paths = DownloadPaths(context)
        metaStore = DownloadMetaStore(paths, json)
        repository = DownloadRepositoryImpl(
            context = context,
            paths = paths,
            metaStore = metaStore,
            images = mockk(relaxed = true),
            reachability = mockk(relaxed = true),
            readingProgress = mockk<ReadingProgressStore>(relaxed = true),
            storagePreferences = mockk<StoragePreferences>(relaxed = true),
            storageQuota = mockk<StorageQuota>(relaxed = true),
            events = DownloadEvents(),
        )
    }

    private fun writePage(galleryId: Long, fileName: String, sizeBytes: Int): File {
        val dir = paths.galleryDir(galleryId).apply { mkdirs() }
        return File(dir, fileName).apply {
            writeBytes(ByteArray(sizeBytes) { 0x2A })
        }
    }

    @Test
    fun `diskUsageSummary computes total bytes and valid gallery count in single pass`() = runTest {
        // Gallery 101: valid gallery with 2 pages + .meta.json + transient .tmp & .part files
        val p1 = writePage(101L, "001.webp", 100)
        val p2 = writePage(101L, "002.webp", 250)
        metaStore.write(
            DownloadMeta(
                galleryId = 101L,
                mediaId = "m101",
                title = DownloadTitle(english = "G101", pretty = "G101"),
                pageCount = 2,
                downloadedPages = 2,
                totalBytes = 350L,
                completedAtEpochSeconds = 1_700_000_000L,
            ),
        )
        val metaLen = paths.metaFile(101L).length()
        writePage(101L, ".meta.json.tmp", 999) // transient metadata write, must be excluded
        writePage(101L, "003.webp.part", 888) // transient partial page, must be excluded

        // Gallery 102: orphaned gallery (no .meta.json) with 1 valid page
        writePage(102L, "003.jpg", 400)

        // Gallery 103: empty/zero-byte page only -> should NOT increment galleryCount
        writePage(103L, "001.webp", 0)

        // Gallery 104: only transient .part files -> excluded from both bytes and galleryCount
        writePage(104L, "001.webp.part", 777)
        writePage(104L, "002.part", 666)

        // Non-numeric folder -> ignored for galleryCount, bytes still accounted if non-transient
        val strayDir = File(paths.root, "not_a_gallery").apply { mkdirs() }
        File(strayDir, "note.txt").writeBytes(ByteArray(50))
        File(strayDir, "note.txt.part").writeBytes(ByteArray(123))

        val (totalBytes, galleryCount) = repository.diskUsageSummary()

        val expectedGallery101Bytes = p1.length() + p2.length() + metaLen
        val expectedBytes = expectedGallery101Bytes + 400L + 50L
        assertEquals(expectedGallery101Bytes, paths.galleryBytes(101L))
        assertEquals(0L, paths.galleryBytes(104L))
        assertEquals(expectedBytes, totalBytes)
        assertEquals(expectedBytes, repository.totalBytes())
        assertEquals(expectedBytes, paths.totalDownloadedBytesBlocking())
        assertEquals(2, galleryCount)
        assertEquals(2, repository.downloadedGalleriesCount())
    }

    @Test
    fun `downloadedGalleries single-pass snapshot picks lowest non-empty page as cover and sums orphan bytes`() =
        runTest {
            // Gallery 201: page 001 is 0 bytes (corrupted), page 002 is valid -> cover must be 002.webp
            writePage(201L, "001.webp", 0)
            val cover201 = writePage(201L, "002.webp", 120)
            writePage(201L, "005.png", 180)
            writePage(201L, "006.webp.part", 512) // partial page must not count toward bytes or pages

            // Gallery 202: only .part file on disk -> not listed as a downloaded gallery
            writePage(202L, "001.webp.part", 1024)

            val galleries = repository.downloadedGalleries().first()

            assertEquals(1, galleries.size)
            val orphan = galleries.single()
            assertEquals(201L, orphan.galleryId)
            assertEquals(2, orphan.downloadedPages)
            assertEquals(300L, orphan.totalBytes)
            assertEquals(cover201.absolutePath, orphan.coverFile?.absolutePath)
        }

    @Test
    fun `diskUsageSummary returns zeroes when root directory does not exist`() = runTest {
        val (totalBytes, galleryCount) = repository.diskUsageSummary()

        assertEquals(0L, totalBytes)
        assertEquals(0, galleryCount)
        assertNull(paths.root.listFiles())
    }

    @Test
    fun `downloadedGalleries trusts completed metadata counts and picks lowest page file as cover`() = runTest {
        val cover = writePage(301L, "002.webp", 10)
        writePage(301L, "010.png", 20)
        metaStore.write(
            DownloadMeta(
                galleryId = 301L,
                mediaId = "m301",
                title = DownloadTitle(english = "Complete", pretty = "Complete"),
                pageCount = 12,
                downloadedPages = 12,
                totalBytes = 9999L,
                completedAtEpochSeconds = 1_700_000_000L,
            ),
        )

        val galleries = repository.downloadedGalleries().first()

        assertEquals(1, galleries.size)
        val g = galleries.single()
        assertEquals(301L, g.galleryId)
        assertEquals(12, g.downloadedPages)
        assertEquals(9999L, g.totalBytes)
        assertEquals(cover.absolutePath, g.coverFile?.absolutePath)
    }
}
