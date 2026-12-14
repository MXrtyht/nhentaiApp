package com.example.nhentai.ui.feature.search

import androidx.lifecycle.SavedStateHandle
import com.example.nhentai.data.preferences.FeedFilterPreferences
import com.example.nhentai.data.preferences.ReaderPreferences
import com.example.nhentai.data.preferences.ReaderSettings
import com.example.nhentai.data.remote.DownloadFormat
import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.PageCondition
import com.example.nhentai.domain.model.PageOperator
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.GallerySortOrder
import com.example.nhentai.testutil.MainDispatcherRule
import com.example.nhentai.testutil.testGallery
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Verifies [SearchViewModel.removeTerm] state transitions and transient emissions.
 *
 * # Why this exists
 *
 * Removing a query capsule updates `_uiState` synchronously before `load()` issues
 * the replacement request. When the search filter panel is active, updating
 * `activeQuery` to the bare typed query first and composing the filter inside
 * `load()` later produced a transient emission where `activeQuery` dropped the
 * panel's conditions. These tests record every emission during `removeTerm` to
 * ensure `activeQuery` is composed atomically from the very first state update.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelRemoveTermTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    private class RecordingSearchRepository : GalleryRepository {

        data class SearchCall(
            val query: String,
            val sort: GallerySortOrder,
            val page: Int,
        )

        val searchCalls = mutableListOf<SearchCall>()

        override suspend fun search(
            query: String,
            sort: GallerySortOrder,
            page: Int,
        ): Result<Paged<Gallery>> {
            searchCalls += SearchCall(query = query, sort = sort, page = page)
            return Result.success(
                Paged(
                    items = listOf(testGallery(page.toLong())),
                    page = page,
                    totalPages = 2,
                    total = 2,
                ),
            )
        }

        private fun notStubbed(): Nothing = throw NotImplementedError("not stubbed")

        override suspend fun getLatestGalleries(
            page: Int,
            sort: GallerySortOrder,
            perPage: Int,
        ): Result<Paged<Gallery>> = notStubbed()

        override suspend fun getPopularGalleries(): Result<List<Gallery>> = notStubbed()

        override suspend fun getGalleriesByTag(
            tagId: Long,
            page: Int,
            sort: GallerySortOrder,
            perPage: Int,
        ): Result<Paged<Gallery>> = notStubbed()

        override suspend fun getGalleryDetail(galleryId: Long): Result<GalleryDetail> = notStubbed()
        override suspend fun getRelatedGalleries(galleryId: Long): Result<List<Gallery>> = notStubbed()
        override suspend fun getRandomGalleryId(): Result<String> = notStubbed()
        override suspend fun resolveTags(tagIds: Collection<Long>): Result<Map<Long, Tag>> = notStubbed()
        override suspend fun getTagsByType(
            kind: TagKind,
            page: Int,
            perPage: Int,
        ): Result<Paged<Tag>> = notStubbed()

        override suspend fun suggestTags(
            query: String,
            type: TagKind?,
            limit: Int,
        ): Result<List<Tag>> = notStubbed()

        override suspend fun getFavorites(query: String?, page: Int): Result<Paged<Gallery>> =
            notStubbed()

        override suspend fun isFavorited(galleryId: Long): Result<Boolean> = notStubbed()
        override suspend fun setFavorite(galleryId: Long, favorite: Boolean): Result<Boolean> =
            notStubbed()

        override suspend fun getDownloadUrl(
            galleryId: Long,
            format: DownloadFormat,
        ): Result<String> = notStubbed()
    }

    private fun createViewModel(
        repository: RecordingSearchRepository,
        showSearchFilter: Boolean = true,
        storedFilter: FeedFilter = FeedFilter(),
    ): SearchViewModel {
        val settingsFlow = MutableStateFlow(ReaderSettings(showSearchFilter = showSearchFilter))
        val filterFlow = MutableStateFlow(storedFilter)

        val readerPreferences = mockk<ReaderPreferences>().apply {
            every { settings } returns settingsFlow
        }
        val filterPreferences = mockk<FeedFilterPreferences>().apply {
            coEvery { current() } returns storedFilter
            every { filter } returns filterFlow
        }

        return SearchViewModel(
            galleryRepository = repository,
            readerPreferences = readerPreferences,
            filterPreferences = filterPreferences,
            savedStateHandle = SavedStateHandle(),
        )
    }

    private fun TestScope.collectUiStates(viewModel: SearchViewModel): MutableList<SearchUiState> {
        val states = mutableListOf<SearchUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.uiState.collect { states += it }
        }
        return states
    }

    private val activeFilter = FeedFilter(
        languageTagId = 29963L,
        languageValue = "chinese",
        languageLabel = "Chinese",
        pages = PageCondition(operator = PageOperator.GreaterThan, value = 20),
        sort = GallerySortOrder.POPULAR_WEEK,
    )

    @Test
    fun `removing a term with active filter never emits a transient unfiltered activeQuery`() = runTest {
        val repository = RecordingSearchRepository()
        val viewModel = createViewModel(
            repository = repository,
            showSearchFilter = true,
            storedFilter = activeFilter,
        )
        advanceUntilIdle()

        viewModel.onQueryChange("cat dog")
        viewModel.submit()
        advanceUntilIdle()

        val submitCountBefore = viewModel.uiState.value.submitCount
        val emissions = collectUiStates(viewModel)
        emissions.clear()

        viewModel.removeTerm("cat")
        advanceUntilIdle()

        assertTrue("expected multiple state emissions during removeTerm + load", emissions.size >= 2)
        assertTrue(
            "expected every emission to keep filter terms in activeQuery, got ${emissions.map { it.activeQuery }}",
            emissions.all { it.activeQuery == "cat language:chinese pages:>20" },
        )
        assertTrue(
            "expected every emission to track activeTypedQuery == \"cat\"",
            emissions.all { it.activeTypedQuery == "cat" && it.query == "cat" },
        )
        assertEquals(submitCountBefore, viewModel.uiState.value.submitCount)

        val lastCall = repository.searchCalls.last()
        assertEquals("cat language:chinese pages:>20", lastCall.query)
        assertEquals(GallerySortOrder.POPULAR_WEEK, lastCall.sort)
        assertEquals(1, lastCall.page)
    }

    @Test
    fun `removing a term when showSearchFilter is disabled keeps activeQuery equal to typed query`() = runTest {
        val repository = RecordingSearchRepository()
        val viewModel = createViewModel(
            repository = repository,
            showSearchFilter = false,
            storedFilter = activeFilter,
        )
        advanceUntilIdle()

        viewModel.onQueryChange("cat dog")
        viewModel.submit()
        advanceUntilIdle()

        val emissions = collectUiStates(viewModel)
        emissions.clear()

        viewModel.removeTerm("cat")
        advanceUntilIdle()

        assertTrue(emissions.isNotEmpty())
        assertTrue(
            "hidden filter must not leak into any activeQuery emission",
            emissions.all { it.activeQuery == "cat" && it.activeTypedQuery == "cat" },
        )
        val lastCall = repository.searchCalls.last()
        assertEquals("cat", lastCall.query)
        assertEquals(GallerySortOrder.DATE, lastCall.sort)
    }

    @Test
    fun `removing a term when remaining typed field overrides filter avoids duplicate filter terms`() = runTest {
        val repository = RecordingSearchRepository()
        val languageOnlyFilter = FeedFilter(
            languageTagId = 29963L,
            languageValue = "chinese",
            languageLabel = "Chinese",
        )
        val viewModel = createViewModel(
            repository = repository,
            showSearchFilter = true,
            storedFilter = languageOnlyFilter,
        )
        advanceUntilIdle()

        viewModel.onQueryChange("language:english dog")
        viewModel.submit()
        advanceUntilIdle()

        val emissions = collectUiStates(viewModel)
        emissions.clear()

        viewModel.removeTerm("language:english")
        advanceUntilIdle()

        assertTrue(emissions.isNotEmpty())
        assertTrue(
            "typed language field should override panel language across all emissions",
            emissions.all { it.activeQuery == "language:english" && it.activeTypedQuery == "language:english" },
        )
        assertEquals("language:english", repository.searchCalls.last().query)
    }

    @Test
    fun `removing the last term clears activeQuery and resets to syntax hints even when filter is active`() = runTest {
        val repository = RecordingSearchRepository()
        val viewModel = createViewModel(
            repository = repository,
            showSearchFilter = true,
            storedFilter = activeFilter,
        )
        advanceUntilIdle()

        viewModel.onQueryChange("cat")
        viewModel.submit()
        advanceUntilIdle()

        val callsBefore = repository.searchCalls.size
        val emissions = collectUiStates(viewModel)
        emissions.clear()

        viewModel.removeTerm("   ")
        advanceUntilIdle()

        assertTrue(emissions.isNotEmpty())
        assertTrue(
            "clearing the last term must keep activeQuery blank across all emissions",
            emissions.all { it.activeQuery.isEmpty() && it.activeTypedQuery.isEmpty() },
        )
        val finalState = viewModel.uiState.value
        assertFalse(finalState.hasSearched)
        assertFalse(finalState.isLoading)
        assertTrue(finalState.galleries.isEmpty())
        assertTrue(finalState.isEmptyQuery)
        assertEquals(callsBefore, repository.searchCalls.size)
    }

    @Test
    fun `removing a term that leaves an invalid query resets search state without issuing a request`() = runTest {
        val repository = RecordingSearchRepository()
        val viewModel = createViewModel(
            repository = repository,
            showSearchFilter = true,
            storedFilter = activeFilter,
        )
        advanceUntilIdle()

        viewModel.onQueryChange("cat")
        viewModel.submit()
        advanceUntilIdle()

        val callsBefore = repository.searchCalls.size
        val emissions = collectUiStates(viewModel)
        emissions.clear()

        viewModel.removeTerm("pages:abc")
        advanceUntilIdle()

        assertTrue(emissions.isNotEmpty())
        assertTrue(
            "invalid remaining query must not be composed with filter terms",
            emissions.all { it.activeQuery == "pages:abc" && it.activeTypedQuery == "pages:abc" },
        )
        val finalState = viewModel.uiState.value
        assertTrue(finalState.hasSyntaxError)
        assertFalse(finalState.hasSearched)
        assertFalse(finalState.isLoading)
        assertTrue(finalState.galleries.isEmpty())
        assertEquals(callsBefore, repository.searchCalls.size)
    }
}
