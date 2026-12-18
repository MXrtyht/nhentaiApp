package com.example.nhentai.di

import android.util.Log
import com.example.nhentai.BuildConfig
import com.example.nhentai.data.local.TokenProvider
import com.example.nhentai.data.remote.NhentaiApi
import com.example.nhentai.data.remote.SoutubotApi
import com.example.nhentai.data.remote.UpdateApi
import com.example.nhentai.data.remote.interceptor.AuthInterceptor
import com.example.nhentai.data.remote.interceptor.RateLimitInterceptor
import com.example.nhentai.data.remote.interceptor.RetryBackoffInterceptor
import com.example.nhentai.data.remote.interceptor.SoutubotHeadersInterceptor
import com.example.nhentai.data.remote.interceptor.TokenRefreshInterceptor
import com.example.nhentai.data.repository.AuthRepositoryImpl
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.EventListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit
import javax.inject.Named
import javax.inject.Singleton

/**
 * Network layer wiring.
 *
 * Interceptor order matters and is not arbitrary -- see the comments on each
 * `addInterceptor` call.
 */
@Module
@InstallIn(SingletonComponent::class)
object NetworkModule {

    private const val TIMEOUT_SECONDS = 30L
    private const val CONNECTION_POOL_MAX_IDLE = 5
    private const val CONNECTION_POOL_KEEP_ALIVE_SECONDS = 75L

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        isLenient = true
        encodeDefaults = true
    }

    @Provides
    @Singleton
    @Named("baseUrl")
    fun provideBaseUrl(): String = BuildConfig.BASE_URL

    private fun createLoggingInterceptor(): HttpLoggingInterceptor = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG) {
            HttpLoggingInterceptor.Level.BASIC
        } else {
            HttpLoggingInterceptor.Level.NONE
        }
    }

    private val retryBackoffInterceptor = RetryBackoffInterceptor { request, attempt, delayMs, reason ->
        Log.d(
            "RetryBackoff",
            "retry $attempt ${request.method} ${request.url.encodedPath} " +
                "in ${delayMs}ms ($reason)",
        )
    }

    /**
     * Shared root HTTP client owning the connection pool, dispatcher, timeouts,
     * and system proxy configuration, without any nhentai-API-specific
     * interceptors. Derived clients use [OkHttpClient.newBuilder] so they share
     * the same underlying pool and threads.
     */
    @Provides
    @Singleton
    @Named("baseHttp")
    fun provideBaseOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(
            ConnectionPool(
                maxIdleConnections = CONNECTION_POOL_MAX_IDLE,
                keepAliveDuration = CONNECTION_POOL_KEEP_ALIVE_SECONDS,
                timeUnit = TimeUnit.SECONDS,
            ),
        )
        .eventListenerFactory(retryBackoffInterceptor.eventListenerFactory)
        .connectTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    /**
     * Client for non-API HTTP traffic (image CDNs, page downloads, GitHub update
     * checks and APK downloads). Shares [baseClient]'s connection pool and proxy
     * configuration, attaches the mandatory `User-Agent`, and retries transient
     * failures — without leaking nhentai `Authorization` headers or polluting
     * [com.example.nhentai.data.remote.interceptor.RateLimitRegistry] with CDN image paths or GitHub routes.
     */
    @Provides
    @Singleton
    @Named("mediaHttp")
    fun provideMediaOkHttpClient(
        @Named("baseHttp") baseClient: OkHttpClient,
    ): OkHttpClient = baseClient.newBuilder()
        .addInterceptor { chain ->
            val original = chain.request()
            val request = if (original.header("User-Agent") == null) {
                original.newBuilder()
                    .header("User-Agent", BuildConfig.USER_AGENT)
                    .build()
            } else {
                original
            }
            chain.proceed(request)
        }
        .addInterceptor(retryBackoffInterceptor)
        .addInterceptor(createLoggingInterceptor())
        .build()

    @Provides
    @Singleton
    fun provideOkHttpClient(
        @Named("baseHttp") baseClient: OkHttpClient,
        tokenProvider: TokenProvider,
        // Lazy, not direct: the repository needs this client to make its own
        // requests, so injecting it eagerly would form a cycle. Nothing touches
        // the repository until a 401 actually asks for a refresh.
        authRepository: Lazy<AuthRepositoryImpl>,
    ): OkHttpClient {
        // Whether the budgets are the authenticated ones is decided per request
        // rather than once: a user can sign in or out while the app is running.
        val isAuthenticated: () -> Boolean = { tokenProvider.hasToken() }

        val rateLimitInterceptor = RateLimitInterceptor(
            isAuthenticated = isAuthenticated,
            onThrottled = { path, waitedMs ->
                Log.d("RateLimit", "throttled $path for ${waitedMs}ms")
            },
        )
        // Compose both listener factories so setting the rate limiter's listener
        // does not replace RetryBackoffInterceptor's cancellation hook from baseClient.
        val baseListenerFactory = baseClient.eventListenerFactory
        val rateLimitListenerFactory = rateLimitInterceptor.eventListenerFactory
        val compositeEventListenerFactory = EventListener.Factory { call ->
            val baseListener = baseListenerFactory.create(call)
            val rateLimitListener = rateLimitListenerFactory.create(call)
            object : EventListener() {
                override fun canceled(call: Call) {
                    baseListener.canceled(call)
                    rateLimitListener.canceled(call)
                }
            }
        }

        return baseClient.newBuilder()
            .eventListenerFactory(compositeEventListenerFactory)
            // Outermost: attach headers once, before anything can retry. A retry
            // re-runs the inner chain, so without this ordering each attempt would
            // re-derive headers and the retried request would look unauthenticated.
            .addInterceptor(
                AuthInterceptor(
                    userAgent = BuildConfig.USER_AGENT,
                    accessToken = { tokenProvider.current() },
                ),
            )
            // Inside the header interceptor so a retried request still gets its
            // headers.
            //
            // Note this sits *outside* the rate limiter, so its retry does pass
            // through `RateLimitInterceptor` a second time and does spend a second
            // slot. That is deliberate: the two attempts are two requests leaving
            // the device, and pacing them as one would let a token refresh double
            // the rate the server sees. The comment here previously claimed the
            // opposite.
            .addInterceptor(
                TokenRefreshInterceptor(
                    hasUserToken = { tokenProvider.hasToken() },
                    refresh = { failedAccessToken ->
                        // Blocking deliberately: interceptors run off the main
                        // thread and the request cannot proceed until the new
                        // token exists.
                        runBlocking {
                            authRepository.get()
                                .refreshTokens(failedAccessToken)
                                .getOrNull()
                                ?.accessToken
                        }
                    },
                ),
            )
            // Paces requests so the per-route budgets are respected before the
            // server has to reject anything.
            .addInterceptor(rateLimitInterceptor)
            // Innermost of the three: retries the actual network call with
            // backoff, including honouring `Retry-After` on 429.
            .addInterceptor(retryBackoffInterceptor)
            .addInterceptor(createLoggingInterceptor())
            .build()
    }

    @Provides
    @Singleton
    fun provideRetrofit(
        client: OkHttpClient,
        json: Json,
        @Named("baseUrl") baseUrl: String,
    ): Retrofit = Retrofit.Builder()
        .baseUrl(baseUrl)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides
    @Singleton
    fun provideNhentaiApi(retrofit: Retrofit): NhentaiApi = retrofit.create(NhentaiApi::class.java)

    /**
     * Retrofit for GitHub, kept separate from the nhentai one.
     *
     * Uses `@Named("mediaHttp")` so it shares the connection pool, proxy settings,
     * `User-Agent`, and retry policy without attaching nhentai's
     * `Authorization: User <token>` header or hitting nhentai's [RateLimitInterceptor].
     */
    @Provides
    @Singleton
    @Named("updateRetrofit")
    fun provideUpdateRetrofit(
        @Named("mediaHttp") client: OkHttpClient,
        json: Json,
    ): Retrofit = Retrofit.Builder()
        .baseUrl(UpdateApi.BASE_URL)
        .client(client)
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides
    @Singleton
    fun provideUpdateApi(@Named("updateRetrofit") retrofit: Retrofit): UpdateApi =
        retrofit.create(UpdateApi::class.java)

    @Provides
    @Singleton
    @Named("updateManifestUrl")
    fun provideUpdateManifestUrl(): String = UpdateApi.LATEST_MANIFEST_URL

    /**
     * Retrofit for soutubot.moe reverse image search.
     *
     * Derived from `@Named("baseHttp")` so it shares the connection pool and
     * proxy settings, but uses its own browser-style header interceptor instead of
     * nhentai's `User-Agent`, auth headers or [RateLimitInterceptor].
     */
    @Provides
    @Singleton
    @Named("soutubotRetrofit")
    fun provideSoutubotRetrofit(
        @Named("baseHttp") client: OkHttpClient,
        json: Json,
    ): Retrofit = Retrofit.Builder()
        .baseUrl(SoutubotApi.BASE_URL)
        .client(
            client.newBuilder()
                .addInterceptor(SoutubotHeadersInterceptor)
                .addInterceptor(retryBackoffInterceptor)
                .addInterceptor(createLoggingInterceptor())
                .build(),
        )
        .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
        .build()

    @Provides
    @Singleton
    fun provideSoutubotApi(@Named("soutubotRetrofit") retrofit: Retrofit): SoutubotApi =
        retrofit.create(SoutubotApi::class.java)
}
