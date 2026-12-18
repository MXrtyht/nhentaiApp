package com.example.nhentai.data.remote.interceptor

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Client-side throttling, one budget per endpoint.
 *
 * The nhentai API meters each route separately and the numbers are small enough
 * that a normal screen can exhaust one of them without noticing: `/search` is
 * 10/min and the listing endpoints are 15/min, anonymously. Firing requests as
 * fast as the user taps therefore breaks the app on its own first launch, and
 * the only feedback is a `429` that arrives after the fact.
 *
 * So requests are paced here, before they leave. Each route keeps a sliding
 * window of recent call timestamps; when the window is full the call waits for
 * the oldest one to age out. That is strictly better than reacting to `429`s:
 * the user never sees a rate-limit error for traffic the app knew was coming.
 *
 * ## Why blocking is acceptable
 *
 * OkHttp runs interceptors on its own dispatcher thread, never the main thread,
 * so waiting here stalls one background thread rather than the UI. Calls are
 * still executed concurrently -- the lock is held only to update the window,
 * not during the wait.
 *
 * The wait is bounded by [MAX_WAIT_MILLIS], and in practice it is usually
 * skipped entirely rather than served. This is *not* a limit on how long the
 * server may take to answer -- that is OkHttp's own 30-second read timeout; see
 * `NetworkModule`. This bounds only time spent queueing locally before the
 * request is sent.
 *
 * ## Why the cap almost never applies
 *
 * An exhausted budget reports a wait close to the whole window, because what has
 * to leave the window is the oldest timestamp in it. For a one-minute route
 * that is tens of seconds -- well past [MAX_WAIT_MILLIS] -- so the request is
 * released immediately and the server decides. The cap only comes into play for
 * a wait short enough to be worth serving but long enough to exceed the ceiling,
 * which is rare.
 *
 * A few routes -- `/auth/register` at three an hour -- have a slot wait of many
 * minutes, which is the same case in its extreme form. Holding one of those for
 * eight seconds and then sending it anyway would be the worst of both: the user
 * waited, and the request is refused regardless. Those are released immediately
 * too, and the server's own answer reaches the caller sooner. See
 * [isBeyondPacing].
 */
