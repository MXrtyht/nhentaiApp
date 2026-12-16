package com.example.nhentai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** `CommentResponse` — a gallery comment, matching the Django payload shape. */
@Serializable
data class CommentDto(
    val id: Long,
    @SerialName("gallery_id") val galleryId: Long,
    val poster: UserPublicDto,
    @SerialName("post_date") val postDate: Long,
    val body: String,
)

/** `UserPublic` — public user info shown next to comments. */
@Serializable
data class UserPublicDto(
    val id: Long,
    val username: String,
    val slug: String,
    @SerialName("avatar_url") val avatarUrl: String,
    @SerialName("is_superuser") val isSuperuser: Boolean = false,
    @SerialName("is_staff") val isStaff: Boolean = false,
    val roles: List<String> = emptyList(),
)

/** `FavoriteResponse` — returned by the add/remove favorite endpoints. */
@Serializable
data class FavoriteResponseDto(
    val favorited: Boolean,
    @SerialName("num_favorites") val numFavorites: Int? = null,
)

/** `ErrorResponse` — the standard error body (`{"error": "..."}`). */
@Serializable
data class ErrorResponseDto(
    val error: String,
)
