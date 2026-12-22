package com.example.nhentai.data.repository

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import com.example.nhentai.data.local.update.UpdatePackageStore
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.UpdateApi
import com.example.nhentai.domain.model.UpdateInfo
import com.example.nhentai.domain.repository.InstallProgress
import com.example.nhentai.domain.repository.UpdateStorageException
import com.example.nhentai.testutil.MainDispatcherRule
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.EventListener
import org.junit.Assert.assertFalse
import java.io.EOFException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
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
import org.junit.Assert.assertNull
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
            manifestUrl = server.url("/update.json").toString(),
        )
    }

    @Test
    fun `checkForUpdate extracts unescaped message from oversized GitHub error body`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .addHeader("X-RateLimit-Remaining", "59")
                .setBody("""{"message":"bad \"token\" value","padding":"${"a".repeat(20_000)}"}"""),
        )

        val error = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected Unauthorized, got $error", error is ApiException.Unauthorized)
        assertEquals("""bad "token" value""", error!!.message)
    }

    @Test
    fun `checkForUpdate normalizes negative and blank Retry-After headers to null`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "-1")
                .setBody("""{"message":"Too many requests"}"""),
        )

        val negativeError = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected RateLimited, got $negativeError", negativeError is ApiException.RateLimited)
        assertNull((negativeError as ApiException.RateLimited).retryAfterSeconds)

        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "   ")
                .setBody("""{"message":"Too many requests"}"""),
        )

        val blankError = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected RateLimited, got $blankError", blankError is ApiException.RateLimited)
        assertNull((blankError as ApiException.RateLimited).retryAfterSeconds)
    }

    @Test
    fun `downloadAndInstall rejects zero-byte 200 response with EOFException and cleans files`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody(""),
        )

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 0L,
            notes = "",
        )

        val failure = runCatching {
            repository.downloadAndInstall(update).toList()
        }.exceptionOrNull()

        assertTrue("Expected Serialization, got $failure", failure is ApiException.Serialization)
        assertTrue("Expected EOFException cause, got ${failure?.cause}", failure?.cause is EOFException)
        assertFalse(File(tempDir, "updates/update-99.0.0.apk").exists())
        assertFalse(File(tempDir, "updates/update-99.0.0.apk.part").exists())
    }

    @Test
    fun `downloadAndInstall cancels blocked call promptly when collector is cancelled`() = runTest {
        val started = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val callCanceled = AtomicBoolean(false)

        val blockingClient = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .eventListener(object : EventListener() {
                override fun responseHeadersEnd(call: Call, response: okhttp3.Response) {
                    started.countDown()
                }

                override fun canceled(call: Call) {
                    callCanceled.set(true)
                }
            })
            .build()

        val pm = mockk<PackageManager> {
            every { canRequestPackageInstalls() } returns false
        }
        val context = mockk<Context>(relaxed = true) {
            every { filesDir } returns tempDir
            every { packageName } returns "com.example.nhentai"
            every { packageManager } returns pm
        }
        val api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .client(blockingClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(UpdateApi::class.java)
        val cancellableRepo = UpdateRepositoryImpl(
            context = context,
            api = api,
            packageStore = UpdatePackageStore(context),
            httpClient = blockingClient,
            manifestUrl = server.url("/update.json").toString(),
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody("0123456789abcdef")
                .throttleBody(1, 5, TimeUnit.SECONDS),
        )

        val update = UpdateInfo(
            versionName = "99.0.0",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 16L,
            notes = "",
        )

        val job = launch(Dispatchers.IO) {
            cancellableRepo.downloadAndInstall(update).collect { }
        }
        job.invokeOnCompletion { finished.countDown() }

        assertTrue("download never reached response headers", started.await(2, TimeUnit.SECONDS))
        val cancelStartedAt = System.nanoTime()
        job.cancel()
        assertTrue("expected prompt cancel", finished.await(2, TimeUnit.SECONDS))
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStartedAt)

        assertTrue("expected OkHttp call to be canceled", callCanceled.get())
        assertTrue("expected prompt cancel, took ${elapsedMs}ms", elapsedMs < 2_000L)
        assertFalse(File(tempDir, "updates/update-99.0.0.apk").exists())
        assertFalse(File(tempDir, "updates/update-99.0.0.apk.part").exists())
    }

    @Test
    fun `downloadAndInstall returns InstallerLaunchFailed when startActivity throws`() = runTest {
        val pm = mockk<PackageManager> {
            every { canRequestPackageInstalls() } returns true
        }
        val context = mockk<Context>(relaxed = true) {
            every { filesDir } returns tempDir
            every { packageName } returns "com.example.nhentai"
            every { packageManager } returns pm
            every { startActivity(any()) } throws ActivityNotFoundException("No installer")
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
        val launchFailRepo = UpdateRepositoryImpl(
            context = context,
            api = api,
            packageStore = UpdatePackageStore(context),
            httpClient = client,
            manifestUrl = server.url("/update.json").toString(),
        )

        mockkStatic(FileProvider::class)
        try {
            every {
                FileProvider.getUriForFile(any(), any(), any())
            } returns mockk<Uri>(relaxed = true)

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

            val progress = launchFailRepo.downloadAndInstall(update).toList()
            assertEquals(InstallProgress.InstallerLaunchFailed, progress.last())
        } finally {
            unmockkStatic(FileProvider::class)
        }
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
    fun `checkForUpdate reads update manifest without calling GitHub REST API`() = runTest {
        val apkUrl = server.url("/releases/download/v99.0.0/app-release.apk").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "versionName": "99.0.0",
                      "tagName": "v99.0.0",
                      "downloadUrl": "$apkUrl",
                      "sizeBytes": 12345,
                      "notes": "Bug fixes"
                    }
                    """.trimIndent(),
                ),
        )

        val result = repository.checkForUpdate()
        val update = result.getOrNull()

        assertNotNull(update)
        assertEquals("99.0.0", update!!.versionName)
        assertEquals(apkUrl, update.downloadUrl)
        assertEquals(12345L, update.sizeBytes)
        assertEquals("Bug fixes", update.notes)
        assertEquals(1, server.requestCount)
        assertEquals("/update.json", server.takeRequest().path)
    }

    @Test
    fun `checkForUpdate follows 302 redirect on manifest and returns null when up to date`() = runTest {
        val apkUrl = server.url("/app.apk").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(302)
                .addHeader("Location", "/cdn/update.json"),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "versionName": "1.0.0",
                      "tagName": "v1.0.0",
                      "downloadUrl": "$apkUrl",
                      "sizeBytes": 100,
                      "notes": ""
                    }
                    """.trimIndent(),
                ),
        )

        val result = repository.checkForUpdate()

        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
        assertEquals(2, server.requestCount)
        assertEquals("/update.json", server.takeRequest().path)
        assertEquals("/cdn/update.json", server.takeRequest().path)
    }

    @Test
    fun `checkForUpdate falls back to GitHub REST API when manifest returns 404`() = runTest {
        val apkUrl = server.url("/releases/download/v99.0.0/app-release.apk").toString()
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "tag_name": "v99.0.0",
                      "html_url": "https://github.com/Teacherhand123/nhentaiApp/releases/tag/v99.0.0",
                      "body": "Fallback notes",
                      "prerelease": false,
                      "draft": false,
                      "assets": [
                        {
                          "name": "app-release.apk",
                          "browser_download_url": "$apkUrl",
                          "size": 54321
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val result = repository.checkForUpdate()
        val update = result.getOrNull()

        assertNotNull(update)
        assertEquals("99.0.0", update!!.versionName)
        assertEquals(apkUrl, update.downloadUrl)
        assertEquals(54321L, update.sizeBytes)
        assertEquals("Fallback notes", update.notes)
        assertEquals(2, server.requestCount)
        assertEquals("/update.json", server.takeRequest().path)
        assertEquals(
            "/repos/${UpdateApi.REPO_OWNER}/${UpdateApi.REPO_NAME}/releases/latest",
            server.takeRequest().path,
        )
    }

    @Test
    fun `checkForUpdate falls back to GitHub REST API when manifest downloadUrl is insecure`() = runTest {
        val validApkUrl = server.url("/app.apk").toString()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "versionName": "99.0.0",
                      "downloadUrl": "http://insecure.example.com/app.apk",
                      "sizeBytes": 100
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "tag_name": "v99.0.0",
                      "html_url": "https://github.com/Teacherhand123/nhentaiApp/releases/tag/v99.0.0",
                      "assets": [
                        {
                          "name": "app-release.apk",
                          "browser_download_url": "$validApkUrl",
                          "size": 200
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
        )

        val update = repository.checkForUpdate().getOrNull()
        assertNotNull(update)
        assertEquals(validApkUrl, update!!.downloadUrl)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `checkForUpdate fails fast on manifest network error without calling fallback`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val error = repository.checkForUpdate().exceptionOrNull()

        assertTrue("Expected Network, got $error", error is ApiException.Network)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun `checkForUpdate maps GitHub 403 rate limit to ApiException RateLimited`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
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
        server.enqueue(MockResponse().setResponseCode(404))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"message":"Not Found"}"""))

        val error = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected NotFound, got $error", error is ApiException.NotFound)
    }

    @Test
    fun `checkForUpdate maps 502 to ApiException Server`() = runTest {
        server.enqueue(MockResponse().setResponseCode(404))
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

    @Test
    fun `downloadAndInstall rejects non-APK JSON response and verifies optional sha256`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/json")
                .setBody("""{"error":"blocked"}"""),
        )
        val jsonUpdate = UpdateInfo(
            versionName = "99.0.1",
            downloadUrl = server.url("/app.apk").toString(),
            sizeBytes = 19L,
            notes = "",
        )
        val jsonFailure = runCatching { repository.downloadAndInstall(jsonUpdate).toList() }.exceptionOrNull()
        assertTrue("Expected Serialization, got $jsonFailure", jsonFailure is ApiException.Serialization)

        val payload = "verified-apk-bytes"
        val expectedSha = java.security.MessageDigest.getInstance("SHA-256")
            .digest(payload.toByteArray())
            .joinToString("") { "%02x".format(it) }

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody(payload),
        )
        val badShaUpdate = jsonUpdate.copy(
            versionName = "99.0.2",
            sizeBytes = payload.length.toLong(),
            sha256 = "0".repeat(64),
        )
        val shaFailure = runCatching { repository.downloadAndInstall(badShaUpdate).toList() }.exceptionOrNull()
        assertTrue("Expected Serialization on sha256 mismatch, got $shaFailure", shaFailure is ApiException.Serialization)
        assertFalse(File(tempDir, "updates/update-99.0.2.apk").exists())

        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/vnd.android.package-archive")
                .setBody(payload),
        )
        val goodShaUpdate = badShaUpdate.copy(versionName = "99.0.3", sha256 = expectedSha)
        val progress = repository.downloadAndInstall(goodShaUpdate).toList()
        assertTrue(progress.last() is InstallProgress.NeedsInstallPermission)
        assertTrue(File(tempDir, "updates/update-99.0.3.apk").exists())
    }

    @Test
    fun `checkForUpdate rejects untrusted HTTPS download host`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "versionName": "99.0.0",
                      "downloadUrl": "https://evil.example.com/app.apk",
                      "sizeBytes": 100
                    }
                    """.trimIndent(),
                ),
        )
        server.enqueue(MockResponse().setResponseCode(404))

        val error = repository.checkForUpdate().exceptionOrNull()
        assertTrue("Expected NotFound after manifest host rejection, got $error", error is ApiException.NotFound)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `mapGitHubHttpError ignores negative X-RateLimit-Reset values`() {
        val error = mapGitHubHttpError(
            code = 403,
            retryAfterHeader = null,
            rateLimitRemainingHeader = "0",
            rateLimitResetHeader = Long.MIN_VALUE.toString(),
            bodyMessage = "API rate limit exceeded",
            nowEpochSeconds = 1000L,
        )
        assertTrue(error is ApiException.RateLimited)
        assertNull((error as ApiException.RateLimited).retryAfterSeconds)
    }
}
