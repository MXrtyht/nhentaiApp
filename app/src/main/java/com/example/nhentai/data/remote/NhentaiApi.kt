package com.example.nhentai.data.remote

import com.example.nhentai.data.remote.dto.ApiKeyCreatedDto
import com.example.nhentai.data.remote.dto.ApiKeyDto
import com.example.nhentai.data.remote.dto.AutocompleteRequestDto
import com.example.nhentai.data.remote.dto.CaptchaInfoDto
import com.example.nhentai.data.remote.dto.ConfigDto
import com.example.nhentai.data.remote.dto.CreateApiKeyRequestDto
import com.example.nhentai.data.remote.dto.FavoriteResponseDto
import com.example.nhentai.data.remote.dto.GalleryDetailDto
import com.example.nhentai.data.remote.dto.GalleryListItemDto
import com.example.nhentai.data.remote.dto.LoginRequestDto
import com.example.nhentai.data.remote.dto.LogoutRequestDto
import com.example.nhentai.data.remote.dto.PaginatedResponseDto
import com.example.nhentai.data.remote.dto.PowChallengeDto
import com.example.nhentai.data.remote.dto.RefreshRequestDto
import com.example.nhentai.data.remote.dto.RegisterRequestDto
import com.example.nhentai.data.remote.dto.SessionDto
import com.example.nhentai.data.remote.dto.SuccessDto
import com.example.nhentai.data.remote.dto.TagDto
import com.example.nhentai.data.remote.dto.TokenResponseDto
import com.example.nhentai.data.remote.dto.UserMeDto
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Retrofit bindings for the read-only surface of the nhentai v2 API.
 *
 * Every call is a suspend function so Retrofit dispatches on its own IO
 * dispatcher; repositories wrap the result in `Result` and map to domain models.
 *
 * Rate limits are enforced per endpoint by the server and are a good deal
 * tighter than one would expect — see `RateLimitInterceptor` and the notes in
 * [com.example.nhentai.data.remote.ApiException].
 */
interface NhentaiApi {

    // region configuration

    /** `GET /api/v2/config` — CDN hosts and the active announcement. */
    @GET("api/v2/config")
    suspend fun getConfig(): ConfigDto

    // endregion

    // region account

    /**
     * `GET /api/v2/user` — the caller's profile.
     *
     * Requires auth, and is the cheapest request that proves the stored user token
     * still works. (There is no configured API key to check -- see
     * [com.example.nhentai.data.remote.interceptor.AuthInterceptor].)
     */
    @GET("api/v2/user")
    suspend fun getCurrentUser(): UserMeDto

    // endregion

    // region auth

    /**
     * `GET /api/v2/pow` — the challenge a write endpoint expects.
     *
     * [action] selects a per-action difficulty (`login`, `register`, `gts_create`, ...).
     */
    @GET("api/v2/pow")
    suspend fun getPowChallenge(@Query("action") action: String): PowChallengeDto

    /** `GET /api/v2/captcha` — which captcha provider to render, and its key. */
    @GET("api/v2/captcha")
    suspend fun getCaptchaInfo(): CaptchaInfoDto

    /**
     * `POST /api/v2/auth/login` — exchange credentials for tokens.
     *
     * Guarded by proof of work and a captcha; a request missing either, or with
     * wrong credentials, fails with the same uninformative 400/401, so the UI
     * cannot distinguish the causes and must not pretend to.
     */
    @POST("api/v2/auth/login")
    suspend fun login(@Body request: LoginRequestDto): TokenResponseDto

    /** `POST /api/v2/auth/register` — create an account and receive tokens. */
    @POST("api/v2/auth/register")
    suspend fun register(@Body request: RegisterRequestDto): TokenResponseDto

    /** `POST /api/v2/auth/refresh` — swap a refresh token for a new pair. */
    @POST("api/v2/auth/refresh")
    suspend fun refresh(@Body request: RefreshRequestDto): TokenResponseDto

    /** `POST /api/v2/auth/logout` — revoke one session. */
    @POST("api/v2/auth/logout")
    suspend fun logout(@Body request: LogoutRequestDto): SuccessDto

    /** `POST /api/v2/auth/logout/all` — revoke every session for the account. */
    @POST("api/v2/auth/logout/all")
    suspend fun logoutAll(): SuccessDto

    /**
     * `GET /api/v2/auth/sessions` — the signed-in devices.
     *
     * The refresh token goes in a header, not the usual `Authorization` one: this
     * endpoint identifies the session by the refresh token rather than the access
     * token, so that a stolen access token cannot enumerate other devices.
     */
    @GET("api/v2/auth/sessions")
    suspend fun getSessions(@Header("x-refresh-token") refreshToken: String): List<SessionDto>

    /** `DELETE /api/v2/auth/sessions/{sessionId}` — sign one device out. */
    @DELETE("api/v2/auth/sessions/{session_id}")
    suspend fun revokeSession(@Path("session_id") sessionId: String): SuccessDto

