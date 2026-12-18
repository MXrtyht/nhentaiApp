package com.example.nhentai.ui.feature.imagesearch

import androidx.lifecycle.SavedStateHandle
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.ImageSearchMatch
import com.example.nhentai.domain.repository.ImageSearchRepository
import com.example.nhentai.testutil.MainDispatcherRule
import com.example.nhentai.ui.navigation.Destination
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class ImageSearchViewModelTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeImageSearchRepository : ImageSearchRepository {
        var result: Result<List<ImageSearchMatch>> = Result.success(emptyList())
        val receivedPayloads = mutableListOf<ByteArray>()

        override suspend fun searchByImage(
            imageBytes: ByteArray,
            fileName: String,
            mimeType: String,
        ): Result<List<ImageSearchMatch>> {
            receivedPayloads += imageBytes
            return result
        }
    }

    private fun sampleMatch(id: Long, similarity: Float): ImageSearchMatch = ImageSearchMatch(
        gallery = Gallery(
            id = id,
            title = "Gallery #$id",
            japaneseTitle = null,
            thumbnailUrl = "https://example.invalid/galleries/$id/thumb.jpg",
            thumbnailWidth = 250,
            thumbnailHeight = 353,
            pageCount = 24,
            favoriteCount = 100,
            tagIds = emptyList(),
            isBlacklisted = false,
        ),
        similarity = similarity,
        similarityText = String.format(java.util.Locale.US, "%.1f%%", similarity),
    )

    private fun savedStateForUri(uri: String): SavedStateHandle {
        val route = Destination.ImageSearch.createRoute(uri)
        val encoded = route.substringAfter("image-search/")
        return SavedStateHandle(mapOf(Destination.ImageSearch.ARG_IMAGE_URI to encoded))
    }

    @Test
    fun `initial search decodes base64url URI and emits matches`() =
        runTest(dispatcherRule.testDispatcher) {
            val uri = "content://media/picker/0/com.android.providers.media.photopicker/media/42?size=large"
            val payload = byteArrayOf(1, 2, 3, 4)
            val repo = FakeImageSearchRepository().apply {
                result = Result.success(listOf(sampleMatch(177013L, 94.6f)))
            }

            val viewModel = ImageSearchViewModel(
                imageSearchRepository = repo,
                savedStateHandle = savedStateForUri(uri),
                ioDispatcher = dispatcherRule.testDispatcher,
                imageReader = { requestedUri ->
                    assertEquals(uri, requestedUri)
                    Result.success(payload)
                },
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertEquals(uri, state.imageUri)
            assertFalse(state.isLoading)
            assertTrue(state.hasSearched)
            assertNull(state.error)
            assertEquals(1, state.matches.size)
            assertEquals(177013L, state.matches.first().gallery.id)
            assertEquals("94.6%", state.matches.first().similarityText)
            assertEquals(1, repo.receivedPayloads.size)
            assertTrue(payload.contentEquals(repo.receivedPayloads.first()))
        }

    @Test
    fun `empty match list sets showEmptyResults`() =
        runTest(dispatcherRule.testDispatcher) {
            val repo = FakeImageSearchRepository().apply {
                result = Result.success(emptyList())
            }
            val viewModel = ImageSearchViewModel(
                imageSearchRepository = repo,
                savedStateHandle = savedStateForUri("content://media/external/images/media/9"),
                ioDispatcher = dispatcherRule.testDispatcher,
                imageReader = { Result.success(byteArrayOf(9, 8, 7)) },
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertNull(state.error)
            assertTrue(state.showEmptyResults)
        }

    @Test
    fun `unreadable image URI exposes BadRequest error without calling repository`() =
        runTest(dispatcherRule.testDispatcher) {
            val repo = FakeImageSearchRepository()
            val viewModel = ImageSearchViewModel(
                imageSearchRepository = repo,
                savedStateHandle = savedStateForUri("content://media/external/images/media/missing"),
                ioDispatcher = dispatcherRule.testDispatcher,
                imageReader = { Result.failure(IOException("File not found")) },
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertTrue(state.hasSearched)
            assertTrue(state.error is ApiException.BadRequest)
            assertTrue(state.isImageReadError)
            assertTrue(repo.receivedPayloads.isEmpty())
        }

    @Test
    fun `retry re-runs search after repository failure and searchNewImage updates URI`() =
        runTest(dispatcherRule.testDispatcher) {
            val repo = FakeImageSearchRepository().apply {
                result = Result.failure(ApiException.RateLimited(retryAfterSeconds = 30L))
            }
            val viewModel = ImageSearchViewModel(
                imageSearchRepository = repo,
                savedStateHandle = savedStateForUri("content://media/external/images/media/1"),
                ioDispatcher = dispatcherRule.testDispatcher,
                imageReader = { Result.success(byteArrayOf(1)) },
            )
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.error is ApiException.RateLimited)
            assertFalse(viewModel.uiState.value.isImageReadError)

            repo.result = Result.success(listOf(sampleMatch(12345L, 88.2f)))
            viewModel.retry()
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.error)
            assertEquals(12345L, viewModel.uiState.value.matches.single().gallery.id)

            val secondUri = "content://media/external/images/media/2"
            repo.result = Result.success(listOf(sampleMatch(67890L, 91.0f)))
            viewModel.searchNewImage(secondUri)
            advanceUntilIdle()

            assertEquals(secondUri, viewModel.uiState.value.imageUri)
            assertEquals(67890L, viewModel.uiState.value.matches.single().gallery.id)
        }

    @Test
    fun `calculateInSampleSize picks power-of-two downsampling factor for large images`() {
        assertEquals(1, ImageSearchViewModel.calculateInSampleSize(1200, 1600, 1600))
        assertEquals(1, ImageSearchViewModel.calculateInSampleSize(3200, 2400, 1600))
        assertEquals(2, ImageSearchViewModel.calculateInSampleSize(4000, 3000, 1600))
        assertEquals(4, ImageSearchViewModel.calculateInSampleSize(8000, 6000, 1600))
    }

    @Test
    fun `blank route argument immediately reports error state`() =
        runTest(dispatcherRule.testDispatcher) {
            val repo = FakeImageSearchRepository()
            val viewModel = ImageSearchViewModel(
                imageSearchRepository = repo,
                savedStateHandle = SavedStateHandle(),
                ioDispatcher = dispatcherRule.testDispatcher,
                imageReader = { Result.success(byteArrayOf(1)) },
            )
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertFalse(state.isLoading)
            assertNotNull(state.error)
            assertTrue(state.isImageReadError)
            assertTrue(repo.receivedPayloads.isEmpty())
        }

    @Test
    fun `copyBoundedToFile streams exact bytes and deletes partial file on error or cancel`() {
        val dir = tempFolder.newFolder("stream")
        val okTarget = File(dir, "ok.part")
        val payload = ByteArray(DEFAULT_BUFFER_SIZE * 2 + 123) { (it % 251).toByte() }
        val written = ImageSearchViewModel.copyBoundedToFile(
            stream = ByteArrayInputStream(payload),
            targetFile = okTarget,
            maxBytes = payload.size,
        )
        assertEquals(payload.size.toLong(), written)
        assertArrayEquals(payload, okTarget.readBytes())

        val emptyTarget = File(dir, "empty.part")
        assertThrows(IOException::class.java) {
            ImageSearchViewModel.copyBoundedToFile(
                stream = ByteArrayInputStream(ByteArray(0)),
                targetFile = emptyTarget,
                maxBytes = 1024,
            )
        }
        assertFalse(emptyTarget.exists())

        val bigTarget = File(dir, "big.part")
        assertThrows(IOException::class.java) {
            ImageSearchViewModel.copyBoundedToFile(
                stream = ByteArrayInputStream(payload),
                targetFile = bigTarget,
                maxBytes = payload.size - 1,
            )
        }
        assertFalse(bigTarget.exists())

        val cancelledTarget = File(dir, "cancelled.part")
        var chunks = 0
        assertThrows(CancellationException::class.java) {
            ImageSearchViewModel.copyBoundedToFile(
                stream = ByteArrayInputStream(payload),
                targetFile = cancelledTarget,
                maxBytes = payload.size,
                onChunk = {
                    if (++chunks == 2) throw CancellationException("cancelled")
                },
            )
        }
        assertFalse(cancelledTarget.exists())
    }

    @Test
    fun `writeFileAtomically replaces target cleanly without leftover temp files`() {
        val dir = tempFolder.newFolder("atomic")
        val target = File(dir, "entry.jpg")
        val first = "first-payload".toByteArray()
        val second = "second-payload-longer".toByteArray()

        ImageSearchViewModel.writeFileAtomically(target, first)
        assertArrayEquals(first, target.readBytes())
        assertEquals(listOf("entry.jpg"), dir.listFiles()!!.map { it.name })

        ImageSearchViewModel.writeFileAtomically(target, second)
        assertArrayEquals(second, target.readBytes())
        assertEquals(listOf("entry.jpg"), dir.listFiles()!!.map { it.name })
    }

    @Test
    fun `findCachedFile prefers jpg and falls back to raw suffix`() {
        val dir = tempFolder.newFolder("cache")
        val key = "abc123"
        assertNull(ImageSearchViewModel.findCachedFile(dir, key))

        val raw = File(dir, "$key.raw").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertEquals(raw, ImageSearchViewModel.findCachedFile(dir, key))

        val emptyJpg = File(dir, "$key.jpg").apply { writeBytes(ByteArray(0)) }
        assertEquals(raw, ImageSearchViewModel.findCachedFile(dir, key))

        emptyJpg.writeBytes(byteArrayOf(4, 5))
        assertEquals(emptyJpg, ImageSearchViewModel.findCachedFile(dir, key))
    }
}
