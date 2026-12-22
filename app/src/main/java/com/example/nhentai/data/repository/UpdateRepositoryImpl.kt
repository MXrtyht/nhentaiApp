package com.example.nhentai.data.repository

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.example.nhentai.BuildConfig
import com.example.nhentai.data.download.commitDownloadedFile
import com.example.nhentai.data.local.update.UpdatePackageStore
import com.example.nhentai.data.remote.ApiException
import com.example.nhentai.data.remote.UpdateApi
import com.example.nhentai.data.remote.dto.GitHubReleaseDto
import com.example.nhentai.data.remote.dto.UpdateManifestDto
import com.example.nhentai.data.remote.parseRetryAfterSeconds
import com.example.nhentai.data.remote.readErrorMessage
import com.example.nhentai.domain.model.UpdateInfo
import com.example.nhentai.domain.model.isUpdateAvailable
import com.example.nhentai.domain.repository.InstallProgress
import com.example.nhentai.domain.repository.UpdateRepository
import com.example.nhentai.domain.repository.UpdateStorageException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import retrofit2.HttpException
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Default [UpdateRepository].
 *
 * Reads the latest release from GitHub and installs its APK through the system
 * installer. Nothing here runs unprompted -- the check happens on a tap, the
 * download on a second one.
 */
@Singleton
class UpdateRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val api: UpdateApi,
    private val packageStore: UpdatePackageStore,
    /**
     * Media HTTP client, inheriting the shared connection pool, proxy settings,
     * `User-Agent`, and retry policy without attaching nhentai auth credentials
     * or hitting nhentai's rate limiter on `objects.githubusercontent.com`.
     */
    @param:Named("mediaHttp") private val httpClient: OkHttpClient,
    @param:Named("updateManifestUrl") private val manifestUrl: String,
) : UpdateRepository {

    override val currentVersionName: String = BuildConfig.VERSION_NAME

    private val downloadMutex = Mutex()

    override suspend fun checkForUpdate(): Result<UpdateInfo?> {
        val manifestResult = githubCall {
            api.getUpdateManifest(manifestUrl)
        }.mapCatching { manifest ->
            manifest.toUpdateInfoOrNull()
        }

        val manifestError = manifestResult.exceptionOrNull() ?: return manifestResult

        // Transport errors (offline, timeout, DNS, TLS) affect reaching GitHub itself;
        // fail fast instead of waiting on a second 30-second timeout in the fallback.
        if (manifestError is ApiException.Network) {
            return manifestResult
        }

        Log.w(TAG, "manifest check failed (${manifestError.message}); falling back to GitHub REST API")
        return checkLatestReleaseFallback()
    }

    private suspend fun checkLatestReleaseFallback(): Result<UpdateInfo?> = githubCall {
        api.getLatestRelease(
            owner = UpdateApi.REPO_OWNER,
            repo = UpdateApi.REPO_NAME,
        )
    }.mapCatching { release ->
        release.toUpdateInfoOrNull()
    }

    private fun UpdateManifestDto.toUpdateInfoOrNull(): UpdateInfo? {
        if (draft || prerelease) return null

        val remoteTag = tagName?.takeIf { it.isNotBlank() } ?: versionName
        if (!isUpdateAvailable(current = currentVersionName, remote = remoteTag)) {
            return null
        }

        val resolvedUrl = downloadUrl.trim()
        if (resolvedUrl.isEmpty()) {
            Log.w(TAG, "manifest $remoteTag has blank downloadUrl; ignoring")
            return null
        }
        validateDownloadUrl(resolvedUrl)

        val normalizedVersion = versionName.trim().removePrefix("v").removePrefix("V")
            .ifBlank { remoteTag.trim().removePrefix("v").removePrefix("V") }

        return UpdateInfo(
            versionName = normalizedVersion,
            downloadUrl = resolvedUrl,
            sizeBytes = sizeBytes.coerceAtLeast(0L),
            notes = notes,
            sha256 = normalizeSha256(sha256),
        )
    }

    private fun GitHubReleaseDto.toUpdateInfoOrNull(): UpdateInfo? {
        // A draft or a prerelease is not something to push at users: the first is
        // unpublished by definition, the second is the publisher saying "not
        // ready". GitHub's `/latest` already excludes both, but the flag is
        // checked so a future endpoint change cannot silently start offering them.
        if (draft || prerelease) return null

        val tag = tagName
        if (!isUpdateAvailable(current = currentVersionName, remote = tag)) {
            return null
        }

        val apk = assets.firstOrNull { asset ->
            asset.name.endsWith(".apk", ignoreCase = true)
        } ?: run {
            // A release announcing a new version but attaching nothing to install.
            // Treated as "no update" rather than as an error: there is genuinely
            // nothing the user could do about it.
            Log.w(TAG, "release $tag has no apk asset; ignoring")
            return null
        }

        val resolvedUrl = apk.browserDownloadUrl.trim()
        validateDownloadUrl(resolvedUrl)

        return UpdateInfo(
            versionName = tag.trim().removePrefix("v").removePrefix("V"),
            downloadUrl = resolvedUrl,
            sizeBytes = apk.size.coerceAtLeast(0L),
            notes = body.orEmpty(),
            sha256 = normalizeSha256(apk.digest),
        )
    }

    private fun validateDownloadUrl(rawUrl: String) {
        val parsed = rawUrl.toHttpUrlOrNull()
        val host = parsed?.host?.lowercase(Locale.ROOT)
        val allowed = parsed != null && (
            (parsed.isHttps && host in ALLOWED_DOWNLOAD_HOSTS) ||
                (BuildConfig.DEBUG && host in LOCAL_TEST_HOSTS)
            )
        if (!allowed) {
            throw ApiException.Serialization(
                IOException("Invalid update download URL: $rawUrl"),
            )
        }
    }

    override fun downloadAndInstall(update: UpdateInfo): Flow<InstallProgress> = flow {
        if (!downloadMutex.tryLock()) {
            throw ApiException.Unknown(IllegalStateException("Update download already in progress"))
        }
        try {
            val target = packageStore.packageFile(update.versionName)
            val partial = packageStore.partialFile(update.versionName)
            try {
                packageStore.ensureDirectory()
            } catch (e: IOException) {
                throw UpdateStorageException(e)
            }

            try {
                download(update, partial) { fraction -> emit(InstallProgress.Downloading(fraction)) }

                // Moved only once complete, falling back to a verified copy that
                // removes any half-written target on failure (same contract as A13).
                try {
                    commitDownloadedFile(partial, target)
                } catch (e: IOException) {
                    throw UpdateStorageException(e)
                }

                emit(install(target))
            } catch (e: Throwable) {
                // Includes cancellation. Either way the partial file is useless.
                runCatching { partial.delete() }
                throw e
            }
        } finally {
            downloadMutex.unlock()
        }
    }.flowOn(Dispatchers.IO)

    /**
     * Runs a GitHub API call and maps transport, HTTP (including GitHub's 403
     * primary rate-limit responses), and payload failures into [ApiException].
     */
    private suspend fun <T> githubCall(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpException) {
        Result.failure(e.toGitHubApiException())
    } catch (e: IOException) {
        Result.failure(ApiException.Network(e))
    } catch (e: Exception) {
        Result.failure(ApiException.Serialization(e))
    }

    /**
     * Streams [update] to [destination], reporting progress.
     *
     * Progress comes from the `Content-Length` the response carries, which GitHub
     * sets for release assets. When it is absent -- a chunked response -- nothing
     * is emitted and the screen shows an indeterminate spinner instead of a bar
     * that never moves.
     */
    private suspend fun download(
        update: UpdateInfo,
        destination: File,
        onProgress: suspend (Float) -> Unit,
    ): Unit = coroutineScope {
        val request = Request.Builder().url(update.downloadUrl).build()
        val call = httpClient.newCall(request)
        val scope = this
        // Cancel the synchronous OkHttp call immediately when this scope enters
        // the Cancelling state; single-arg invokeOnCompletion only fires after
        // completion and cannot unblock a thread parked in execute()/read().
        val cancelWatcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                if (!scope.isActive) {
                    call.cancel()
                }
            }
        }

        try {
            val response = try {
                call.execute()
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                throw ApiException.Network(e)
            }

            response.use { res ->
                if (!res.isSuccessful) {
                    throw mapGitHubHttpError(
                        code = res.code,
                        retryAfterHeader = res.header("Retry-After"),
                        rateLimitRemainingHeader = res.header("X-RateLimit-Remaining"),
                        rateLimitResetHeader = res.header("X-RateLimit-Reset"),
                        bodyMessage = res.body.readErrorMessage(GITHUB_ERROR_FIELDS),
                    )
                }

                // Captive portals and proxy error pages commonly answer 200 OK with
                // HTML/text/JSON instead of the APK binary.
                val contentType = res.header("Content-Type")
                if (contentType != null && isUnexpectedApkContentType(contentType)) {
                    throw ApiException.Serialization(
                        IOException("Unexpected response ($contentType) instead of APK"),
                    )
                }

                val expectedSha256 = normalizeSha256(update.sha256)
                val digest = expectedSha256?.let { MessageDigest.getInstance("SHA-256") }

                val body = res.body
                val contentLength = body.contentLength()
                val total = contentLength.takeIf { it > 0 } ?: update.sizeBytes
                val buffer = ByteArray(BUFFER_BYTES)

                val output = try {
                    destination.outputStream()
                } catch (e: IOException) {
                    throw UpdateStorageException(e)
                }

                var copied = 0L
                var lastReported = -1f

                body.byteStream().use { input ->
                    output.use { out ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = try {
                                input.read(buffer)
                            } catch (e: IOException) {
                                currentCoroutineContext().ensureActive()
                                throw ApiException.Network(e)
                            }
                            if (read == -1) break

                            try {
                                out.write(buffer, 0, read)
                            } catch (e: IOException) {
                                throw UpdateStorageException(e)
                            }
                            digest?.update(buffer, 0, read)
                            copied += read

                            if (total > 0) {
                                val fraction = (copied.toFloat() / total).coerceIn(0f, 1f)
                                // Reported in whole percent so a fast download does
                                // not emit hundreds of states the UI cannot draw.
                                if (fraction - lastReported >= PROGRESS_STEP || fraction >= 1f) {
                                    lastReported = fraction
                                    onProgress(fraction)
                                }
                            }
                        }
                    }
                }

                if (copied == 0L) {
                    throw ApiException.Serialization(
                        EOFException("Empty APK download: 0 bytes received"),
                    )
                }
                if (contentLength > 0 && copied != contentLength) {
                    throw ApiException.Serialization(
                        EOFException("Incomplete APK download: $copied / $contentLength bytes"),
                    )
                }
                if (expectedSha256 != null && digest != null) {
                    val actualSha256 = digest.digest().toHexLower()
                    if (!actualSha256.equals(expectedSha256, ignoreCase = true)) {
                        throw ApiException.Serialization(
                            IOException("APK SHA-256 mismatch: expected $expectedSha256, got $actualSha256"),
                        )
                    }
                }
            }
        } finally {
            cancelWatcher.cancel()
        }
    }

    /**
     * Starts the system installer for [apk].
     *
     * # Why the permission is checked first
     *
     * Since Android 8 an app cannot install a package without the user granting
     * "install unknown apps" to it. `ACTION_VIEW` with an APK URI fails silently
     * in that state -- no dialog, no error -- so the check happens here and the
     * caller is told to prompt for it.
     */
    private suspend fun install(apk: File): InstallProgress {
        if (!canInstallPackages()) return InstallProgress.NeedsInstallPermission

        // Resolve FileProvider URI off the main thread because it canonicalizes paths.
        val uri: Uri = packageStore.contentUriFor(apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            // The installer runs in another process and could not otherwise read a
            // file this app owns.
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return withContext(Dispatchers.Main) {
            runCatching { context.startActivity(intent) }.fold(
                onSuccess = { InstallProgress.InstallerLaunched },
                onFailure = { error ->
                    // Permission was already confirmed above; report a launch failure
                    // instead of misleading the user into opening install permissions.
                    Log.w(TAG, "could not launch installer", error)
                    InstallProgress.InstallerLaunchFailed
                },
            )
        }
    }

    /**
     * True when this app is allowed to hand a package to the installer.
     *
     * No version guard: the per-source toggle arrived in Android 8, which is this
     * app's `minSdk`, so the check is always meaningful.
     */
    private fun canInstallPackages(): Boolean =
        context.packageManager.canRequestPackageInstalls()

    override suspend fun clearDownloadedInstaller() = packageStore.clear()

    private companion object {
        const val TAG = "UpdateRepository"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"

        /** 64 KiB: large enough that the progress callback is not the bottleneck. */
        const val BUFFER_BYTES = 64 * 1024

        /** Smallest change in fraction worth emitting, i.e. one percent. */
        const val PROGRESS_STEP = 0.01f

        val ALLOWED_DOWNLOAD_HOSTS = setOf(
            "github.com",
            "objects.githubusercontent.com",
            "release-assets.githubusercontent.com",
        )
        val LOCAL_TEST_HOSTS = setOf("localhost", "127.0.0.1", "::1")
    }
}

