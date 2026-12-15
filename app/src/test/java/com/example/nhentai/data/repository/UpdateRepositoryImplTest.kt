package com.example.nhentai.data.repository

import android.content.Context
import android.content.pm.PackageManager
import com.example.nhentai.data.local.update.UpdatePackageStore
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.UpdateApi
import com.example.nhentai.domain.model.UpdateInfo
import com.example.nhentai.domain.repository.InstallProgress
import com.example.nhentai.domain.repository.UpdateStorageException
import com.example.nhentai.testutil.MainDispatcherRule
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class UpdateRepositoryImplTest {

    @get:Rule
    val dispatcherRule = MainDispatcherRule()

    private lateinit var server: MockWebServer
    private lateinit var tempDir: File
    private lateinit var repository: UpdateRepositoryImpl

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
    }

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("update-repo-test").toFile()

        val pm = mockk<PackageManager> {
            every { canRequestPackageInstalls() } returns false
        }
        val context = mockk<Context>(relaxed = true) {
            every { filesDir } returns tempDir
            every { packageName } returns "com.example.nhentai"
            every { packageManager } returns pm
        }

        val client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .build()

        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(UpdateApi::class.java)

        repository = UpdateRepositoryImpl(
            context = context,
            api = api,
            packageStore = UpdatePackageStore(context),
            httpClient = client,
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun `mapGitHubHttpError treats 403 with zero rate-limit remaining as RateLimited`() {
        val error = mapGitHubHttpError(
            code = 403,
            retryAfterHeader = null,
            rateLimitRemainingHeader = "0",
            rateLimitResetHeader = "1090",
            bodyMessage = "API rate limit exceeded",
            nowEpochSeconds = 1000L,
        )

        assertTrue(error is ApiException.RateLimited)
        assertEquals(90L, (error as ApiException.RateLimited).retryAfterSeconds)
    }

    @Test
    fun `mapGitHubHttpError treats 403 mentioning rate limit in body as RateLimited`() {
        val error = mapGitHubHttpError(
            code = 403,
            retryAfterHeader = null,
            rateLimitRemainingHeader = null,
            rateLimitResetHeader = null,
            bodyMessage = "API rate limit exceeded for 1.2.3.4",
        )

        assertTrue(error is ApiException.RateLimited)
    }

    @Test
    fun `mapGitHubHttpError keeps non-rate-limit 403 as Unauthorized`() {
        val error = mapGitHubHttpError(
            code = 403,
            retryAfterHeader = null,
            rateLimitRemainingHeader = "59",
            rateLimitResetHeader = null,
            bodyMessage = "Resource not accessible",
        )

        assertTrue(error is ApiException.Unauthorized)
        assertEquals(403, (error as ApiException.Unauthorized).code)
    }

    @Test
    fun `checkForUpdate maps GitHub 403 rate limit to ApiException RateLimited`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("X-RateLimit-Remaining", "0")
                .addHeader("Retry-After", "45")
                .setBody("""{"message":"API rate limit exceeded"}"""),
        )

        val result = repository.checkForUpdate()
        val error = result.exceptionOrNull()

        assertTrue("Expected RateLimited, got $error", error is ApiException.RateLimited)
        assertEquals(45L, (error as ApiException.RateLimited).retryAfterSeconds)
    }

    @Test
    fun `checkForUpdate maps 404 to ApiException NotFound`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))

        val error = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected NotFound, got $error", error is ApiException.NotFound)
    }

    @Test
    fun `checkForUpdate maps 502 to ApiException Server`() = runTest {
        server.enqueue(MockResponse().setResponseCode(502).setBody("Bad Gateway"))

        val error = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected Server, got $error", error is ApiException.Server)
        assertEquals(502, (error as ApiException.Server).code)
    }

    @Test
    fun `checkForUpdate maps captive portal HTML response to Serialization`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html")
                .setBody("<html><body>Please sign in to Wi-Fi</body></html>"),
        )

        val error = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected Serialization, got $error", error is ApiException.Serialization)
    }

    @Test
    fun `downloadAndInstall wraps transport timeout as ApiException Network`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 100L,
            notes = "",
        )

        val failure = runCatching {
            repository.downloadAndInstall(update).toList()
        }.exceptionOrNull()

        assertNotNull(failure)
        assertTrue("Expected ApiException.Network, got $failure", failure is ApiException.Network)
    }

    @Test
    fun `downloadAndInstall rejects HTML captive portal response as Serialization`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .setBody("<html><body>Portal</body></html>"),
        )

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 100L,
            notes = "",
        )

        val failure = runCatching {
            repository.downloadAndInstall(update).toList()
        }.exceptionOrNull()

        assertTrue("Expected Serialization, got $failure", failure is ApiException.Serialization)
    }

    @Test
    fun `downloadAndInstall maps 404 APK response to ApiException NotFound`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 100L,
            notes = "",
        )

        val failure = runCatching {
            repository.downloadAndInstall(update).toList()
        }.exceptionOrNull()

        assertTrue("Expected NotFound, got $failure", failure is ApiException.NotFound)
    }

    @Test
    fun `downloadAndInstall wraps local file creation failure as UpdateStorageException`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody("apk-bytes"),
        )

        // Make `updates` a regular file so `mkdirs` / `outputStream` inside it fails on disk.
        File(tempDir, "updates").writeText("occupied")

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 9L,
            notes = "",
        )

        val failure = runCatching {
            repository.downloadAndInstall(update).toList()
        }.exceptionOrNull()

        assertTrue("Expected UpdateStorageException, got $failure", failure is UpdateStorageException)
    }

    @Test
    fun `downloadAndInstall succeeds and checks install permission after writing file`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody("fake-apk-binary"),
        )

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 15L,
            notes = "",
        )

        val progress = repository.downloadAndInstall(update).toList()
        assertTrue(progress.last() is InstallProgress.NeedsInstallPermission)
        assertTrue(File(tempDir, "updates/update-99.0.0.apk").exists())
    }
}