    // endregion

    // region api keys

    /** `GET /api/v2/user/keys` — keys belonging to the caller. */
    @GET("api/v2/user/keys")
    suspend fun getApiKeys(): List<ApiKeyDto>

    /**
     * `POST /api/v2/user/keys` — create a key.
     *
     * The response carries the secret in plain text, and that is the only time
     * it is ever returned.
     */
    @POST("api/v2/user/keys")
    suspend fun createApiKey(@Body request: CreateApiKeyRequestDto): ApiKeyCreatedDto

    /** `DELETE /api/v2/user/keys/{keyId}` — revoke a key. */
    @DELETE("api/v2/user/keys/{key_id}")
    suspend fun revokeApiKey(@Path("key_id") keyId: String): SuccessDto

    // endregion

    // region galleries

    /** `GET /api/v2/galleries` — the catalogue. Anonymous: 15/min, authenticated: 30/min. */
    @GET("api/v2/galleries")
    suspend fun getAllGalleries(
        @Query("page") page: Int = 1,
        @Query("per_page") perPage: Int = DEFAULT_PER_PAGE,
    ): PaginatedResponseDto<GalleryListItemDto>

    /**
     * `GET /api/v2/galleries/{galleryId}` — full detail.
     *
     * @param include comma-separated subset of `comments,related,favorite,suggestions`.
     */
    @GET("api/v2/galleries/{gallery_id}")
    suspend fun getGallery(
        @Path("gallery_id") galleryId: Long,
        @Query("include") include: String = DEFAULT_INCLUDE,
    ): GalleryDetailDto

    // endregion

    // region search

    /** `GET /api/v2/search` — supports `"phrase"`, `-negation`, `artist:name`, `pages:>10`. */
    @GET("api/v2/search")
    suspend fun search(
        @Query("query") query: String,
        @Query("sort") sort: String = GallerySort.DATE.value,
        @Query("page") page: Int = 1,
    ): PaginatedResponseDto<GalleryListItemDto>

    // endregion

    // region favorites

    /** `GET /api/v2/favorites` — the current user's favorites. Requires auth. */
    @GET("api/v2/favorites")
    suspend fun getFavorites(
        @Query("q") q: String? = null,
        @Query("page") page: Int = 1,
    ): PaginatedResponseDto<GalleryListItemDto>

    /** `GET /api/v2/galleries/{galleryId}/favorite` — whether the current user favorited it. */
    @GET("api/v2/galleries/{gallery_id}/favorite")
    suspend fun getFavoriteStatus(@Path("gallery_id") galleryId: Long): FavoriteResponseDto

    /** `POST /api/v2/galleries/{galleryId}/favorite` — add to favorites. Requires auth. */
    @POST("api/v2/galleries/{gallery_id}/favorite")
    suspend fun addFavorite(@Path("gallery_id") galleryId: Long): FavoriteResponseDto

    /** `DELETE /api/v2/galleries/{galleryId}/favorite` — remove from favorites. Requires auth. */
    @DELETE("api/v2/galleries/{gallery_id}/favorite")
    suspend fun removeFavorite(@Path("gallery_id") galleryId: Long): FavoriteResponseDto

    // endregion

    // region tags

    /**
     * `POST /api/v2/tags/search` — name-prefix autocomplete.
     *
     * A `POST` for a read, because the request carries a body. The server meters it
     * on its own budget — 30/min anonymously — which is three times what `/search`
     * allows and is the reason a suggestion panel can exist at all.
     *
     * Matching is by *prefix*, not substring: `ack` finds nothing where `jack`
     * finds the artist. Ranked by usage, so the first entry for a short prefix is
     * the one with the most galleries behind it.
     *
     * An empty [AutocompleteRequestDto.query] is legal and returns the most-used
     * tags of the requested type. The app never sends it, deliberately: an empty box
     * should stay quiet rather than spend a request on an answer nobody asked for.
     */
    @POST("api/v2/tags/search")
    suspend fun searchTags(@Body request: AutocompleteRequestDto): List<TagDto>

    // endregion

    companion object {
        const val DEFAULT_PER_PAGE = 25

        /**
         * Everything the detail screen renders, in one request.
         *
         * `related` and `comments` are also available as standalone endpoints, but
         * including them here saves two round trips on every cold open — which
         * matters because the API rate-limits per endpoint.
         *
         * `suggestions` is deliberately excluded: it is only needed when the user
         * opens the tag-suggestion panel, so it stays a separate call.
         */
        const val DEFAULT_INCLUDE = "comments,related,favorite"
    }
}

/** `sort` values accepted by the gallery listing endpoints. */
enum class GallerySort(val value: String) {
    DATE("date"),
    POPULAR("popular"),
    POPULAR_TODAY("popular-today"),
    POPULAR_WEEK("popular-week"),
    POPULAR_MONTH("popular-month"),
}
