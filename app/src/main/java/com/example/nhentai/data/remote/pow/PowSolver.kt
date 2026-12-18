package com.example.nhentai.data.remote.pow

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Solves the proof-of-work challenge that guards the write endpoints
 * (`/auth/login`, `/auth/register`, tag suggestions, votes).
 *
 * # The scheme
 *
 * `GET /api/v2/pow?action=xxx` hands back a random `challenge` and an integer
 * `difficulty`. A nonce is valid when
 *
 * ```
 * SHA-256(challenge + nonce) has `difficulty` leading zero bits
 * ```
 *
 * Verified against the live server: with `difficulty = 17` a nonce found this way
 * was accepted, while neighbouring nonces of the same challenge were not.
 *
 * # Cost
 *
 * `difficulty` is a bit count, so the expected number of attempts is
 * `2^difficulty`. At 17 that is ~131k hashes -- a few hundred milliseconds on a
 * phone. It is therefore safe to run on demand, but must stay off the main
 * thread, which is why every entry point switches to [Dispatchers.Default].
 */
@Singleton
class PowSolver @Inject constructor() {

    /**
     * Finds a nonce satisfying [challenge] at [difficulty].
     *
     * Cancellation is checked periodically rather than every iteration: hashing
     * is far cheaper than a cancellation check, and checking each time would
     * triple the runtime. [CHECK_INTERVAL] iterations is well under a millisecond.
     *
     * @throws IllegalStateException if no nonce was found within [MAX_ATTEMPTS],
     *   which at the documented difficulties means something is wrong with the
     *   challenge rather than bad luck.
     */
    suspend fun solve(challenge: String, difficulty: Int): PowSolution =
        withContext(Dispatchers.Default) {
            require(challenge.isNotBlank()) { "challenge must not be blank" }
            require(difficulty in 0..MAX_DIFFICULTY) {
                "difficulty $difficulty outside supported range"
            }

            // Reuse the digest and byte buffers across iterations so the hot loop
            // performs zero per-attempt String or ByteArray allocations.
            val digest = MessageDigest.getInstance("SHA-256")
            val prefix = challenge.toByteArray(Charsets.UTF_8)
            val nonceBuffer = ByteArray(MAX_NONCE_BYTES)
            val hashBuffer = ByteArray(digest.digestLength)
            val startedAt = System.nanoTime()

            var nonce = 0L
            while (nonce < MAX_ATTEMPTS) {
                val nonceOffset = writeAsciiLong(nonce, nonceBuffer)
                digest.update(prefix)
                digest.update(nonceBuffer, nonceOffset, nonceBuffer.size - nonceOffset)
                // digest(buf, offset, len) writes into the reused buffer and resets the digest.
                digest.digest(hashBuffer, 0, hashBuffer.size)

                if (hasLeadingZeroBits(hashBuffer, difficulty)) {
                    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000
                    val nonceText = nonce.toString()
                    Log.d(TAG, "solved difficulty=$difficulty nonce=$nonceText in ${elapsedMs}ms")
                    return@withContext PowSolution(
                        nonce = nonceText,
                        attempts = nonce + 1,
                        elapsedMillis = elapsedMs,
                    )
                }

                if (nonce % CHECK_INTERVAL == 0L) {
                    ensureActive()
                }
                nonce++
            }

            error("no solution within $MAX_ATTEMPTS attempts at difficulty $difficulty")
        }

    /**
     * Helpers kept free of Android types so they can be unit-tested against
     * known vectors.
     */
    companion object {
        internal fun hasLeadingZeroBits(hash: ByteArray, bits: Int): Boolean {
            if (bits <= 0) return true
            if (bits > hash.size * 8) return false

            val wholeBytes = bits / 8
            for (i in 0 until wholeBytes) {
                if (hash[i] != 0.toByte()) return false
            }

            val remainingBits = bits % 8
            if (remainingBits == 0) return true

            // Mask off the low bits so only the high `remainingBits` are tested.
            val mask = (0xFF shl (8 - remainingBits)) and 0xFF
            return (hash[wholeBytes].toInt() and mask) == 0
        }

        /**
         * Encodes non-negative [value] as ASCII decimal bytes at the end of [buffer]
         * and returns the start offset (`buffer.size - offset` is the byte length).
         */
        internal fun writeAsciiLong(value: Long, buffer: ByteArray): Int {
            require(value >= 0L) { "value must be non-negative: $value" }
            var remaining = value
            var index = buffer.size
            do {
                index--
                buffer[index] = ('0'.code + (remaining % 10L).toInt()).toByte()
                remaining /= 10L
            } while (remaining > 0L)
            return index
        }

        /** Max digits in a signed 64-bit decimal Long (19) with 1 byte spare. */
        private const val MAX_NONCE_BYTES = 20

        /**
         * Ceiling on a single solve.
         *
         * Difficulty 20 needs ~1M hashes, roughly a second. Anything beyond that
         * is a server asking for work a phone should not be doing, and the cost
         * would be indistinguishable from a hang.
         */
        private const val MAX_DIFFICULTY = 24

        /** ~10x the expected work at [MAX_DIFFICULTY], so only a broken challenge trips it. */
        private const val MAX_ATTEMPTS = 64_000_000L

        /** Cancellation check interval, in hashes. */
        private const val CHECK_INTERVAL = 4096L

        private const val TAG = "PowSolver"
    }
}

/** Result of a successful solve, along with the cost it took. */
data class PowSolution(
    /** Base-10 nonce, as the API expects it. */
    val nonce: String,
    val attempts: Long,
    val elapsedMillis: Long,
)
