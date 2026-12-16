package com.example.nhentai.ui.feature.detail

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import com.example.nhentai.data.local.download.DownloadMeta
import com.example.nhentai.data.local.download.DownloadMetaStore
import com.example.nhentai.data.local.download.DownloadPaths
import com.example.nhentai.data.local.download.DownloadTitle
import com.example.nhentai.data.preferences.ReadingProgressStore
import com.example.nhentai.domain.model.AuthState
import com.example.nhentai.domain.repository.AuthRepository
import com.example.nhentai.domain.repository.DownloadRepository
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.testutil.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DetailViewModelOfflineScanTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    @Test
    fun `offline detail lists the gallery directory once and derives everything from it`() =
        runTest(dispatcherRule.testDispatcher) {
            val galleryId = 42L
            val root = tmp.newFolder("root")
            val dir = File(root, "manga/$galleryId").apply { mkdirs() }
            val page = File(dir, "001.webp").apply { writeBytes(ByteArray(10)) }
            File(dir, ".meta.json").writeText("{}")

            val context = mockk<Context>()
            every { context.getExternalFilesDir(null) } returns root
            val paths = spyk(DownloadPaths(context))

            val meta = DownloadMeta(
                galleryId = galleryId,
                mediaId = "media",
                title = DownloadTitle(english = "title", pretty = "title"),
                pageCount = 1,
                downloadedPages = 1,
                totalBytes = page.length(),
                completedAtEpochSeconds = 0,
            )
            val metaStore = mockk<DownloadMetaStore>()
            coEvery { metaStore.read(galleryId) } returns meta

            val progress = mockk<ReadingProgressStore>()
            every { progress.all } returns flowOf(emptyMap())
            coEvery { progress.progressFor(galleryId) } returns null

            val downloadRepository = mockk<DownloadRepository>()
            coEvery { downloadRepository.isDownloaded(galleryId) } returns true

            val auth = mockk<AuthRepository>()
            every { auth.authState } returns MutableStateFlow(AuthState.SignedOut)

            val viewModel = DetailViewModel(
                galleryRepository = mockk<GalleryRepository>(relaxed = true),
                authRepository = auth,
                downloadRepository = downloadRepository,
                downloadMetaStore = metaStore,
                downloadPaths = paths,
                readingProgress = progress,
                savedStateHandle = SavedStateHandle(
                    mapOf(
                        DetailViewModel.ARG_GALLERY_ID to galleryId,
                        DetailViewModel.ARG_OFFLINE to true,
                    ),
                ),
            )

            var waited = 0
            while (viewModel.uiState.value.detail == null && waited < 100) {
                advanceUntilIdle()
                Thread.sleep(5)
                waited++
            }
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertTrue("detail should have loaded", state.detail != null)
            assertEquals(1, state.detail?.pages?.size)
            assertEquals(1, state.pageFiles.size)
            assertEquals(page.name, state.coverFile?.name)
            assertTrue(state.isDownloaded)

            verify(exactly = 1) { paths.existingPages(galleryId) }
            verify(exactly = 0) { paths.coverFile(galleryId) }
            coVerify(exactly = 0) { downloadRepository.isDownloaded(galleryId) }
        }
}
