package com.example.nhentai.domain.model

/**
 * A published release that the app may offer to install.
 *
 * Free of GitHub's field names: the UI shows [versionName] and [sizeBytes], the
 * installer needs [downloadUrl], and nothing else about the release is this
 * app's business.
 */
data class UpdateInfo(
    /** Version as published, e.g. `1.2.0`. The leading `v` is stripped. */
    val versionName: String,
    /** Direct APK URL. */
    val downloadUrl: String,
    /** Bytes, or 0 when the publisher did not report a size. */
    val sizeBytes: Long,
    /** Release notes, markdown source. May be blank. */
    val notes: String,
    /** Optional expected SHA-256 hex digest of the APK asset when supplied by the publisher. */
    val sha256: String? = null,
) {
    /** Parsed form of [versionName], for comparison against the running build. */
    val version: Semver get() = Semver.parse(versionName)
}

/**
 * A version triple, comparable field by field.
 *
 * # Why not compare the strings
 *
 * `"1.10.0" < "1.9.0"` is true lexicographically and false semantically. Release
 * tags are user-authored text, so the only safe comparison is on the numbers
 * the string is made of.
 *
 * # Why not `versionCode`
 *
 * `versionCode` is a monotonic build counter (1, 2, 3 ...) that has no
 * arithmetic relationship to `1.1.0`. The release tag is what the publisher
 * writes on the release page, and `versionName` is what the build stamps into
 * `BuildConfig` -- those two describe the same thing, so those two are what get
 * compared.
 *
 * Anything after a `-` or `+` is treated as a pre-release suffix and ignored for
 * ordering: `1.2.0-rc1` compares equal to `1.2.0`, which errs toward *not*
 * offering a pre-release as an upgrade.
 */
data class Semver(
    val major: Int,
    val minor: Int,
    val patch: Int,
) : Comparable<Semver> {

    override fun compareTo(other: Semver): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        return patch.compareTo(other.patch)
    }

    /** `true` when this build is strictly older than [other]. */
    fun isOlderThan(other: Semver): Boolean = compareTo(other) < 0

    companion object {
        /**
         * Parses `v1.2.0`, `1.2.0`, `1.2` or `v1.2.0-rc1`.
         *
         * Missing components default to 0, so `1.2` means `1.2.0`. A string with
         * no leading digit at all -- `latest`, or an empty tag -- yields
         * [UNKNOWN], which never compares as newer than a real build.
         */
        fun parse(raw: String): Semver {
            val trimmed = raw.trim().removePrefix("v").removePrefix("V")
            // Drop any pre-release or build metadata suffix.
            val numeric = trimmed.substringBefore('-').substringBefore('+')

            val parts = numeric.split('.')
            val major = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it >= 0 } ?: return UNKNOWN
            val minor = parts.getOrNull(1)?.toIntOrNull() ?: 0
            val patch = parts.getOrNull(2)?.toIntOrNull() ?: 0
            if (minor < 0 || patch < 0) return UNKNOWN

            return Semver(major, minor, patch)
        }

        /**
         * Sentinel for an unparseable version.
         *
         * Zero rather than a failure: a release whose tag cannot be read should
         * not be offered as an update, and `0.0.0` never beats a real build. The
         * alternative -- throwing -- would turn a badly named tag into a crash on
         * the settings screen.
         */
        val UNKNOWN = Semver(0, 0, 0)
    }
}

/**
 * Whether [remote] should be offered as an upgrade over [current].
 *
 * Pure and separate from the repository so the rule can be asserted without a
 * network or a build config. Equal versions are *not* an update: the release
 * already published for the running build would otherwise be offered forever.
 *
 * An unparseable [remote] tag never counts as an update -- see [Semver.UNKNOWN].
 */
fun isUpdateAvailable(current: String, remote: String): Boolean {
    val remoteVersion = Semver.parse(remote)
    if (remoteVersion == Semver.UNKNOWN) return false
    return Semver.parse(current).isOlderThan(remoteVersion)
}
