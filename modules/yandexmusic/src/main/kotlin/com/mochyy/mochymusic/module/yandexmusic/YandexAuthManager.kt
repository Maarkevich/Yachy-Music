package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.IntegrationProfile
import com.mochyy.mochymusic.module.ModuleHost
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Manages Yandex ID OAuth 2.0 Device Flow authentication and encrypted session persistence.
 *
 * All sensitive credentials are persisted strictly through [ModuleHost.storage], which Mochy seals
 * with Android Keystore-backed AES-256-GCM (SecretVault). Tokens are never logged.
 */
class YandexAuthManager(
    private val hostProvider: () -> ModuleHost,
    private val oauthBaseUrl: String = DEFAULT_OAUTH_BASE_URL,
    private val clientIdProvider: () -> String = { DEFAULT_CLIENT_ID },
    private val clientSecretProvider: () -> String = { DEFAULT_CLIENT_SECRET },
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val random = SecureRandom()

    private val storage get() = hostProvider().storage

    // ---- encrypted session fields ----

    val accessToken: String?
        get() = storage.get(KEY_ACCESS_TOKEN)?.takeIf { it.isNotBlank() }

    private val refreshToken: String?
        get() = storage.get(KEY_REFRESH_TOKEN)?.takeIf { it.isNotBlank() }

    private val expiresAtEpochSec: Long?
        get() = storage.get(KEY_EXPIRES_AT)?.toLongOrNull()

    val uid: Long?
        get() = storage.get(KEY_UID)?.toLongOrNull()

    val login: String?
        get() = storage.get(KEY_LOGIN)?.takeIf { it.isNotBlank() }

    val displayName: String?
        get() = storage.get(KEY_DISPLAY_NAME)?.takeIf { it.isNotBlank() }

    val hasPlus: Boolean
        get() = storage.get(KEY_HAS_PLUS) == "true"

    val subscriptionLabel: String?
        get() = storage.get(KEY_SUBSCRIPTION_LABEL)?.takeIf { it.isNotBlank() }

    val avatarUrl: String?
        get() = storage.get(KEY_AVATAR_URL)?.takeIf { it.isNotBlank() }

    val region: String?
        get() = storage.get(KEY_REGION)?.takeIf { it.isNotBlank() }

    val expiredReason: String?
        get() = storage.get(KEY_EXPIRED_REASON)?.takeIf { it.isNotBlank() }

    fun cachedStatus(): YandexAccountStatus? {
        val currentUid = uid ?: return null
        val currentLogin = login.orEmpty()
        val name = displayName ?: currentLogin.ifBlank { "Yandex ID" }
        return YandexAccountStatus(
            uid = currentUid,
            login = currentLogin,
            displayName = name,
            avatarUrl = avatarUrl,
            hasPlus = hasPlus,
            subscriptionLabel = subscriptionLabel,
            region = region,
        )
    }

    fun accountState(): AccountState {
        if (accessToken == null) return AccountState.SignedOut
        val reason = expiredReason
        if (reason != null) return AccountState.Expired(reason)
        val name = displayName ?: login ?: "Yandex ID"
        val plan = subscriptionLabel
        val label = if (!plan.isNullOrBlank()) "$name · $plan" else name
        return AccountState.SignedIn(label)
    }

    fun profile(): IntegrationProfile? {
        if (accountState() !is AccountState.SignedIn) return null
        return IntegrationProfile(
            displayName = displayName ?: login ?: "Yandex ID",
            handle = login?.let { "@$it" },
            avatarUrl = avatarUrl,
            region = region,
            planLabel = subscriptionLabel ?: if (hasPlus) "Yandex Plus" else "Free",
            profileUrl = login?.let { "https://music.yandex.ru/users/$it" },
        )
    }

    fun saveToken(token: YandexOAuthToken) {
        storage.set(KEY_ACCESS_TOKEN, token.accessToken.trim())
        token.refreshToken?.takeIf { it.isNotBlank() }?.let { storage.set(KEY_REFRESH_TOKEN, it.trim()) }
        val expiresAt = token.expiresInSec?.takeIf { it > 0 }?.let { nowSec() + it }
        storage.set(KEY_EXPIRES_AT, expiresAt?.toString())
        storage.set(KEY_EXPIRED_REASON, null)
    }

    fun saveAccountStatus(status: YandexAccountStatus) {
        storage.set(KEY_UID, status.uid.toString())
        storage.set(KEY_LOGIN, status.login)
        storage.set(KEY_DISPLAY_NAME, status.displayName)
        storage.set(KEY_AVATAR_URL, status.avatarUrl)
        storage.set(KEY_HAS_PLUS, status.hasPlus.toString())
        storage.set(KEY_SUBSCRIPTION_LABEL, status.subscriptionLabel)
        storage.set(KEY_REGION, status.region)
        storage.set(KEY_EXPIRED_REASON, null)
    }

    fun markExpired(reason: String) {
        storage.set(KEY_EXPIRED_REASON, reason.ifBlank { "Session expired" })
    }

    fun clearSession() {
        listOf(
            KEY_ACCESS_TOKEN,
            KEY_REFRESH_TOKEN,
            KEY_EXPIRES_AT,
            KEY_UID,
            KEY_LOGIN,
            KEY_DISPLAY_NAME,
            KEY_AVATAR_URL,
            KEY_HAS_PLUS,
            KEY_SUBSCRIPTION_LABEL,
            KEY_REGION,
            KEY_EXPIRED_REASON,
        ).forEach { storage.set(it, null) }
    }

    fun isTokenExpiringSoon(): Boolean {
        val exp = expiresAtEpochSec ?: return false
        return exp - REFRESH_MARGIN_SEC <= nowSec()
    }

    // ---- OAuth 2.0 Device Flow ----

    /**
     * Step 1 of OAuth Device Flow: requests a short-lived user verification code from Yandex OAuth.
     * The user never enters their Yandex password into Yachy Music.
     */
    fun requestDeviceCode(deviceName: String = DEFAULT_DEVICE_NAME): Result<YandexDeviceCode> = runCatching {
        val deviceId = getOrCreateDeviceId()
        val form = encodeForm(
            mapOf(
                "client_id" to clientIdProvider(),
                "device_id" to deviceId,
                "device_name" to deviceName,
            ),
        )
        val response = hostProvider().http(
            HttpRequest(
                url = "$oauthBaseUrl/device/code",
                method = "POST",
                headers = mapOf("Accept" to "application/json"),
                body = form.encodeToByteArray(),
                contentType = FORM_CONTENT_TYPE,
            ),
        )
        val root = parseObject(response.text)
        if (!response.ok || root == null) {
            val err = root?.str("error_description") ?: root?.str("error") ?: "HTTP ${response.code}"
            throw IllegalStateException("Yandex OAuth device code request failed: $err")
        }
        val deviceCode = root.str("device_code")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Missing device_code in Yandex OAuth response")
        val userCode = root.str("user_code")?.takeIf { it.isNotBlank() }
            ?: throw IllegalStateException("Missing user_code in Yandex OAuth response")
        val verificationUrl = root.str("verification_url")?.takeIf { it.isNotBlank() }
            ?: "https://ya.ru/device"
        val interval = (root["interval"] as? JsonPrimitive)?.intOrNull?.coerceIn(2, 30) ?: 5
        val expiresIn = (root["expires_in"] as? JsonPrimitive)?.intOrNull?.coerceAtLeast(30) ?: 300

        YandexDeviceCode(
            deviceCode = deviceCode,
            userCode = userCode,
            verificationUrl = verificationUrl,
            intervalSec = interval,
            expiresInSec = expiresIn,
        )
    }

    /**
     * Step 2 of OAuth Device Flow: polls oauth.yandex.ru/token once for user approval.
     */
    fun pollDeviceToken(deviceCode: String): YandexDevicePollResult {
        val form = encodeForm(
            mapOf(
                "grant_type" to "device_code",
                "code" to deviceCode,
                "client_id" to clientIdProvider(),
                "client_secret" to clientSecretProvider(),
            ),
        )
        val response = runCatching {
            hostProvider().http(
                HttpRequest(
                    url = "$oauthBaseUrl/token",
                    method = "POST",
                    headers = mapOf("Accept" to "application/json"),
                    body = form.encodeToByteArray(),
                    contentType = FORM_CONTENT_TYPE,
                ),
            )
        }.getOrElse { e ->
            return YandexDevicePollResult.Error(e.message ?: "Network error")
        }

        val root = parseObject(response.text)
        if (response.ok && root != null) {
            val token = root.str("access_token")?.takeIf { it.isNotBlank() }
            if (token != null) {
                val parsed = YandexOAuthToken(
                    accessToken = token,
                    refreshToken = root.str("refresh_token"),
                    expiresInSec = (root["expires_in"] as? JsonPrimitive)?.longOrNull,
                    tokenType = root.str("token_type") ?: "bearer",
                )
                saveToken(parsed)
                return YandexDevicePollResult.Authorized(parsed)
            }
        }

        val errorCode = root?.str("error")?.lowercase().orEmpty()
        val errorDesc = root?.str("error_description")
        return when (errorCode) {
            "authorization_pending" -> YandexDevicePollResult.Pending
            "slow_down" -> YandexDevicePollResult.SlowDown
            "expired_token" -> YandexDevicePollResult.Expired
            "access_denied", "unauthorized_client" -> YandexDevicePollResult.Denied
            else -> YandexDevicePollResult.Error(errorDesc ?: errorCode.ifBlank { "HTTP ${response.code}" })
        }
    }

    /** Attempts to renew the access token if a refresh token was issued. */
    fun refreshAccessToken(): Boolean {
        val refresh = refreshToken ?: return false
        val form = encodeForm(
            mapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to refresh,
                "client_id" to clientIdProvider(),
                "client_secret" to clientSecretProvider(),
            ),
        )
        val response = runCatching {
            hostProvider().http(
                HttpRequest(
                    url = "$oauthBaseUrl/token",
                    method = "POST",
                    headers = mapOf("Accept" to "application/json"),
                    body = form.encodeToByteArray(),
                    contentType = FORM_CONTENT_TYPE,
                ),
            )
        }.getOrNull() ?: return false
        if (!response.ok) return false
        val root = parseObject(response.text) ?: return false
        val newAccess = root.str("access_token")?.takeIf { it.isNotBlank() } ?: return false
        saveToken(
            YandexOAuthToken(
                accessToken = newAccess,
                refreshToken = root.str("refresh_token") ?: refresh,
                expiresInSec = (root["expires_in"] as? JsonPrimitive)?.longOrNull,
                tokenType = root.str("token_type") ?: "bearer",
            ),
        )
        return true
    }

    private fun getOrCreateDeviceId(): String {
        storage.get(KEY_DEVICE_ID)?.takeIf { it.length in 6..50 }?.let { return it }
        val chars = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
        val fresh = buildString(16) {
            repeat(16) { append(chars[random.nextInt(chars.length)]) }
        }
        storage.set(KEY_DEVICE_ID, fresh)
        return fresh
    }

    private fun parseObject(text: String): JsonObject? =
        runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull()

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun encodeForm(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    private fun nowSec(): Long = System.currentTimeMillis() / 1000L

    companion object {
        const val DEFAULT_OAUTH_BASE_URL = "https://oauth.yandex.ru"
        const val DEFAULT_DEVICE_NAME = "Yachy Music Android"
        private const val FORM_CONTENT_TYPE = "application/x-www-form-urlencoded"
        private const val REFRESH_MARGIN_SEC = 5L * 60L

        // Public OAuth Device Flow client identifier documented by MarshalX/yandex-music-api
        // for Yandex Music API scope compatibility (custom OAuth apps on oauth.yandex.ru cannot
        // request api.music.yandex.net scopes).
        const val DEFAULT_CLIENT_ID = "23cabbbdc6cd418abb4b39c32c41195d"
        const val DEFAULT_CLIENT_SECRET = "53bc75238f0c4d08a118e51fe9203300"

        private const val KEY_ACCESS_TOKEN = "ym_access_token"
        private const val KEY_REFRESH_TOKEN = "ym_refresh_token"
        private const val KEY_EXPIRES_AT = "ym_expires_at"
        private const val KEY_DEVICE_ID = "ym_device_id"
        private const val KEY_UID = "ym_uid"
        private const val KEY_LOGIN = "ym_login"
        private const val KEY_DISPLAY_NAME = "ym_display_name"
        private const val KEY_AVATAR_URL = "ym_avatar_url"
        private const val KEY_HAS_PLUS = "ym_has_plus"
        private const val KEY_SUBSCRIPTION_LABEL = "ym_subscription_label"
        private const val KEY_REGION = "ym_region"
        private const val KEY_EXPIRED_REASON = "ym_expired_reason"
    }
}
