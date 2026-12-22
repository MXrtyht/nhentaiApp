package com.example.nhentai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `ConfigResponse` — CDN hosts plus the currently active announcement. */
@Serializable
data class ConfigDto(
    /** Hosts serving full-size page images, e.g. `https://i1.nhentai.net`. */
    @SerialName("image_servers") val imageServers: List<String>,
    /** Hosts serving thumbnails/covers, e.g. `https://t1.nhentai.net`. */
    @SerialName("thumb_servers") val thumbServers: List<String>,
    val announcement: AnnouncementDto? = null,
)

/** `Announcement` — a site-wide banner. */
@Serializable
data class AnnouncementDto(
    val message: String,
    val links: List<AnnouncementLinkDto> = emptyList(),
)

/** `AnnouncementLink` — a link rendered inside an announcement. */
@Serializable
data class AnnouncementLinkDto(
    val text: String,
    val url: String,
)
