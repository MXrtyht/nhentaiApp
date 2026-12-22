package com.example.nhentai.data.local

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import javax.inject.Inject
import javax.inject.Singleton

/**
 * In-memory mirror of the current access token.
 *
 * OkHttp interceptors run on arbitrary threads and cannot suspend, so they need a
 * non-suspending way to read the token. Reading DataStore synchronously is not
 * possible, and caching the value per interceptor would go stale on the first
 * sign-in.
 *
 * So the store's flow is followed once, at process start, into a volatile field
 * that `current()` hands out. The only reader is the interceptor, and the only
 * writer is the collector below -- both single-purpose, which is what keeps this
 * from becoming a general-purpose cache.
 */
@Singleton
class TokenProvider @Inject constructor(
    private val tokenStore: AuthTokenStore,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var cached: String? = null

    init {
        tokenStore.tokens
            .onEach { pair -> cached = pair?.accessToken }
            .catch { throwable ->
                Log.w(TAG, "token observation failed", throwable)
            }
            .launchIn(scope)
    }

    /** Current access token, or null when signed out. Safe from any thread. */
    fun current(): String? = cached

    /** True when a user token is present. */
    fun hasToken(): Boolean = cached != null

    private companion object {
        const val TAG = "TokenProvider"
    }
}
