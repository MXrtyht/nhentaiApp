package com.example.nhentai.ui.feature.reader

import android.graphics.BitmapFactory
import androidx.lifecycle.SavedStateHandle
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPageSize
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.data.preferences.ReadingProgress
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.testutil.FailingGalleryRepository
import com.example.nhentai.testutil.MainDispatcherRule
import com.example.nhentai.testutil.testPage
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var downloadPaths: DownloadPaths
    private lateinit var downloadMetaStore: DownloadMetaStore
    private lateinit var readingProgress: ReadingProgressStore
    private lateinit var preferences: ReaderPreferences

    @Before
    fun setUp() {
        mockkStatic(BitmapFactory::class)
        mockkStatic(Dispatchers::class)
        every { Dispatchers.IO } returns dispatcherRule.testDispatcher

        downloadPaths = mockk()
        downloadMetaStore = mockk {
            coEvery { read(any()) } returns null
        }
        readingProgress = mockk(relaxed = true) {
            coEvery { progressFor(any()) } returns null
        }
        preferences = mockk {
            every { settings } returns flowOf(ReaderSettings())
        }
    }

    @After
    fun tearDown() {
        unmockkStatic(BitmapFactory::class)
        unmockkStatic(Dispatchers::class)
    }

    private fun createViewModel(
        isOffline: Boolean = true,
        galleryId: Long = GALLERY_ID,
        requestedPage: Int? = null,
        galleryRepository: GalleryRepository = FailingGalleryRepository(),
    ): ReaderViewModel {
        val args = buildMap<String, Any> {
            put(ReaderViewModel.ARG_GALLERY_ID, galleryId)
            put(ReaderViewModel.ARG_OFFLINE, isOffline)
            if (requestedPage != null) {
                put(ReaderViewModel.ARG_PAGE, requestedPage)
            }
        }
        return ReaderViewModel(
            galleryRepository = galleryRepository,
            downloadPaths = downloadPaths,
            downloadMetaStore = downloadMetaStore,
            readingProgress = readingProgress,
            preferences = preferences,
            savedStateHandle = SavedStateHandle(args),
        )
    }

    private fun nonEmptyPageFile(name: String): File =
        tempFolder.newFile(name).apply { writeBytes(byteArrayOf(0x01, 0x02, 0x03)) }

    @Test
    fun `saved bounds skip header reads and stay aligned across missing pages`() = runTest {
        val file = nonEmptyPageFile("sample.webp")
        val numbers = (1..1000).filterNot { it == 2 }
        every { downloadPaths.existingPages(GALLERY_ID) } returns numbers.associateWith { file }
        coEvery { downloadMetaStore.read(GALLERY_ID) } returns DownloadMeta(
            schemaVersion = 2,
            galleryId = GALLERY_ID,
            mediaId = "987654",
            title = DownloadTitle(english = "Sample", pretty = "Sample"),
            pageCount = 1000,
            downloadedPages = numbers.size,
            totalBytes = 1024L,
            completedAtEpochSeconds = 0L,
            pageSizes = (1..1000).associateWith { DownloadPageSize(1000 + it, 1500) },
        )

        val vm = createViewModel(isOffline = true)
        advanceUntilIdle()

        verify(exactly = 0) { BitmapFactory.decodeFile(any(), any()) }
        val pages = vm.uiState.value.pages
        assertEquals(999, pages.size)
        assertEquals(ReaderPage(3, file, 1003, 1500), pages[1])
        assertEquals(2000, pages.last().width)
    }

    @Test
    fun `only missing and invalid dimensions in the opening window need headers`() = runTest {
        val files = (1..3).associateWith { nonEmptyPageFile("$it.webp") }
        every { downloadPaths.existingPages(GALLERY_ID) } returns files
        coEvery { downloadMetaStore.read(GALLERY_ID) } returns DownloadMeta(
            schemaVersion = 2,
            galleryId = GALLERY_ID,
            mediaId = "42",
            title = DownloadTitle(english = "Sample", pretty = "Sample"),
            pageCount = 3,
            downloadedPages = 3,
            totalBytes = 1024L,
            completedAtEpochSeconds = 1L,
            pageSizes = mapOf(1 to DownloadPageSize(600, 800), 2 to DownloadPageSize(0, 800)),
        )
        every { BitmapFactory.decodeFile(any(), any()) } answers {
            secondArg<BitmapFactory.Options>().apply {
                outWidth = 720
                outHeight = 960
            }
            null
        }

        val vm = createViewModel(isOffline = true)
        advanceUntilIdle()
        verify(exactly = 2) { BitmapFactory.decodeFile(any(), any()) }
        assertEquals(listOf(600, 720, 720), vm.uiState.value.pages.map { it.width })
    }

    @Test
    fun `legacy downloads only probe headers near the requested page`() = runTest {
        val files = (1..20).associateWith { nonEmptyPageFile("$it.webp") }
        every { downloadPaths.existingPages(GALLERY_ID) } returns files
        val probed = mutableListOf<String>()
        every { BitmapFactory.decodeFile(any(), any()) } answers {
            probed += firstArg<String>()
            secondArg<BitmapFactory.Options>().apply {
                outWidth = 1080
                outHeight = 1620
            }
            null
        }

        val vm = createViewModel(isOffline = true, requestedPage = 12)
        advanceUntilIdle()

        assertEquals((10..14).map { files.getValue(it).absolutePath }, probed)
        val state = vm.uiState.value
        assertEquals(11, state.currentIndex)
        assertEquals(1080, state.pages[11].width)
        assertEquals(0, state.pages.first().width)
    }

    @Test
    fun `offline mode decodes local image bounds with inJustDecodeBounds and populates ReaderPage dimensions`() =
        runTest {
            val file1 = nonEmptyPageFile("001.webp")
            val file2 = nonEmptyPageFile("002.jpg")
            val file3 = nonEmptyPageFile("003.png")

            // 故意以乱序返回，同时验证 toSortedMap() 按页码升序排列
            every { downloadPaths.existingPages(GALLERY_ID) } returns mapOf(
                2 to file2,
                1 to file1,
                3 to file3,
            )
            coEvery { downloadMetaStore.read(GALLERY_ID) } returns DownloadMeta(
                galleryId = GALLERY_ID,
                mediaId = "987654",
                title = DownloadTitle(english = "Offline Sample", pretty = "Offline Sample"),
                pageCount = 3,
                downloadedPages = 3,
                totalBytes = 1024L,
                completedAtEpochSeconds = 1_700_000_000L,
            )

            val recordedInJustDecodeBounds = mutableListOf<Boolean>()
            val decodedPaths = mutableListOf<String>()
            every { BitmapFactory.decodeFile(any(), any()) } answers {
                val path = firstArg<String>()
                val options = secondArg<BitmapFactory.Options>()
                decodedPaths += path
                recordedInJustDecodeBounds += options.inJustDecodeBounds

                when (path) {
                    file1.absolutePath -> {
                        options.outWidth = 1080
                        options.outHeight = 1520
                    }
                    file2.absolutePath -> {
                        options.outWidth = 1440
                        options.outHeight = 2048
                    }
                    file3.absolutePath -> {
                        options.outWidth = 2480
                        options.outHeight = 3508
                    }
                }
                null // inJustDecodeBounds = true 时 Android 原生返回 null，仅填充 outWidth / outHeight
            }

            val viewModel = createViewModel(isOffline = true)
            advanceUntilIdle()

            // 1. 验证每次调用 BitmapFactory.decodeFile 前均已设置 inJustDecodeBounds = true
            assertEquals(3, recordedInJustDecodeBounds.size)
            assertTrue(recordedInJustDecodeBounds.all { it })
            assertEquals(
                listOf(file1.absolutePath, file2.absolutePath, file3.absolutePath),
                decodedPaths,
            )

            // 2. 验证 ReaderPage 已填充本地 File 与解析后的宽高及高宽比
            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertFalse(state.isDownloadMissing)
            assertNull(state.error)
            assertEquals("Offline Sample", state.galleryTitle)
            assertEquals(3, state.pages.size)

            assertEquals(
                ReaderPage(number = 1, source = file1, width = 1080, height = 1520),
                state.pages[0],
            )
            assertTrue(state.pages[0].isLocal)
            assertEquals(1520f / 1080f, state.pages[0].heightToWidthRatio, 0.0001f)

            assertEquals(
                ReaderPage(number = 2, source = file2, width = 1440, height = 2048),
                state.pages[1],
            )
            assertEquals(
                ReaderPage(number = 3, source = file3, width = 2480, height = 3508),
                state.pages[2],
            )
        }

    @Test
    fun `offline mode clamps negative bounds to zero when BitmapFactory fails to decode file`() =
        runTest {
            val corruptFile = nonEmptyPageFile("001.webp")
            every { downloadPaths.existingPages(GALLERY_ID) } returns mapOf(1 to corruptFile)

            every { BitmapFactory.decodeFile(corruptFile.absolutePath, any()) } answers {
                val options = secondArg<BitmapFactory.Options>()
                assertTrue(options.inJustDecodeBounds)
                options.outWidth = -1
                options.outHeight = -1
                null
            }

            val viewModel = createViewModel(isOffline = true)
            advanceUntilIdle()

            val page = viewModel.uiState.value.pages.single()
            assertEquals(0, page.width)
            assertEquals(0, page.height)
            assertEquals(1.4f, page.heightToWidthRatio, 0.0001f)
        }

    @Test
    fun `offline mode ignores zero-byte files and marks download missing when no valid pages exist`() =
        runTest {
            val emptyFile = tempFolder.newFile("001.webp") // 0 bytes
            every { downloadPaths.existingPages(GALLERY_ID) } returns mapOf(1 to emptyFile)

            val viewModel = createViewModel(isOffline = true)
            advanceUntilIdle()

            verify(exactly = 0) { BitmapFactory.decodeFile(any(), any()) }
            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertTrue(state.isDownloadMissing)
            assertTrue(state.pages.isEmpty())
        }

    @Test
    fun `offline mode restores remembered reading progress index`() = runTest {
        val pagesOnDisk = (1..4).associateWith { pageNum ->
            nonEmptyPageFile("%03d.webp".format(pageNum))
        }
        every { downloadPaths.existingPages(GALLERY_ID) } returns pagesOnDisk
        coEvery { readingProgress.progressFor(GALLERY_ID) } returns ReadingProgress(
            page = 3,
            pageCount = 4,
            updatedAt = 1_700_000_000L,
        )
        every { BitmapFactory.decodeFile(any(), any()) } answers {
            val options = secondArg<BitmapFactory.Options>()
            options.outWidth = 1000
            options.outHeight = 1400
            null
        }

        val viewModel = createViewModel(isOffline = true)
        advanceUntilIdle()

        assertEquals(2, viewModel.uiState.value.currentIndex)
    }

    @Test
    fun `online mode uses remote page dimensions without invoking BitmapFactory decodeFile`() =
        runTest {
            val remotePages = listOf(
                testPage(number = 1, width = 1200, height = 1700),
                testPage(number = 2, width = 1280, height = 1800),
            )
            val galleryRepository = mockk<GalleryRepository> {
                coEvery { getGalleryDetail(GALLERY_ID) } returns Result.success(
                    GalleryDetail(
                        id = GALLERY_ID,
                        title = "Online Gallery",
                        japaneseTitle = null,
                        prettyTitle = "Online Gallery",
                        coverUrl = "https://example.invalid/cover.webp",
                        thumbnailUrl = "https://example.invalid/thumb.webp",
                        coverWidth = 350,
                        coverHeight = 500,
                        scanlator = "",
                        uploadDateEpochSeconds = 0L,
                        pageCount = 2,
                        favoriteCount = 0,
                        pages = remotePages,
                        tags = emptyList(),
                        isFavorited = null,
                        comments = null,
                        commentCount = null,
                        related = null,
                    ),
                )
            }

            val viewModel = createViewModel(
                isOffline = false,
                galleryRepository = galleryRepository,
            )
            advanceUntilIdle()

            verify(exactly = 0) { downloadPaths.existingPages(any()) }
            verify(exactly = 0) { BitmapFactory.decodeFile(any(), any()) }

            val pages = viewModel.uiState.value.pages
            assertEquals(2, pages.size)
            assertFalse(pages[0].isLocal)
            assertEquals(remotePages[0].thumbnailUrl, pages[0].thumbnailUrl)
            assertEquals(remotePages[0].imageUrl, pages[0].source)
            assertEquals(1200, pages[0].width)
            assertEquals(1700, pages[0].height)
        }

    @Test
    fun `saved thumbnail levels are applied together with the reader dim setting`() = runTest {
        every { preferences.settings } returns flowOf(
            ReaderSettings(dimEnabled = true, overviewColumns = listOf(3, 7, 12)),
        )
        every { downloadPaths.existingPages(GALLERY_ID) } returns emptyMap()
        val viewModel = createViewModel()
        advanceUntilIdle()
        assertEquals(listOf(3, 7, 12), viewModel.uiState.value.overviewColumns)
        assertTrue(viewModel.uiState.value.dimEnabled)
    }

    private companion object {
        const val GALLERY_ID = 42L
    }
}
