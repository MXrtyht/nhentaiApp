package com.example.nhentai.data.remote.interceptor

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

/**
 * Parses a numeric `Retry-After` delta-seconds header into milliseconds without
 * overflowing on huge server values. Returns `Long.MAX_VALUE` when the value
 * would overflow so callers treat it as exceeding their wait cap.
 */
internal fun parseRetryAfterMillis(rawHeader: String?): Long? {
    val seconds = rawHeader?.trim()?.toLongOrNull() ?: return null
    if (seconds <= 0L) return 0L
    if (seconds > Long.MAX_VALUE / 1_000L) return Long.MAX_VALUE
    return seconds * 1_000L
}

/**
 * Retries transient failures with exponential backoff.
 *
 * Two kinds of failure are worth retrying and they need different treatment:
 *
 * - `429 Too Many Requests` — the server has stated when to come back, in
 *   `Retry-After`. Honouring that exactly is both polite and the fastest way to
 *   get a result; guessing a backoff here would either hammer the endpoint or
 *   wait far longer than necessary.
 * - `5xx` / connection failures — nothing is known, so back off exponentially
 *   with jitter so that a burst of parallel calls does not resynchronise into
 *   another burst when they all wake up together.
 *
 * Only idempotent methods are retried. Replaying a `POST` could create a second
 * comment or a second favorite, and the API offers no idempotency key.
 */
internal class RetryBackoffInterceptor(
    private val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    private val baseDelayMillis: Long = DEFAULT_BASE_DELAY_MILLIS,
    private val maxDelayMillis: Long = DEFAULT_MAX_DELAY_MILLIS,
    /** Invoked before each retry, for logging. */
    private val onRetry: (request: Request, attempt: Int, delayMillis: Long, reason: String) -> Unit =
        { _, _, _, _ -> },
) : Interceptor {

    private val pendingWaits = ConcurrentHashMap<Call, CountDownLatch>()

    private val cancelListener = object : EventListener() {
        override fun canceled(call: Call) {
            pendingWaits[call]?.countDown()
        }
    }

    /**
     * Attach to [okhttp3.OkHttpClient.Builder.eventListenerFactory] so calls
     * cancelled mid-backoff wake their waiting thread immediately instead of
     * sleeping until the delay expires.
     */
    val eventListenerFactory: EventListener.Factory = EventListener.Factory { cancelListener }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        var attempt = 0

        while (true) {
            attempt++

            val response = try {
                chain.proceed(request)
            } catch (e: IOException) {
                // Never log or back off when the caller has already cancelled the call.
                if (chain.call().isCanceled() || !request.isIdempotent() || attempt >= maxAttempts) {
                    throw e
                }
                val delay = backoffDelay(attempt)
                onRetry(request, attempt, delay, "IO ${e.javaClass.simpleName}")
                sleepOrThrow(chain, delay)
                continue
            }

            if (!shouldRetry(response)) return response

            val code = response.code
            // Raw value first: a wait beyond the cap means "do not retry", and
            // clamping before the check would silently turn a ten-minute ask
            // into a sixty-second sleep followed by the same rejection.
            val retryAfterMillis = response.retryAfterMillis()
            val delay = retryAfterMillis ?: backoffDelay(attempt)

            if (chain.call().isCanceled() ||
                attempt >= maxAttempts ||
                (retryAfterMillis != null && retryAfterMillis > MAX_RETRY_AFTER_MILLIS)
            ) {
                // Out of attempts, or the server asked for a longer wait than a
                // user would sit through: hand the response back so the real
                // status and body reach the caller instead of being swallowed by
                // another wait.
                return response
            }

            // The body must be released before the connection can be reused for
            // the retry; the status and headers have already been captured.
            response.close()

            onRetry(request, attempt, delay, "HTTP $code")
            sleepOrThrow(chain, delay)
        }
    }

    private fun shouldRetry(response: Response): Boolean {
        if (!response.request.isIdempotent()) return false
        return response.code == 429 || response.code in 500..599
    }

    /**
     * Exponential backoff with full jitter.
     *
     * Full jitter (`random` over the whole interval) rather than a fixed delay
     * matters when the reader screen fetches several images at once — without it
     * they all retry on the same tick forever.
     */
    private fun backoffDelay(attempt: Int): Long {
        val exponential = baseDelayMillis shl (attempt - 1).coerceIn(0, 16)
        val capped = min(exponential, maxDelayMillis)
        return Random.nextLong(capped / 2, capped + 1)
    }

    /**
     * Sleeps for [delayMillis] using a per-call [CountDownLatch] that is counted
     * down by [cancelListener] as soon as [Call.cancel] is invoked.
     */
    private fun sleepOrThrow(chain: Interceptor.Chain, delayMillis: Long) {
        val call = chain.call()
        if (call.isCanceled()) throw IOException("Call cancelled during backoff")
        if (delayMillis <= 0L) return

        val latch = CountDownLatch(1)
        pendingWaits[call] = latch
        try {
            if (call.isCanceled()) throw IOException("Call cancelled during backoff")
            try {
                latch.await(delayMillis, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted during backoff", e)
            }
            if (call.isCanceled()) throw IOException("Call cancelled during backoff")
        } finally {
            pendingWaits.remove(call, latch)
        }
    }

    /**
     * `Retry-After` is either delta-seconds or an HTTP-date; only the numeric
     * form is handled, which is what this API sends.
     *
     * Returned unclamped so the caller can tell "wait a moment" from "come back
     * much later"; the decision to give up lives in [intercept].
     */
    private fun Response.retryAfterMillis(): Long? =
        parseRetryAfterMillis(header("Retry-After"))

    private fun Request.isIdempotent(): Boolean = when (method) {
        "GET", "HEAD", "OPTIONS", "PUT", "DELETE" -> true
        else -> false
    }

    private companion object {
        const val DEFAULT_MAX_ATTEMPTS = 3
        const val DEFAULT_BASE_DELAY_MILLIS = 500L
        const val DEFAULT_MAX_DELAY_MILLIS = 30_000L
        const val MAX_RETRY_AFTER_MILLIS = 60_000L
    }
}
