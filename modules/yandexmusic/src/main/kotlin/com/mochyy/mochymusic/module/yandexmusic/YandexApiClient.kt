package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleHost
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

sealed interface YandexApiResult<out T> {
    data class Ok<T>(val data: T) : YandexApiResult<T>
    data class Unauthorized(val message: String) : YandexApiResult<Nothing>
    data class HttpError(val code: Int, val message: String) : YandexApiResult<Nothing>
    data class NetworkError(val message: String) : YandexApiResult<Nothing>
}

/**
 * Low-level HTTP client for https://api.music.yandex.net built over Mochy's [ModuleHost.http].
 * Never logs Authorization headers or tokens.
 */
class YandexApiClient(
    private val hostProvider: () -> ModuleHost,
    private val authManager: YandexAuthManager,
    val baseUrl: String = DEFAULT_BASE_URL,
) {
    val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun getJson(
        path: String,
        query: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
    ): YandexApiResult<JsonElement> = executeJson(
        method = "GET",
        path = path,
        query = query,
        formBody = null,
        jsonBody = null,
        extraHeaders = extraHeaders,
        requireAuth = requireAuth,
    )

    fun postFormJson(
        path: String,
        form: Map<String, String>,
        query: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
    ): YandexApiResult<JsonElement> = executeJson(
        method = "POST",
        path = path,
        query = query,
        formBody = form,
        jsonBody = null,
        extraHeaders = extraHeaders,
        requireAuth = requireAuth,
    )

    fun postBodyJson(
        path: String,
        jsonBody: String,
        query: Map<String, String> = emptyMap(),
        extraHeaders: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
    ): YandexApiResult<JsonElement> = executeJson(
        method = "POST",
        path = path,
        query = query,
        formBody = null,
        jsonBody = jsonBody,
        extraHeaders = extraHeaders,
        requireAuth = requireAuth,
    )

    /** Performs an unauthenticated GET to an absolute CDN/download/lyrics URL. */
    fun getRawAbsolute(url: String, extraHeaders: Map<String, String> = emptyMap()): HttpResponse? =
        runCatching {
            hostProvider().http(
                HttpRequest(
                    url = url,
                    method = "GET",
                    headers = mapOf("User-Agent" to USER_AGENT) + extraHeaders,
                ),
            )
        }.getOrNull()

    private fun executeJson(
        method: String,
        path: String,
        query: Map<String, String>,
        formBody: Map<String, String>?,
        jsonBody: String?,
        extraHeaders: Map<String, String>,
        requireAuth: Boolean,
    ): YandexApiResult<JsonElement> {
        if (requireAuth && authManager.accessToken == null) {
            return YandexApiResult.Unauthorized("Not signed in to Yandex Music")
        }
        if (requireAuth && authManager.isTokenExpiringSoon()) {
            authManager.refreshAccessToken()
        }

        val fullUrl = buildUrl(path, query)
        val first = sendOnce(method, fullUrl, formBody, jsonBody, extraHeaders)
            ?: return YandexApiResult.NetworkError("Network request failed")

        val response = if (first.code == 401 && requireAuth && authManager.refreshAccessToken()) {
            sendOnce(method, fullUrl, formBody, jsonBody, extraHeaders)
                ?: return YandexApiResult.NetworkError("Network request failed after token refresh")
        } else {
            first
        }

        if (response.code == 401 || response.code == 403) {
            val detail = extractError(response.text) ?: "HTTP ${response.code}"
            if (response.code == 401 && requireAuth) {
                authManager.markExpired("Authorization expired ($detail)")
            }
            return YandexApiResult.Unauthorized(detail)
        }

        if (!response.ok) {
            return YandexApiResult.HttpError(response.code, extractError(response.text) ?: "HTTP ${response.code}")
        }

        if (response.code == 204 || response.body.isEmpty()) {
            return YandexApiResult.Ok(JsonObject(emptyMap()))
        }

        val parsed = runCatching { json.parseToJsonElement(response.text) }.getOrNull()
            ?: return YandexApiResult.HttpError(response.code, "Invalid JSON response")

        if (parsed is JsonObject) {
            val resultNode = parsed["result"]
            if (resultNode != null) return YandexApiResult.Ok(resultNode)
            val errObj = parsed["error"]
            if (errObj != null) {
                return YandexApiResult.HttpError(response.code, extractError(response.text) ?: "API error")
            }
        }
        return YandexApiResult.Ok(parsed)
    }

    private fun sendOnce(
        method: String,
        url: String,
        formBody: Map<String, String>?,
        jsonBody: String?,
        extraHeaders: Map<String, String>,
    ): HttpResponse? {
        val headers = linkedMapOf(
            "User-Agent" to USER_AGENT,
            "Accept" to "application/json",
            "Accept-Language" to "ru",
            "X-Yandex-Music-Client" to ANDROID_CLIENT_HEADER,
        )
        authManager.accessToken?.let { headers["Authorization"] = "OAuth $it" }
        headers.putAll(extraHeaders)

        val (bodyBytes, contentType) = when {
            formBody != null -> encodeForm(formBody).encodeToByteArray() to "application/x-www-form-urlencoded"
            jsonBody != null -> jsonBody.encodeToByteArray() to "application/json; charset=utf-8"
            else -> null to null
        }

        return runCatching {
            hostProvider().http(
                HttpRequest(
                    url = url,
                    method = method,
                    headers = headers,
                    body = bodyBytes,
                    contentType = contentType,
                ),
            )
        }.getOrNull()
    }

    private fun buildUrl(path: String, query: Map<String, String>): String {
        val base = if (path.startsWith("http://") || path.startsWith("https://")) {
            path
        } else {
            val cleanBase = baseUrl.trimEnd('/')
            val cleanPath = if (path.startsWith('/')) path else "/$path"
            "$cleanBase$cleanPath"
        }
        if (query.isEmpty()) return base
        val encoded = query.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }
        return if ('?' in base) "$base&$encoded" else "$base?$encoded"
    }

    private fun extractError(text: String): String? {
        val root = runCatching { json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        val err = root["error"]
        return when (err) {
            is JsonObject -> err.str("message") ?: err.str("name")
            is JsonPrimitive -> err.contentOrNull
            else -> root.str("errorDescription")
        }
    }

    // ---- Shared JSON entity parsers ----

    fun parseArtist(obj: JsonObject, coverSize: String = YandexImageProvider.SIZE_LARGE): YandexArtist? {
        val id = obj.idString("id") ?: return null
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
        val coverRaw = (obj["cover"] as? JsonObject)?.str("uri")
            ?: obj.str("ogImage")
            ?: obj.str("coverUri")
        val genres = (obj["genres"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            .orEmpty()
        val description = (obj["description"] as? JsonObject)?.str("text") ?: obj.str("description")
        val likes = (obj["likesCount"] as? JsonPrimitive)?.longOrNull
        return YandexArtist(
            id = id,
            name = name,
            coverUrl = YandexImageProvider.coverUrl(coverRaw, coverSize),
            genres = genres,
            description = description,
            likesCount = likes,
        )
    }

    fun parseAlbum(obj: JsonObject, coverSize: String = YandexImageProvider.SIZE_LARGE): YandexAlbum? {
        val id = obj.idString("id") ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return null
        val artists = (obj["artists"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { a -> parseArtist(a) } }
            .orEmpty()
        val coverRaw = obj.str("coverUri") ?: obj.str("ogImage")
        return YandexAlbum(
            id = id,
            title = title,
            artists = artists,
            year = (obj["year"] as? JsonPrimitive)?.intOrNull,
            trackCount = (obj["trackCount"] as? JsonPrimitive)?.intOrNull,
            coverUrl = YandexImageProvider.coverUrl(coverRaw, coverSize),
            genre = obj.str("genre"),
            explicit = obj.str("contentWarning").equals("explicit", ignoreCase = true),
        )
    }

    fun parseTrack(obj: JsonObject, coverSize: String = YandexImageProvider.SIZE_LARGE): YandexTrack? {
        val node = (obj["track"] as? JsonObject) ?: obj
        val rawId = node.idString("id") ?: node.idString("realId") ?: return null
        val id = rawId.substringBefore(':')
        val title = node.str("title")?.takeIf { it.isNotBlank() } ?: return null
        val artists = (node["artists"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let { a -> parseArtist(a) } }
            .orEmpty()
        val firstAlbum = (node["albums"] as? JsonArray)?.firstOrNull() as? JsonObject
        val albumId = firstAlbum?.idString("id") ?: rawId.substringAfter(':', "").takeIf { it.isNotBlank() }
        val albumTitle = firstAlbum?.str("title")?.takeIf { it.isNotBlank() }
        val coverRaw = node.str("coverUri")
            ?: firstAlbum?.str("coverUri")
            ?: node.str("ogImage")
            ?: firstAlbum?.str("ogImage")
        val durationMs = (node["durationMs"] as? JsonPrimitive)?.longOrNull
        val available = (node["available"] as? JsonPrimitive)?.booleanOrNull ?: true
        val availablePremium = (node["availableForPremiumUsers"] as? JsonPrimitive)?.booleanOrNull ?: available
        val explicit = node.str("contentWarning").equals("explicit", ignoreCase = true) ||
            (node["disclaimers"] as? JsonArray)?.any { (it as? JsonPrimitive)?.contentOrNull == "explicit" } == true

        return YandexTrack(
            id = id,
            title = title,
            version = node.str("version")?.takeIf { it.isNotBlank() },
            artists = artists,
            albumId = albumId,
            albumTitle = albumTitle,
            durationMs = durationMs,
            coverUrl = YandexImageProvider.coverUrl(coverRaw, coverSize),
            explicit = explicit,
            available = available,
            availableForPremiumUsers = availablePremium,
        )
    }

    fun parsePlaylist(
        obj: JsonObject,
        currentUserUid: Long? = authManager.uid,
        coverSize: String = YandexImageProvider.SIZE_LARGE,
    ): YandexPlaylist? {
        val ownerObj = obj["owner"] as? JsonObject
        val ownerUid = obj.idString("uid")
            ?: ownerObj?.idString("uid")
            ?: ownerObj?.str("login")
            ?: return null
        val kind = obj.idString("kind") ?: return null
        val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return null
        val coverObj = obj["cover"] as? JsonObject
        val coverRaw = obj.str("ogImage")
            ?: coverObj?.str("uri")
            ?: (coverObj?.get("itemsUri") as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.contentOrNull }
        val ownerName = ownerObj?.str("name") ?: ownerObj?.str("login")
        val isOwner = currentUserUid != null && ownerUid == currentUserUid.toString()
        return YandexPlaylist(
            ownerUid = ownerUid,
            kind = kind,
            title = title,
            description = obj.str("description")?.takeIf { it.isNotBlank() },
            trackCount = (obj["trackCount"] as? JsonPrimitive)?.intOrNull,
            ownerName = ownerName,
            coverUrl = YandexImageProvider.coverUrl(coverRaw, coverSize),
            revision = (obj["revision"] as? JsonPrimitive)?.intOrNull ?: 1,
            isEditable = isOwner && kind != "3",
            isLiked = kind == "3" && isOwner,
        )
    }

    private fun encodeForm(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) -> "${enc(k)}=${enc(v)}" }

    companion object {
        const val DEFAULT_BASE_URL = "https://api.music.yandex.net"
        const val USER_AGENT = "Yandex-Music-API"
        const val ANDROID_CLIENT_HEADER = "YandexMusicAndroid/24023621"
        const val DESKTOP_CLIENT_HEADER = "YandexMusicDesktopAppWindows/5.95.0"

        // Signing constants per documented Yandex Music API protocol (MarshalX/yandex-music-api).
        const val DOWNLOAD_SIGN_SALT = "XGRlBW9FXlekgbPrRHuSiA"
        const val LYRICS_SIGN_KEY = "p93jhgh689SBReK6ghtw62"
        const val FILE_INFO_SIGN_KEY = "kzqU4XhfCaY6B6JTHODeq5"

        fun enc(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        fun md5Hex(input: String): String {
            val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        }

        fun hmacSha256Base64(key: String, message: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
            val raw = mac.doFinal(message.toByteArray(Charsets.UTF_8))
            return Base64.getEncoder().encodeToString(raw)
        }

        fun JsonObject.str(key: String): String? =
            (this[key] as? JsonPrimitive)?.contentOrNull

        fun JsonObject.idString(key: String): String? {
            val p = this[key] as? JsonPrimitive ?: return null
            return p.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
        }
    }
}
