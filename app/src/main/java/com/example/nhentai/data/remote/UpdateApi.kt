package com.example.nhentai.data.remote

import com.example.nhentai.data.remote.dto.GitHubReleaseDto
import com.example.nhentai.data.remote.dto.UpdateManifestDto
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.Path
import retrofit2.http.Url

/**
 * GitHub endpoints that answer "is there a newer release?".
 *
 * A separate interface from [NhentaiApi] because it is a different service on a
 * different host, with its own base URL, its own rate limiting and its own auth
 * rules. Folding it into the nhentai interface would put two unrelated hosts
 * behind one Retrofit instance, and the per-route budget table in
 * `RateLimitRegistry` would then describe traffic it cannot see.
 *
 * Primary checks read `update.json` via `github.com/.../releases/latest/download`
 * (which redirects to `objects.githubusercontent.com` without consuming
 * `api.github.com`'s 60 req/hr unauthenticated IP quota, crucial for users
 * sharing VPN/proxy exit IPs). [getLatestRelease] remains as a fallback when a
 * release does not yet carry `update.json`.
 */
interface UpdateApi {

    /**
     * Static update manifest attached to the latest published release.
     *
     * Uses `@Url` so Retrofit bypasses [BASE_URL] (`api.github.com`) and fetches
     * from `github.com` / `objects.githubusercontent.com` while still sharing the
     * media client's proxy, connection pool, and converter.
     */
    @GET
    suspend fun getUpdateManifest(
        @Url url: String,
        @Header("Accept") accept: String = MANIFEST_ACCEPT,
    ): UpdateManifestDto

    /**
     * The latest published release from GitHub's REST API (fallback path).
     *
     * `Accept` pins the API version. GitHub's default is v3 today, but they ask
     * clients to state it so a future default change cannot alter the payload
     * shape underneath a build that has already shipped.
     */
    @GET("repos/{owner}/{repo}/releases/latest")
    suspend fun getLatestRelease(
        @Path("owner") owner: String,
        @Path("repo") repo: String,
        @Header("Accept") accept: String = API_VERSION,
    ): GitHubReleaseDto

    companion object {
        const val API_VERSION = "application/vnd.github+json"
        const val MANIFEST_ACCEPT = "application/json"

        /**
         * Base URL for the REST API fallback service.
         *
         * The trailing slash is required by Retrofit; the path above is relative
         * to it.
         */
        const val BASE_URL = "https://api.github.com/"

        /** Repository the update check reads from. */
        const val REPO_OWNER = "Teacherhand123"
        const val REPO_NAME = "nhentaiApp"

        const val MANIFEST_FILE_NAME = "update.json"

        /**
         * Latest release asset shortcut on `github.com`. Redirects directly to the
         * newest non-draft, non-prerelease download asset without hitting `api.github.com`.
         */
        const val LATEST_MANIFEST_URL =
            "https://github.com/$REPO_OWNER/$REPO_NAME/releases/latest/download/$MANIFEST_FILE_NAME"
    }
}
