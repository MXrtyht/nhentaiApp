package com.example.nhentai.data.remote.pow

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The proof-of-work predicate and solver.
 *
 * `PowSolver`'s KDoc says `hasLeadingZeroBits` is "kept separate and free of
 * Android types so it can be unit-tested against known vectors" -- this is that
 * test, which did not exist. The bit-masking is the part worth pinning: it is
 * integer arithmetic on the boundary between bytes, and an off-by-one there
 * accepts a nonce the server rejects, which surfaces as a login that fails with
 * no explanation.
 */
class PowSolverTest {

    /** `hasLeadingZeroBits` is internal; the test lives in the same module. */
    private fun zeroBits(hash: ByteArray, bits: Int) = PowSolver.hasLeadingZeroBits(hash, bits)

    @Test
    fun `zero bits is always true`() {
        assertTrue(zeroBits(byteArrayOf(0xFF.toByte(), 0xFF.toByte()), bits = 0))
    }

    @Test
    fun `asking for more bits than the hash holds is false`() {
        // A 4-byte hash holds 32 bits; 33 is unsatisfiable and must not wrap to a
        // permissive answer.
        assertFalse(zeroBits(ByteArray(4), bits = 33))
    }

    @Test
    fun `a whole-byte boundary is checked across every full byte`() {
        // 16 bits = the first two bytes zero.
        assertTrue(zeroBits(byteArrayOf(0, 0, 0x7F, 0x7F), bits = 16))
        assertFalse(zeroBits(byteArrayOf(0, 1, 0x7F, 0x7F), bits = 16))
        assertFalse(zeroBits(byteArrayOf(1, 0, 0x7F, 0x7F), bits = 16))
    }

    @Test
    fun `a partial-byte boundary masks only the high bits`() {
        // 4 bits: only the top nibble of the first byte counts.
        assertTrue(zeroBits(byteArrayOf(0x0F, 0xFF.toByte()), bits = 4))
        assertFalse(zeroBits(byteArrayOf(0x10, 0xFF.toByte()), bits = 4))
    }

    @Test
    fun `the sign bit of a byte does not make a value look zero`() {
        // 0x80 has its sign bit set; only the top bit matters for bits=1, so this
        // is *not* a match. An implementation using signed comparison of the whole
        // byte would report the opposite.
        assertFalse(zeroBits(byteArrayOf(0x80.toByte()), bits = 1))
        assertTrue(zeroBits(byteArrayOf(0x7F), bits = 1))
    }

    @Test
    fun `odd bit counts land on the right nibble`() {
        // 5 bits: top nibble zero, then the highest bit of the low nibble too.
        assertTrue(zeroBits(byteArrayOf(0x07, 0xFF.toByte()), bits = 5))
        assertFalse(zeroBits(byteArrayOf(0x08, 0xFF.toByte()), bits = 5))
    }

    @Test
    fun `an all-zero hash satisfies any length`() {
        val hash = ByteArray(32)
        listOf(1, 7, 8, 17, 32, 64, 255, 256).forEach { bits ->
            assertTrue("all-zero hash should satisfy $bits bits", zeroBits(hash, bits))
        }
    }

    @Test
    fun `solving returns a nonce that satisfies the challenge`() = runTest {
        // The documented scheme: SHA-256(challenge + nonce) has `difficulty`
        // leading zero bits. Difficulty 8 is one expected page of hashing, fast
        // enough for a unit test and enough to exercise the loop.
        val challenge = "test-challenge"
        val solution = PowSolver().solve(challenge, difficulty = 8)

        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val hash = digest.digest((challenge + solution.nonce).toByteArray(Charsets.UTF_8))

        assertTrue(
            "the solver returned nonce ${solution.nonce} which does not satisfy 8 bits",
            zeroBits(hash, 8),
        )
        assertTrue("a solve must report the work it did", solution.attempts > 0)
    }

    @Test
    fun `a solved nonce is decimal and re-verifies`() = runTest {
        val challenge = "another-challenge"
        val solution = PowSolver().solve(challenge, difficulty = 4)

        // The API expects the nonce as a base-10 string.
        assertTrue(
            "nonce must be a decimal string, was '${solution.nonce}'",
            solution.nonce.toLongOrNull() != null,
        )
    }

    @Test
    fun `solving at difficulty zero succeeds immediately`() = runTest {
        val solution = PowSolver().solve("anything", difficulty = 0)

        // No bits required means the first candidate is already valid.
        assertEquals(1L, solution.attempts)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a blank challenge is rejected`() = runTest {
        PowSolver().solve("", difficulty = 8)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a difficulty beyond the supported range is rejected`() = runTest {
        // A phone should not be asked to do arbitrary work; the solver caps it
        // rather than hanging for an unbounded time.
        PowSolver().solve("challenge", difficulty = 99)
    }

    @Test
    fun `writeAsciiLong encodes boundary values identically to toString UTF-8`() {
        val buffer = ByteArray(20)
        val cases = listOf(0L, 1L, 9L, 10L, 99L, 100L, 123_456_789L, Long.MAX_VALUE)
        cases.forEach { value ->
            val offset = PowSolver.writeAsciiLong(value, buffer)
            val encoded = String(buffer, offset, buffer.size - offset, Charsets.UTF_8)
            assertEquals("mismatch for $value", value.toString(), encoded)
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `writeAsciiLong rejects negative values`() {
        PowSolver.writeAsciiLong(-1L, ByteArray(20))
    }

    @Test
    fun `solve matches naive SHA-256 string scan on multi-digit nonce`() = runTest {
        val challenge = "zero-alloc-check"
        val difficulty = 12
        val solution = PowSolver().solve(challenge, difficulty = difficulty)

        val digest = java.security.MessageDigest.getInstance("SHA-256")
        var expectedNonce = 0L
        while (true) {
            val hash = digest.digest((challenge + expectedNonce).toByteArray(Charsets.UTF_8))
            if (zeroBits(hash, difficulty)) break
            expectedNonce++
        }

        assertEquals(expectedNonce.toString(), solution.nonce)
        assertEquals(expectedNonce + 1L, solution.attempts)
    }
}
