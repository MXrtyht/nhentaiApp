package com.example.nhentai.data.download

import android.util.Log
import com.example.nhentai.BuildConfig
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Answers "can this device actually reach the server?", quickly.
 *
 * # Why this exists
 *
 * Android's network constraints only report that an interface is up, which is not
 * the same question as "can anything get through". A radio that is on with no
 * upstream, a captive portal, a dead Wi-Fi uplink and a proxy that stopped
 * listening all satisfy every constraint the system offers, and all four produce
 * nothing but failed requests.
 *
 * WorkManager cannot tell them apart, so it lets the worker run and the worker
 * fails every page. Asking the server directly, once and cheaply, converts that
 * into a single clear answer: there is no route right now. Which of the four it
 * is does not change anything the app does about it -- and the app cannot tell
 * them apart anyway. All it ever sees is an [java.io.IOException] from the same
 * family, which is exactly what [isConnectivityFailure] exists to recognise.
 *
 * It also makes retrying cheap to reason about: a failure that will not fix
 * itself is not worth a retry budget.
 *
 * # Why the probe has its own client
 *
 * It must not retry, and the reason is the question being asked, not the network
 * it happens to be running on. "Can I reach the server?" is answered by the first
 * attempt; a second attempt against the same dead route returns the same answer,
 * only later. `RetryBackoffInterceptor` sits in the app's chain and treats `HEAD`
 * as idempotent, so a probe built on the shared client was retried three times
 * with backoff -- five seconds apiece, sixteen in total, for an answer that was
 * available after the first.
 *
 * OkHttp has no API for removing an interceptor, so the probe derives directly
 * from `@Named("baseHttp")` (which carries no interceptors), sharing its
 * connection pool, dispatcher and proxy while disabling connection-failure
 * retries and applying short timeouts. Page downloads derive from
 * `@Named("baseHttp")` with `User-Agent` and shorter timeouts (without
 * `RetryBackoffInterceptor`), because `MangaDownloadWorker.fetchWithRetry`
 * already owns the 3-attempt retry budget and checks `isStopped` cleanly
 * between attempts.
 */
@Singleton
class ServerReachability @Inject constructor(
    @Named("baseHttp") baseClient: OkHttpClient,
    /**
     * The same base URL every other request uses.
     *
     * This used to be a hard-coded `https://nhentai.net/favicon.ico`, which
     * quietly defeated `NHENTAI_BASE_URL`: pointing the build at a mock server or
     * a local tunnel moved the API but left the probe aimed at the live host. The
     * probe would then fail while the API was perfectly reachable, and because a
     * failed probe refuses the download outright, the result was a download that
     * could not be started for no visible reason.
     *
     * Taking the value from the graph keeps the probe on whatever host the rest of
     * the app is talking to, including a proxy that only forwards that one.
     */
    @Named("baseUrl") baseUrl: String,
) {

    /**
     * For the probe: derived from `@Named("baseHttp")` so it shares the
     * connection pool, dispatcher, and proxy settings while carrying zero
     * interceptors and disabling connection-failure retries.
     */
    private val probeClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(PROBE_CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(PROBE_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .callTimeout(PROBE_CALL_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    /**
     * For page downloads: derived from `@Named("baseHttp")` with `User-Agent`
     * and shorter timeouts so it shares the connection pool without stacking
     * `RetryBackoffInterceptor` on top of `MangaDownloadWorker.fetchWithRetry`,
     * or attaching API credentials / polluting `RateLimitRegistry`.
     */
    private val pageClient: OkHttpClient = baseClient.newBuilder()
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
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .build()

    /**
     * A cheap, unauthenticated resource on the configured host.
     *
     * `favicon.ico` is the choice: the server always has one, it needs no
     * credentials, and a `HEAD` for it costs nothing when the connection works.
     * `trimEnd('/')` because the configured value conventionally ends in a slash
     * (`https://nhentai.net/`) while the append below supplies its own.
     */
    private val probeUrl: String = baseUrl.trimEnd('/') + "/favicon.ico"

    private val lastProbe = AtomicReference<CachedProbe?>(null)

    private data class CachedProbe(
        val reachable: Boolean,
        val checkedAtNanos: Long,
    )

    /**
     * True when the server answers at all within [PROBE_CALL_TIMEOUT_SECONDS].
     *
     * Deliberately tolerant of the answer and intolerant of silence: any HTTP
     * status means the route exists, including 4xx and 5xx, and those are handled
     * by the ordinary retry path once a real request is made. Only the absence of
     * any response returns false -- whatever the cause, since no cause is
     * distinguishable from here and none changes what happens next.
     *
     * Results are cached briefly ([CACHE_TTL_NANOS]) so a repository pre-check
     * followed immediately by the worker starting (or rapid taps on Download)
     * do not fire redundant `HEAD /favicon.ico` probes back to back.
     *
     * Blocking, so it belongs on a background dispatcher.
     */
    fun isReachable(): Boolean {
        val now = System.nanoTime()
        lastProbe.get()?.let { cached ->
            if (now - cached.checkedAtNanos in 0L until CACHE_TTL_NANOS) {
                return cached.reachable
            }
        }

        val reachable = try {
            val request = Request.Builder()
                .url(probeUrl)
                .head()
                .build()
            val startedAt = System.nanoTime()
            probeClient.newCall(request).execute().use { response ->
                Log.d(
                    TAG,
                    "probe answered ${response.code} in " +
                        "${TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)}ms",
                )
            }
            true
        } catch (e: IOException) {
            Log.d(TAG, "probe failed: ${e.message}")
            // Anything that is not a route failure (an unexpected exception type) is
            // treated as reachable, so an unfamiliar error surfaces through the normal
            // path instead of being silently swallowed here.
            !e.isConnectivityFailure()
        }

        lastProbe.set(CachedProbe(reachable = reachable, checkedAtNanos = System.nanoTime()))
        return reachable
    }

    /** The client used for fetching pages: same proxy and pool, shorter timeouts, single-layer retry in worker. */
    fun downloadClient(): OkHttpClient = pageClient

    private companion object {
        const val TAG = "ServerReachability"
        const val PROBE_CONNECT_TIMEOUT_SECONDS = 5L
        const val PROBE_READ_TIMEOUT_SECONDS = 5L
        const val PROBE_CALL_TIMEOUT_SECONDS = 8L
        const val CONNECT_TIMEOUT_SECONDS = 5L
        const val READ_TIMEOUT_SECONDS = 20L
        val CACHE_TTL_NANOS = TimeUnit.SECONDS.toNanos(5L)
    }
}
