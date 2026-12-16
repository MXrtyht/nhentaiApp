package com.example.nhentai.ui.feature.search

import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.search.SuggestionQuery
import com.example.nhentai.testutil.MainDispatcherRule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The suggestion panel's request discipline.
 *
 * Three things this pins, all of which the endpoint's 30-a-minute budget depends on:
 * a pause is waited out rather than requested per keystroke, an unchanged prefix is
 * answered from the cache, and an unroutable fragment clears the panel instead of
 * asking for it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchSuggestionsTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    /** Answers `suggestTags` from a fixed table and records every call. */
    private class RecordingRepository : GalleryRepository {

        val requests = mutableListOf<Pair<String, TagKind?>>()
        var result: Result<List<Tag>> = Result.success(emptyList())

        override suspend fun suggestTags(
            query: String,
            type: TagKind?,
            limit: Int,
        ): Result<List<Tag>> {
            requests += query to type
            return result
        }

        private fun notStubbed(): Nothing = throw NotImplementedError("not stubbed")

        override suspend fun getLatestGalleries(
            page: Int,
            sort: com.example.nhentai.domain.repository.GallerySortOrder,
            perPage: Int,
        ) = notStubbed()

        override suspend fun getGalleryDetail(galleryId: Long) = notStubbed()
        override suspend fun search(
            query: String,
            sort: com.example.nhentai.domain.repository.GallerySortOrder,
            page: Int,
        ) = notStubbed()

        override suspend fun getFavorites(query: String?, page: Int) = notStubbed()
        override suspend fun isFavorited(galleryId: Long) = notStubbed()
        override suspend fun setFavorite(galleryId: Long, favorite: Boolean) = notStubbed()
    }

    private fun tag(name: String) =
        Tag(1L, TagKind.TAG, name, name, 10, description = null)

    private fun prefix(query: String, type: TagKind? = null) =
        SuggestionQuery.TagPrefix(type = type, query = query)

    @Test
    fun `a burst of keystrokes costs one request`() = runTest {
        val repository = RecordingRepository()
        val viewModel = SearchSuggestionsViewModel(repository)
        repository.result = Result.success(listOf(tag("footjob")))

        // Types "f", "fo", "foo", "foot" inside the debounce window.
        viewModel.onPrefixChanged(prefix("fo"))
        advanceTimeBy(100)
        viewModel.onPrefixChanged(prefix("foo"))
        advanceTimeBy(100)
        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()

        assertEquals(listOf("foot" to null), repository.requests)
    }

    @Test
    fun `an unchanged prefix is answered from the cache`() = runTest {
        val repository = RecordingRepository()
        val viewModel = SearchSuggestionsViewModel(repository)
        repository.result = Result.success(listOf(tag("footjob")))

        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()
        assertEquals(1, repository.requests.size)

        // Backspace and retype the same word: nothing is spent.
        viewModel.onPrefixChanged(prefix("foo"))
        advanceUntilIdle()
        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()

        assertEquals(2, repository.requests.size)
        assertEquals(1, viewModel.uiState.value.items.size)
    }

    @Test
    fun `an unroutable fragment clears the list without asking`() = runTest {
        val repository = RecordingRepository()
        val viewModel = SearchSuggestionsViewModel(repository)
        repository.result = Result.success(listOf(tag("footjob")))

        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.items.isNotEmpty())

        // `pages:12` is not a tag field.
        viewModel.onPrefixChanged(null)
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.items.isEmpty())
        assertEquals(1, repository.requests.size)
    }

    @Test
    fun `the type reaches the request`() = runTest {
        val repository = RecordingRepository()
        val viewModel = SearchSuggestionsViewModel(repository)

        viewModel.onPrefixChanged(prefix("foo", type = TagKind.ARTIST))
        advanceUntilIdle()

        assertEquals(listOf("foo" to TagKind.ARTIST), repository.requests)
    }

    @Test
    fun `a failure leaves an empty panel and no effect`() = runTest {
        val repository = RecordingRepository()
        repository.result = Result.failure(java.io.IOException("offline"))
        val viewModel = SearchSuggestionsViewModel(repository)

        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.items.isEmpty())
    }

    @Test
    fun `a failure is not cached as an empty answer`() = runTest {
        val repository = RecordingRepository()
        repository.result = Result.failure(java.io.IOException("offline"))
        val viewModel = SearchSuggestionsViewModel(repository)

        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()

        // The network comes back; the same prefix is asked again rather than being
        // served the failure.
        repository.result = Result.success(listOf(tag("footjob")))
        viewModel.onPrefixChanged(prefix("foo"))
        advanceUntilIdle()
        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()

        assertTrue(
            "a cached failure would leave the panel empty forever",
            viewModel.uiState.value.items.isNotEmpty(),
        )
    }

    @Test
    fun `clear drops the list`() = runTest {
        val repository = RecordingRepository()
        repository.result = Result.success(listOf(tag("footjob")))
        val viewModel = SearchSuggestionsViewModel(repository)

        viewModel.onPrefixChanged(prefix("foot"))
        advanceUntilIdle()
        viewModel.clear()

        assertTrue(viewModel.uiState.value.items.isEmpty())
    }
}