private fun isUnexpectedApkContentType(contentType: String): Boolean {
    val normalized = contentType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return normalized.startsWith("text/") ||
        normalized == "application/json" ||
        normalized == "application/xml" ||
        normalized.endsWith("+json") ||
        normalized.endsWith("+xml")
}

private fun normalizeSha256(raw: String?): String? {
    val value = raw?.trim()?.removePrefix("sha256:")?.removePrefix("SHA256:")?.lowercase(Locale.ROOT)
        ?: return null
    return value.takeIf { it.length == 64 && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
}

private fun ByteArray.toHexLower(): String {
    val digits = "0123456789abcdef"
    val out = CharArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt() and 0xFF
        out[i * 2] = digits[v ushr 4]
        out[i * 2 + 1] = digits[v and 0x0F]
    }
    return String(out)
}

private fun HttpException.toGitHubApiException(): ApiException {
    val response = response()
    val headers = response?.headers()
    return mapGitHubHttpError(
        code = code(),
        retryAfterHeader = headers?.get("Retry-After"),
        rateLimitRemainingHeader = headers?.get("X-RateLimit-Remaining"),
        rateLimitResetHeader = headers?.get("X-RateLimit-Reset"),
        bodyMessage = response?.errorBody().readErrorMessage(GITHUB_ERROR_FIELDS),
    )
}

