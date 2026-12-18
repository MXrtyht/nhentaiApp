package com.example.nhentai.data.repository

import com.example.nhentai.data.local.AuthTokenStore
import com.example.nhentai.data.local.AuthTokens
import com.example.nhentai.data.local.CachedUser
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.NhentaiApi
import com.example.nhentai.data.remote.dto.PowChallengeDto
import com.example.nhentai.data.remote.dto.TokenResponseDto
import com.example.nhentai.data.remote.dto.UserInfoDto
import com.example.nhentai.data.remote.pow.PowSolution
import com.example.nhentai.data.remote.pow.PowSolver
import com.example.nhentai.data.session.SessionEvents
import com.example.nhentai.domain.model.AuthState
import com.example.nhentai.domain.model.CurrentUser
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AuthRepositoryImplTest {

    private val api = mockk<NhentaiApi>()
    private val tokenStore = mockk<AuthTokenStore>(relaxed = true)
    private val powSolver = mockk<PowSolver>()
    private val sessionEvents = SessionEvents()

    private fun repository() = AuthRepositoryImpl(
        api = api,
        tokenStore = tokenStore,
        powSolver = powSolver,
        sessionEvents = sessionEvents,
    )

    @Test
    fun `signIn propagates CancellationException from powSolver without wrapping`() = runTest {
        val repo = repository()
        val cancellation = CancellationException("sign-in cancelled")
        coEvery { api.getPowChallenge("login") } returns PowChallengeDto("challenge-1", 4)
        coEvery { powSolver.solve("challenge-1", 4) } throws cancellation

        var thrown: CancellationException? = null
        try {
            repo.signIn("alice", "secret", "captcha-token")
            fail("Expected CancellationException to propagate")
        } catch (e: CancellationException) {
            thrown = e
        }

        assertSame(cancellation, thrown)
        assertEquals(AuthState.Unknown, repo.authState.value)
        coVerify(exactly = 0) { api.login(any()) }
        coVerify(exactly = 0) { tokenStore.saveSession(any(), any()) }
    }

    @Test
    fun `register propagates CancellationException from powSolver without wrapping`() = runTest {
        val repo = repository()
        val cancellation = CancellationException("register cancelled")
        coEvery { api.getPowChallenge("register") } returns PowChallengeDto("challenge-2", 4)
        coEvery { powSolver.solve("challenge-2", 4) } throws cancellation

        var thrown: CancellationException? = null
        try {
            repo.register("alice", "alice@example.com", "secret", "captcha-token")
            fail("Expected CancellationException to propagate")
        } catch (e: CancellationException) {
            thrown = e
        }

        assertSame(cancellation, thrown)
        assertEquals(AuthState.Unknown, repo.authState.value)
        coVerify(exactly = 0) { api.register(any()) }
        coVerify(exactly = 0) { tokenStore.saveSession(any(), any()) }
    }

    @Test
    fun `signIn wraps non-cancellation exception from powSolver as ApiException Unknown`() = runTest {
        val repo = repository()
        val solverFailure = IllegalStateException("no solution")
        coEvery { api.getPowChallenge("login") } returns PowChallengeDto("challenge-3", 4)
        coEvery { powSolver.solve("challenge-3", 4) } throws solverFailure

        val result = repo.signIn("alice", "secret", "captcha-token")

        assertTrue(result.isFailure)
        val error = result.exceptionOrNull()
        assertTrue(error is ApiException.Unknown)
        assertSame(solverFailure, error?.cause)
        coVerify(exactly = 0) { api.login(any()) }
    }

    @Test
    fun `signIn persists tokens and user via single saveSession call`() = runTest {
        val repo = repository()
        val userDto = UserInfoDto(
            id = 7L,
            username = "alice",
            slug = "alice",
            avatarUrl = "https://example.invalid/avatar.png",
        )
        coEvery { api.getPowChallenge("login") } returns PowChallengeDto("challenge-4", 4)
        coEvery { powSolver.solve("challenge-4", 4) } returns PowSolution("42", 43L, 5L)
        coEvery { api.login(any()) } returns TokenResponseDto(
            accessToken = "access-1",
            refreshToken = "refresh-1",
            user = userDto,
        )

        val result = repo.signIn("alice", "secret", "captcha-token")

        assertEquals(
            CurrentUser(7L, "alice", "alice", "https://example.invalid/avatar.png"),
            result.getOrNull(),
        )
        assertEquals(
            AuthState.SignedIn(
                CurrentUser(7L, "alice", "alice", "https://example.invalid/avatar.png"),
            ),
            repo.authState.value,
        )
        coVerify(exactly = 1) {
            tokenStore.saveSession(
                tokens = AuthTokens("access-1", "refresh-1"),
                user = CachedUser(7L, "alice", "alice", "https://example.invalid/avatar.png"),
            )
        }
        coVerify(exactly = 0) { tokenStore.save(any()) }
        coVerify(exactly = 0) { tokenStore.saveUser(any()) }
    }
}
