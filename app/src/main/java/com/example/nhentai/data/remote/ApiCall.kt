package com.example.nhentai.data.remote

import com.example.nhentai.data.remote.interceptor.parseRetryAfterMillis
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.ResponseBody
import retrofit2.HttpException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs a Retrofit call and folds every failure mode into [ApiException].
 *
 * Repositories use this so callers only ever deal with `Result<T>`.
 */
internal suspend fun <T> apiCall(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    // Never swallow cancellation — it must propagate to the calling scope.
    throw e
} catch (e: HttpException) {
    Result.failure(e.toApiException())
} catch (e: IOException) {
    Result.failure(ApiException.Network(e))
} catch (e: Exception) {
    Result.failure(ApiException.Serialization(e))
}

private fun HttpException.toApiException(): ApiException {
    val code = code()
    val retryAfter = parseRetryAfterSeconds(response()?.headers()?.get("Retry-After"))
    val bodyMessage = response()?.errorBody().readErrorMessage()

    return when {
        code == 429 -> ApiException.RateLimited(
            retryAfterSeconds = retryAfter,
            message = bodyMessage ?: "Rate limited, try again shortly",
        )

        // A fallback for when the server sent no `error` field. The app ships no
        // API key, so the only credential this can be about is the user's session --
        // an earlier wording told the user to check a key they have no way to see.
        code == 401 || code == 403 -> ApiException.Unauthorized(
            code = code,
            message = bodyMessage ?: "Not authorized — sign in again or check the feature flag",
        )

        code == 404 -> ApiException.NotFound(bodyMessage ?: "Not found")
        code in 500..599 -> ApiException.Server(code, bodyMessage ?: "Server error ($code)")
        else -> ApiException.BadRequest(code, bodyMessage ?: "Request failed ($code)")
    }
}

/**
 * Parses a numeric `Retry-After` delta-seconds header for user-facing display.
 *
 * Reuses [parseRetryAfterMillis] so whitespace trimming and overflow handling
 * stay consistent across the network layer. Returns `null` for blank,
 * non-numeric, non-positive, or overflowing values so callers fall back to a
 * generic rate-limit prompt instead of showing `0s` or negative waits.
 */
internal fun parseRetryAfterSeconds(rawHeader: String?): Long? =
    parseRetryAfterMillis(rawHeader)
        ?.takeIf { it > 0L && it < Long.MAX_VALUE }
        ?.div(1_000L)

/**
 * Pulls the first non-blank string value matching [jsonFields] out of a JSON
 * error body, falling back to a short raw snippet. Reads at most [maxBytes] so
 * oversized proxy or HTML error pages cannot exhaust memory. The body is
 * consumed and closed, so callers must not read it again.
 */
internal fun ResponseBody?.readErrorMessage(
    jsonFields: List<String> = DEFAULT_ERROR_FIELDS,
    maxBytes: Int = MAX_ERROR_BODY_BYTES,
): String? {
    val body = this ?: return null
    return try {
        body.use {
            val raw = it.readPrefix(maxBytes).trim()
            if (raw.isEmpty()) return null
            extractJsonErrorField(raw, jsonFields)?.take(MAX_ERROR_MESSAGE_CHARS)
                ?: raw.takeIf { !looksLikeHtml(it) }?.take(MAX_ERROR_MESSAGE_CHARS)?.ifBlank { null }
        }
    } catch (_: Exception) {
        null
    }
}

private fun ResponseBody.readPrefix(maxBytes: Int): String {
    if (maxBytes <= 0) return ""
    val charset = contentType()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8
    val buffer = ByteArray(minOf(READ_BUFFER_BYTES, maxBytes))
    val out = ByteArrayOutputStream(minOf(INITIAL_OUTPUT_BYTES, maxBytes))
    byteStream().use { input ->
        var remaining = maxBytes
        while (remaining > 0) {
            val read = input.read(buffer, 0, minOf(buffer.size, remaining))
            if (read == -1) break
            out.write(buffer, 0, read)
            remaining -= read
        }
    }
    return String(out.toByteArray(), charset)
}

private fun extractJsonErrorField(raw: String, jsonFields: List<String>): String? {
    if (jsonFields.isEmpty()) return null

    val jsonObject = runCatching { ERROR_JSON.parseToJsonElement(raw) as? JsonObject }.getOrNull()
    if (jsonObject != null) {
        for (field in jsonFields) {
            val primitive = jsonObject[field] as? JsonPrimitive
            if (primitive != null && primitive.isString) {
                val value = primitive.content.trim()
                if (value.isNotEmpty()) return value
            }
        }
    }

    // Fallback when the JSON body was truncated at maxBytes or is non-standard.
    val pattern = FALLBACK_REGEX_CACHE.computeIfAbsent(jsonFields) { fields ->
        val escapedAlternation = fields.joinToString("|") { Regex.escape(it) }
        "\"(?:$escapedAlternation)\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"".toRegex()
    }
    val rawValue = pattern.find(raw)?.groupValues?.getOrNull(1) ?: return null
    val decoded = runCatching { ERROR_JSON.decodeFromString<String>("\"$rawValue\"") }
        .getOrDefault(rawValue)
    return decoded.trim().ifEmpty { null }
}

private fun looksLikeHtml(raw: String): Boolean =
    raw.startsWith("<!doctype", ignoreCase = true) ||
        raw.startsWith("<html", ignoreCase = true)

private const val MAX_ERROR_BODY_BYTES = 16 * 1024
private const val MAX_ERROR_MESSAGE_CHARS = 200
private const val READ_BUFFER_BYTES = 4 * 1024
private const val INITIAL_OUTPUT_BYTES = 1024
private val DEFAULT_ERROR_FIELDS = listOf("error")
private val FALLBACK_REGEX_CACHE = ConcurrentHashMap<List<String>, Regex>()
private val ERROR_JSON = Json {
    ignoreUnknownKeys = true
    isLenient = true
}