internal fun mapGitHubHttpError(
    code: Int,
    retryAfterHeader: String?,
    rateLimitRemainingHeader: String?,
    rateLimitResetHeader: String?,
    bodyMessage: String?,
    nowEpochSeconds: Long = System.currentTimeMillis() / 1000L,
): ApiException {
    // GitHub's unauthenticated REST API reports primary rate-limit exhaustion
    // with HTTP 403 + `X-RateLimit-Remaining: 0` (or `429` for secondary limits).
    // Recognising both avoids misreporting shared-proxy rate limits as generic errors.
    val isRateLimited = code == 429 || (
        code == 403 && (
            rateLimitRemainingHeader?.trim() == "0" ||
                bodyMessage?.contains("rate limit", ignoreCase = true) == true
            )
        )
    if (isRateLimited) {
        val retryAfterSeconds = parseRetryAfterSeconds(retryAfterHeader)
            ?: rateLimitResetHeader?.trim()?.toLongOrNull()
                ?.takeIf { it > 0L }
                ?.let { reset ->
                    (reset - nowEpochSeconds).coerceAtLeast(1L)
                }
        return ApiException.RateLimited(
            retryAfterSeconds = retryAfterSeconds,
            message = bodyMessage ?: "GitHub rate limit exceeded ($code)",
        )
    }

    return when (code) {
        401, 403 -> ApiException.Unauthorized(
            code = code,
            message = bodyMessage ?: "GitHub access denied ($code)",
        )

        404 -> ApiException.NotFound(bodyMessage ?: "Release or asset not found (404)")
        in 500..599 -> ApiException.Server(code, bodyMessage ?: "GitHub server error ($code)")
        else -> ApiException.BadRequest(code, bodyMessage ?: "Request failed ($code)")
    }
}

private val GITHUB_ERROR_FIELDS = listOf("message", "error")