internal class RateLimitInterceptor(
    /** Whether requests carry credentials, which roughly doubles the budgets. */
    private val isAuthenticated: () -> Boolean,
    /** Invoked when a call has to wait, for logging/metrics. */
    private val onThrottled: (path: String, waitedMillis: Long) -> Unit = { _, _ -> },
) : Interceptor {

    /** Per-route sliding windows. Keyed by the normalised path. */
    private val windows = ConcurrentHashMap<String, SlidingWindow>()

    /** Latches for in-flight waits so [EventListener.canceled] can wake them immediately. */
    private val pendingWaits = ConcurrentHashMap<Call, CountDownLatch>()

    private val cancelListener = object : EventListener() {
        override fun canceled(call: Call) {
            pendingWaits[call]?.countDown()
        }
    }

    /**
     * Wire onto the OkHttpClient (composed with any existing listener factory) so
     * cancelling a call wakes a thread sleeping inside [awaitSlot] immediately.
     */
    val eventListenerFactory: EventListener.Factory = EventListener.Factory { cancelListener }

    override fun intercept(chain: Interceptor.Chain): Response {
        val call = chain.call()
        if (call.isCanceled()) {
            throw IOException("Call cancelled while waiting for rate limit")
        }

        val request = chain.request()
        val path = RateLimitRegistry.normalize(request.url.encodedPath)
        val rule = RateLimitRegistry.ruleFor(path, isAuthenticated())

        // The callback is invoked *before* waiting, not after: a caller watching
        // for throttle events (a spinner, a log, a test) needs to know the wait
        // is happening while it happens, not once it is over.
        val waited = awaitSlot(call, path, rule, onWaitStart = { millis ->
            onThrottled(path, millis)
        })
        check(waited >= 0)

        return chain.proceed(request)
    }

    /**
     * Reserves a slot, waiting if the budget is spent.
     *
     * [MAX_WAIT_MILLIS] bounds the *total* time spent waiting, not each sleep. A
     * route whose window is a full minute can need several successive waits to
     * see a slot free up, and recursing without a shared ceiling would let one
     * request block for the whole window.
     *
     * @return how long the caller waited, in milliseconds.
     */
    private fun awaitSlot(
        call: Call,
        path: String,
        rule: RateLimitRule,
        onWaitStart: (Long) -> Unit,
    ): Long {
        val window = windows.getOrPut(path) { SlidingWindow(rule) }
        window.updateRule(rule)

        var waitedTotal = 0L
        var notified = false

        while (true) {
            if (call.isCanceled()) {
                throw IOException("Call cancelled while waiting for rate limit")
            }

            val waitMillis = window.reserve()
            if (waitMillis <= 0L) return waitedTotal

            // A route whose slot is further away than the cap can bridge is not
            // paced at all -- see [isBeyondPacing] for why that beats a partial
            // wait. Checked before `onWaitStart` so observers are not told about
            // backpressure that never happened.
            if (isBeyondPacing(waitMillis)) return waitedTotal

            // Told before sleeping, so observers see the throttle as it starts.
            if (!notified) {
                onWaitStart(waitMillis)
                notified = true
            }

            val remainingBudget = MAX_WAIT_MILLIS - waitedTotal
            if (remainingBudget <= 0L) {
                // Waited long enough. The request goes out anyway: the retry
                // interceptor handles the 429 if the server disagrees.
                return waitedTotal
            }

            val slice = waitMillis.coerceAtMost(remainingBudget)
            sleepOrThrow(call, slice)
            waitedTotal += slice
        }
    }

    /**
     * Waits up to [delayMillis] using a latch woken by [cancelListener]. Restores
     * the thread interrupt flag and fails fast with [IOException] on cancellation
     * or interruption.
     */
    internal fun sleepOrThrow(call: Call, delayMillis: Long) {
        if (call.isCanceled()) {
            throw IOException("Call cancelled while waiting for rate limit")
        }
        if (delayMillis <= 0L) return

        val latch = CountDownLatch(1)
        pendingWaits[call] = latch
        try {
            // Re-check after registering to avoid missing a cancel racing with map insertion.
            if (call.isCanceled()) {
                throw IOException("Call cancelled while waiting for rate limit")
            }
            try {
                latch.await(delayMillis, TimeUnit.MILLISECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while waiting for rate limit", e)
            }
            if (call.isCanceled()) {
                throw IOException("Call cancelled while waiting for rate limit")
            }
        } finally {
            pendingWaits.remove(call, latch)
        }
    }

    /**
     * True when waiting is pointless because the cap would expire first.
     *
     * The threshold is the cap itself, so no wait is ever partly served: a wait
     * longer than eight seconds is not started at all, rather than served for
     * eight seconds and then abandoned. That is deliberate given how this app
     * reaches the API. Most traffic goes through a proxy, and a proxy that drops
     * mid-session is the common failure here -- not a server that is politely
     * asking for less traffic. Holding a request for eight seconds to buy a
     * slightly slower burst is a bad trade when the more likely outcome is that
     * the connection fails anyway: the user waits and still gets an error.
     * Releasing at once surfaces the real result sooner.
     *
     * The practical effect is that this interceptor only smooths bursts it can
     * absorb entirely. A window that has to refill before a slot opens reports a
     * wait close to the whole window, which is well past the cap, so in practice
     * an exhausted budget means the request goes out and the server decides.
     * `RetryBackoffInterceptor` is what handles that answer.
     */
    private fun isBeyondPacing(waitMillis: Long): Boolean =
        waitMillis > MAX_WAIT_MILLIS

    private companion object {
        /**
         * The longest this interceptor will hold a request back.
         *
         * Also the point past which it declines to wait at all: a wait it cannot
         * see through is not started. See [isBeyondPacing].
         */
        const val MAX_WAIT_MILLIS = 8_000L
    }
}

/**
 * A sliding window of request timestamps for one route.
 *
 * Timestamps older than the window are pruned lazily on every access, which
 * keeps memory bounded at `permits` entries per route without a background
 * sweeper.
 */
private class SlidingWindow(rule: RateLimitRule) {

    private val lock = Any()

    @Volatile
    private var rule: RateLimitRule = rule

    /** Ascending order; oldest first. */
    private val timestamps = ArrayDeque<Long>(rule.permits)

    fun updateRule(newRule: RateLimitRule) {
        rule = newRule
    }

    /**
     * Records a request if the budget allows, otherwise reports how long to wait.
     *
     * @return 0 when the slot was taken, otherwise the milliseconds until a slot
     *   frees up.
     */
    fun reserve(): Long = synchronized(lock) {
        val now = System.nanoTime()
        val windowNanos = TimeUnit.MILLISECONDS.toNanos(rule.windowMillis)

        // Drop everything that has aged out of the window.
        while (timestamps.isNotEmpty() && now - timestamps.first() >= windowNanos) {
            timestamps.removeFirst()
        }

        if (timestamps.size < rule.permits) {
            timestamps.addLast(now)
            return 0L
        }

        // Full: the oldest entry has to leave before another can enter.
        val oldest = timestamps.first()
        val freeAt = oldest + windowNanos
        val waitMillis = TimeUnit.NANOSECONDS.toMillis(freeAt - now) + 1
        return waitMillis.coerceAtLeast(1L)
    }
}
