package com.example.nhentai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The subset of GitHub's `GET /repos/{owner}/{repo}/releases/latest` this app uses.
 *
 * Only the fields below are declared; `Json` is configured with
 * `ignoreUnknownKeys`, so the dozens of others the API returns are dropped.
 */
@Serializable
data class GitHubReleaseDto(
    /** Release tag, conventionally `v1.2.0`. */
    @SerialName("tag_name") val tagName: String,
    /** Release title, often the same as the tag. */
    val name: String? = null,
    /** Markdown release notes. Shown as-is; this app does not render markdown. */
    val body: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    @SerialName("html_url") val htmlUrl: String,
    /** Marked true by the publisher for prereleases; those are ignored. */
    val prerelease: Boolean = false,
    val draft: Boolean = false,
    @SerialName("assets") val assets: List<GitHubAssetDto> = emptyList(),
)

/** One downloadable file attached to a release. */
@Serializable
data class GitHubAssetDto(
    val name: String,
    /** Direct download URL, on `objects.githubusercontent.com`. */
    @SerialName("browser_download_url") val browserDownloadUrl: String,
    /** Size in bytes, used to show progress and to refuse an obviously wrong file. */
    val size: Long = 0,
    @SerialName("content_type") val contentType: String? = null,
    /** Optional digest reported by GitHub REST API, e.g. `sha256:...`. */
    val digest: String? = null,
)

/**
 * Lightweight release manifest (`update.json`) attached to a GitHub Release.
 *
 * Served via `github.com/{owner}/{repo}/releases/latest/download/update.json`
 * (redirected to `objects.githubusercontent.com`), bypassing `api.github.com`'s
 * 60 req/hr unauthenticated IP rate limit that shared proxies frequently hit.
 */
@Serializable
data class UpdateManifestDto(
    /** Version as published, e.g. `1.4.9`. */
    val versionName: String,
    /** Raw release tag, e.g. `v1.4.9`, when provided by the manifest generator. */
    val tagName: String? = null,
    /** Direct HTTPS download URL for the release APK asset. */
    val downloadUrl: String,
    /** Asset byte length, or 0 if omitted. */
    val sizeBytes: Long = 0L,
    /** Markdown release notes. */
    val notes: String = "",
    /** Optional lowercase/uppercase hex SHA-256 checksum of the release APK. */
    val sha256: String? = null,
    val prerelease: Boolean = false,
    val draft: Boolean = false,
)
