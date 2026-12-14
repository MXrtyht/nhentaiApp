package com.example.nhentai.ui.feature.home

import com.example.nhentai.data.preferences.FeedFilterPreferences
import com.example.nhentai.data.remote.DownloadFormat
import com.example.nhentai.domain.model.CdnConfig
import com.example.nhentai.domain.model.FeedFilter
import com.example.nhentai.domain.model.Gallery
import com.example.nhentai.domain.model.GalleryDetail
import com.example.nhentai.domain.model.PageCondition
import com.example.nhentai.domain.model.PageOperator
import com.example.nhentai.domain.model.Paged
import com.example.nhentai.domain.model.Tag
import com.example.nhentai.domain.model.TagKind
import com.example.nhentai.domain.model.UploadedRange
import com.example.nhentai.domain.repository.ConfigRepository
import com.example.nhentai.domain.repository.GalleryRepository
import com.example.nhentai.domain.repository.GallerySortOrder
import com.example.nhentai.testutil.MainDispatcherRule
import com.example.nhentai.testutil.testGallery
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.Runs
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * Which endpoint the feed asks, and what it sends there.
 *
 * # Why this exists
 *
 * The feed used to choose its endpoint by the *sort*: `date` called the plain
 * listing, everything else called search. The listing takes no `query`, so the
 * `date` branch silently discarded the other three funnel groups -- language pages
 * and upload age all did nothing unless the user also picked a popular order. The
 * popular orders worked, which is what made the report "only 最新 ignores the
 * filter" rather than "the funnel is broken".
 *
 * So the property pinned here is the routing rule itself: the listing is the
 * default-only route, and any set group reaches the request.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FeedEndpointRoutingTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    /** Records the calls the view model makes, and answers each with one gallery. */
    private class RecordingGalleryRepository : GalleryRepository {

        sealed interface Call {
            val page: Int

            data class Listing(override val page: Int, val perPage: Int) : Call
            data class Search(override val page: Int, val query: String, val sort: GallerySortOrder) : Call
        }

        val calls = mutableListOf<Call>()

        override suspend fun getLatestGalleries(
            page: Int,
            sort: GallerySortOrder,
            perPage: Int,
        ): Result<Paged<Gallery>> {
            calls += Call.Listing(page = page, perPage = perPage)
            return Result.success(paged(page))
        }

        override suspend fun search(
            query: String,
            sort: GallerySortOrder,
            page: Int,
        ): Result<Paged<Gallery>> {
            calls += Call.Search(page = page, query = query, sort = sort)
            return Result.success(paged(page))
        }

        private fun paged(page: Int): Paged<Gallery> = Paged(
            items = listOf(testGallery(page.toLong())),
            page = page,
            totalPages = 3,
            total = 3,
        )

        private fun notStubbed(): Nothing = throw NotImplementedError("not stubbed")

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

    private class FakeConfigRepository : ConfigRepository {
        override val cdnConfig: StateFlow<CdnConfig> = MutableStateFlow(CdnConfig.Fallback)
        override suspend fun refresh(): Result<CdnConfig> = Result.success(CdnConfig.Fallback)
    }

    /** Builds a view model whose stored filter is [stored]. */
    private fun viewModel(
        repository: RecordingGalleryRepository,
        stored: FeedFilter = FeedFilter(),
        preferences: FeedFilterPreferences = mockk<FeedFilterPreferences>().apply {
            coEvery { current() } returns stored
            coEvery { save(any()) } just Runs
            every { saveInBackground(any()) } just Runs
        },
    ): HomeViewModel {
        return HomeViewModel(
            galleryRepository = repository,
            configRepository = FakeConfigRepository(),
            filterPreferences = preferences,
        )
    }

    /** Everything the funnel can set at once. */
    private val everything = FeedFilter(
        languageTagId = LANGUAGE_ID,
        languageValue = "chinese",
        languageLabel = "Chinese",
        pages = PageCondition(operator = PageOperator.GreaterThan, value = 10),
        uploadedWithin = UploadedRange.Days3,
        sort = GallerySortOrder.DATE,
    )

    @Test
    fun `an empty filter uses the listing and sends the feed's page size`() = runTest {
        val repository = RecordingGalleryRepository()
        viewModel(repository)

        advanceUntilIdle()

        val call = repository.calls.single()
        assertTrue("the plain feed is the listing, not a search", call is RecordingGalleryRepository.Call.Listing)
        assertEquals(60, (call as RecordingGalleryRepository.Call.Listing).perPage)
    }

    @Test
    fun `a filter ordered by date still goes through search`() = runTest {
        // The reported bug: this combination was sent as a bare listing request, so
        // language, page count and upload age were all dropped on the floor.
        val repository = RecordingGalleryRepository()
        viewModel(repository, everything)

        advanceUntilIdle()

        val call = repository.calls.single()
        assertTrue("date is not a reason to skip the terms", call is RecordingGalleryRepository.Call.Search)
        call as RecordingGalleryRepository.Call.Search
        assertEquals(GallerySortOrder.DATE, call.sort)
        assertEquals(
            "language:chinese pages:>10 uploaded:<3d",
            call.query,
        )
    }

    @Test
    fun `a popular order carries the same terms`() = runTest {
        val repository = RecordingGalleryRepository()
        viewModel(repository, everything.copy(sort = GallerySortOrder.POPULAR_WEEK))

        advanceUntilIdle()

        val call = repository.calls.single() as RecordingGalleryRepository.Call.Search
        assertEquals(GallerySortOrder.POPULAR_WEEK, call.sort)
        assertEquals("language:chinese pages:>10 uploaded:<3d", call.query)
    }

    @Test
    fun `a sort with nothing else set searches for everything`() = runTest {
        // `/search` answers a blank query with a 400, so a sort-only filter needs a
        // term that matches the whole catalogue.
        val repository = RecordingGalleryRepository()
        viewModel(repository, FeedFilter(sort = GallerySortOrder.POPULAR_TODAY))

        advanceUntilIdle()

        val call = repository.calls.single() as RecordingGalleryRepository.Call.Search
        assertEquals(GallerySortOrder.POPULAR_TODAY, call.sort)
        assertTrue(
            "expected a match-all term, got '${call.query}'",
            call.query.startsWith("-language:"),
        )
    }

    @Test
    fun `committing a filter re-routes the request`() = runTest {
        val repository = RecordingGalleryRepository()
        val preferences = mockk<FeedFilterPreferences>().apply {
            coEvery { current() } returns FeedFilter()
            coEvery { save(any()) } just Runs
            every { saveInBackground(any()) } just Runs
        }
        val viewModel = viewModel(repository, preferences = preferences)
        val updated = FeedFilter(languageTagId = LANGUAGE_ID, languageValue = "chinese")

        advanceUntilIdle()
        viewModel.applyFilter(updated)
        advanceUntilIdle()

        val last = repository.calls.last() as RecordingGalleryRepository.Call.Search
        assertEquals("language:chinese", last.query)
        assertEquals(1, last.page)
        verify(exactly = 1) { preferences.saveInBackground(updated) }
    }

    @Test
    fun `an untouched filter does not re-request`() = runTest {
        val repository = RecordingGalleryRepository()
        val policy = viewModel(repository)

        advanceUntilIdle()
        val before = repository.calls.size

        policy.applyFilter(FeedFilter())
        advanceUntilIdle()

        assertEquals(before, repository.calls.size)
    }

    private companion object {
        const val LANGUAGE_ID = 6346L
    }
}
