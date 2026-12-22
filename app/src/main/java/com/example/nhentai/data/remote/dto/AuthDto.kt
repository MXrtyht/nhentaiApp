package com.example.nhentai.data.remote.dto

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `TokenResponse` / `RefreshResponse` — what a successful login, registration or
 * refresh returns.
 *
 * Both endpoints share this shape, so one type covers them.
 */
@Serializable
data class TokenResponseDto(
    @SerialName("access_token") val accessToken: String,
    @SerialName("refresh_token") val refreshToken: String,
    val user: UserInfoDto,
) {
    override fun toString(): String =
        "TokenResponseDto(accessToken=<redacted>, refreshToken=<redacted>, user=$user)"
}

/** `UserInfo` — the account embedded in a token response. */
@Serializable
data class UserInfoDto(
    val id: Long,
    val username: String,
    val slug: String = "",
    @SerialName("avatar_url") val avatarUrl: String = "",
)

/**
 * `Body_login_api_v2_auth_login_post`.
 *
 * Every field is required, including the two proof-of-work values and the
 * captcha response: the endpoint rejects a request that omits any of them with
 * an uninformative 400, so they are non-nullable here to make a missing value a
 * compile-time problem rather than a runtime one.
 */
@Serializable
data class LoginRequestDto(
    val username: String,
    val password: String,
    @SerialName("pow_challenge") val powChallenge: String,
    @SerialName("pow_nonce") val powNonce: String,
    @SerialName("captcha_response") val captchaResponse: String,
) {
    override fun toString(): String =
        "LoginRequestDto(username=$username, password=<redacted>, powChallenge=$powChallenge, " +
            "powNonce=$powNonce, captchaResponse=<redacted>)"
}

/** `Body_register_api_v2_auth_register_post`. */
@Serializable
data class RegisterRequestDto(
    val username: String,
    val email: String,
    val password: String,
    @SerialName("pow_challenge") val powChallenge: String,
    @SerialName("pow_nonce") val powNonce: String,
    @SerialName("captcha_response") val captchaResponse: String,
) {
    override fun toString(): String =
        "RegisterRequestDto(username=$username, email=<redacted>, password=<redacted>, " +
            "powChallenge=$powChallenge, powNonce=$powNonce, captchaResponse=<redacted>)"
}

/** `Body_refresh_api_v2_auth_refresh_post`. */
@Serializable
data class RefreshRequestDto(
    @SerialName("refresh_token") val refreshToken: String,
) {
    override fun toString(): String = "RefreshRequestDto(refreshToken=<redacted>)"
}

/** `Body_logout_api_v2_auth_logout_post`. */
@Serializable
data class LogoutRequestDto(
    @SerialName("refresh_token") val refreshToken: String,
) {
    override fun toString(): String = "LogoutRequestDto(refreshToken=<redacted>)"
}

/** `PoWChallengeResponse` — the work the client has to prove it did. */
@Serializable
data class PowChallengeDto(
    val challenge: String,
    /** Number of leading zero bits the hash must have. */
    val difficulty: Int,
)

/**
 * `CaptchaInfoResponse`.
 *
 * `provider` names the widget to instantiate; only `turnstile` is handled.
 */
@Serializable
data class CaptchaInfoDto(
    val provider: String,
    @SerialName("site_key") val siteKey: String,
)

/** `SessionListItem` — one signed-in device. */
@Serializable
data class SessionDto(
    val id: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("expires_at") val expiresAt: Long,
    @SerialName("ip_address") val ipAddress: String? = null,
    @SerialName("user_agent") val userAgent: String? = null,
    /** True for the session making the request. */
    val current: Boolean = false,
)

/** `ApiKeyListItem` — an existing key. The secret itself is never returned again. */
@Serializable
data class ApiKeyDto(
    val id: String,
    /** First few characters, for identifying the key in a list. */
    @SerialName("key_prefix") val keyPrefix: String,
    val name: String,
    @SerialName("created_at") val createdAt: Long,
    @SerialName("last_used_at") val lastUsedAt: Long? = null,
)

/**
 * `ApiKeyCreateResponse` — returned once, at creation.
 *
 * [key] is the only time the full secret is available; it cannot be retrieved
 * afterwards, which is why the UI has to show it immediately.
 */
@Serializable
data class ApiKeyCreatedDto(
    val id: String,
    val key: String,
    val name: String,
) {
    override fun toString(): String = "ApiKeyCreatedDto(id=$id, key=<redacted>, name=$name)"
}

/** `Body_create_api_key_api_v2_user_keys_post` — a label for the new key. */
@Serializable
data class CreateApiKeyRequestDto(
    val name: String,
)

/** `SuccessResponse` — the body of endpoints that only report success. */
@Serializable
data class SuccessDto(
    val success: Boolean = true,
)
