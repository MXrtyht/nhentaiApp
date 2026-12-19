package com.example.nhentai.ui.feature.settings

import android.content.Context
import android.content.pm.PackageManager
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.domain.model.UpdateInfo
import com.example.nhentai.domain.repository.InstallProgress
import com.example.nhentai.domain.repository.UpdateRepository
import com.example.nhentai.domain.repository.UpdateStorageException
import com.example.nhentai.testutil.MainDispatcherRule
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

@OptIn(ExperimentalCoroutinesApi::class)
class UpdateViewModelTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    private class FakeUpdateRepository : UpdateRepository {
        var checkResult: Result<UpdateInfo?> = Result.success(null)
        var downloadFlow: (UpdateInfo) -> Flow<InstallProgress> = { flow {} }

        override val currentVersionName: String = "1.4.7"

        override suspend fun checkForUpdate(): Result<UpdateInfo?> = checkResult

        override fun downloadAndInstall(update: UpdateInfo): Flow<InstallProgress> =
            downloadFlow(update)

        override suspend fun clearDownloadedInstaller() = Unit
    }

    @Test
    fun `InstallerLaunchFailed emits Install phase state and banner`() =
        runTest(dispatcherRule.testDispatcher) {
            val update = UpdateInfo(
                versionName = "1.5.0",
                downloadUrl = "https://example.invalid/app.apk",
                sizeBytes = 1024L,
                notes = "",
            )
            val repo = FakeUpdateRepository().apply {
                checkResult = Result.success(update)
                downloadFlow = {
                    flow {
                        emit(InstallProgress.Downloading(1f))
                        emit(InstallProgress.InstallerLaunchFailed)
                    }
                }
            }
            val viewModel = createViewModel(repo)
            val messages = mutableListOf<UpdateMessage>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.effects.collect { messages += it }
            }

            viewModel.checkForUpdate()
            advanceUntilIdle()

            viewModel.downloadAndInstall()
            advanceUntilIdle()

            assertEquals(
                UpdateState.Failed(
                    error = UpdateError.InstallerUnavailable,
                    phase = UpdateFailurePhase.Install,
                ),
                viewModel.uiState.value,
            )
            assertEquals(listOf(UpdateMessage.InstallerLaunchFailed), messages)
            collector.cancel()
        }

    private fun createViewModel(repository: UpdateRepository): UpdateViewModel {
        val pm = mockk<PackageManager> {
            every { canRequestPackageInstalls() } returns true
        }
        val context = mockk<Context>(relaxed = true) {
            every { packageName } returns "com.example.nhentai"
            every { packageManager } returns pm
        }
        return UpdateViewModel(context = context, updateRepository = repository)
    }

    @Test
    fun `checkForUpdate failure emits CheckFailed banner and Check phase state`() =
        runTest(dispatcherRule.testDispatcher) {
            val repo = FakeUpdateRepository().apply {
            checkResult = Result.failure(ApiException.Network(SocketTimeoutException("timeout")))
        }
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<UpdateMessage>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { messages += it }
        }

        viewModel.checkForUpdate()
        advanceUntilIdle()

        assertEquals(
            UpdateState.Failed(error = UpdateError.Timeout, phase = UpdateFailurePhase.Check),
            viewModel.uiState.value,
        )
        assertEquals(listOf(UpdateMessage.CheckFailed(UpdateError.Timeout)), messages)
        collector.cancel()
    }

    @Test
    fun `downloadAndInstall failure emits DownloadFailed banner and Download phase state`() =
        runTest(dispatcherRule.testDispatcher) {
            val update = UpdateInfo(
                versionName = "1.5.0",
                downloadUrl = "https://example.invalid/app.apk",
                sizeBytes = 1024L,
                notes = "",
            )
            val repo = FakeUpdateRepository().apply {
                checkResult = Result.success(update)
                downloadFlow = {
                    flow {
                        throw ApiException.RateLimited(retryAfterSeconds = 120L)
                    }
                }
            }
            val viewModel = createViewModel(repo)
            val messages = mutableListOf<UpdateMessage>()
            val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                viewModel.effects.collect { messages += it }
            }

            viewModel.checkForUpdate()
            advanceUntilIdle()
            assertEquals(UpdateState.Available(update), viewModel.uiState.value)

            viewModel.downloadAndInstall()
            advanceUntilIdle()

            assertEquals(
                UpdateState.Failed(
                    error = UpdateError.RateLimited(120L),
                    phase = UpdateFailurePhase.Download,
                ),
                viewModel.uiState.value,
            )
            assertEquals(
                listOf(UpdateMessage.DownloadFailed(UpdateError.RateLimited(120L))),
                messages,
            )
            collector.cancel()
        }

    @Test
    fun `cancelling download does not emit error banner`() =
        runTest(dispatcherRule.testDispatcher) {
            val update = UpdateInfo(
            versionName = "1.5.0",
            downloadUrl = "https://example.invalid/app.apk",
            sizeBytes = 1024L,
            notes = "",
        )
        val repo = FakeUpdateRepository().apply {
            checkResult = Result.success(update)
            downloadFlow = {
                flow {
                    emit(InstallProgress.Downloading(0.2f))
                    throw CancellationException("user cancelled")
                }
            }
        }
        val viewModel = createViewModel(repo)
        val messages = mutableListOf<UpdateMessage>()
        val collector = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { messages += it }
        }

        viewModel.checkForUpdate()
        advanceUntilIdle()

        viewModel.downloadAndInstall()
        advanceUntilIdle()

        assertTrue(messages.isEmpty())
        collector.cancel()
    }

    @Test
    fun `toUpdateError distinguishes all network, http, response, and storage causes`() {
        assertEquals(
            UpdateError.Timeout,
            ApiException.Network(SocketTimeoutException("timed out")).toUpdateError(),
        )
        assertEquals(
            UpdateError.Dns,
            ApiException.Network(UnknownHostException("api.github.com")).toUpdateError(),
        )
        assertEquals(
            UpdateError.Tls,
            ApiException.Network(SSLHandshakeException("handshake failed")).toUpdateError(),
        )
        assertEquals(
            UpdateError.Network,
            ApiException.Network(ConnectException("connection refused")).toUpdateError(),
        )
        assertEquals(
            UpdateError.RateLimited(60L),
            ApiException.RateLimited(retryAfterSeconds = 60L).toUpdateError(),
        )
        assertEquals(
            UpdateError.NotFound,
            ApiException.NotFound().toUpdateError(),
        )
        assertEquals(
            UpdateError.AccessDenied(403),
            ApiException.Unauthorized(403, "Forbidden").toUpdateError(),
        )
        assertEquals(
            UpdateError.Server(503),
            ApiException.Server(503, "Service Unavailable").toUpdateError(),
        )
        assertEquals(
            UpdateError.InvalidResponse,
            ApiException.Serialization(IllegalArgumentException("bad json")).toUpdateError(),
        )
        assertEquals(
            UpdateError.InvalidResponse,
            ApiException.BadRequest(400, "Bad Request").toUpdateError(),
        )
        assertEquals(
            UpdateError.Storage,
            UpdateStorageException(IOException("No space left on device")).toUpdateError(),
        )
        assertEquals(
            UpdateError.Generic,
            IllegalStateException("boom").toUpdateError(),
        )
    }
}
