package com.mochyy.mochymusic.module.yandexmusic

import kotlinx.serialization.Serializable

/** OAuth 2.0 Device Flow authorization challenge returned by oauth.yandex.ru/device/code. */
@Serializable
data class YandexDeviceCode(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val intervalSec: Int = 5,
    val expiresInSec: Int = 300,
)

/** OAuth token response returned by oauth.yandex.ru/token. */
@Serializable
data class YandexOAuthToken(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresInSec: Long? = null,
    val tokenType: String = "bearer",
)

/** Outcome of one poll attempt during Yandex OAuth Device Flow. */
sealed interface YandexDevicePollResult {
    data object Pending : YandexDevicePollResult
    data object SlowDown : YandexDevicePollResult
    data class Authorized(val token: YandexOAuthToken) : YandexDevicePollResult
    data object Expired : YandexDevicePollResult
    data object Denied : YandexDevicePollResult
    data class Error(val message: String) : YandexDevicePollResult
}

/** Account and Yandex Plus subscription status returned by /account/status. */
@Serializable
data class YandexAccountStatus(
    val uid: Long,
    val login: String,
    val displayName: String,
    val fullName: String? = null,
    val avatarUrl: String? = null,
    val hasPlus: Boolean = false,
    val subscriptionLabel: String? = null,
    val region: String? = null,
)

data class YandexArtist(
    val id: String,
    val name: String,
    val coverUrl: String? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val likesCount: Long? = null,
    val shareUrl: String = "https://music.yandex.ru/artist/$id",
)

data class YandexAlbum(
    val id: String,
    val title: String,
    val artists: List<YandexArtist> = emptyList(),
    val year: Int? = null,
    val trackCount: Int? = null,
    val coverUrl: String? = null,
    val genre: String? = null,
    val explicit: Boolean = false,
    val shareUrl: String = "https://music.yandex.ru/album/$id",
) {
    val artistNames: String get() = artists.joinToString(", ") { it.name }
}

data class YandexTrack(
    val id: String,
    val title: String,
    val version: String? = null,
    val artists: List<YandexArtist> = emptyList(),
    val albumId: String? = null,
    val albumTitle: String? = null,
    val durationMs: Long? = null,
    val coverUrl: String? = null,
    val explicit: Boolean = false,
    val available: Boolean = true,
    val availableForPremiumUsers: Boolean = true,
    val shareUrl: String = if (albumId != null) {
        "https://music.yandex.ru/album/$albumId/track/$id"
    } else {
        "https://music.yandex.ru/track/$id"
    },
) {
    val fullTitle: String
        get() = if (!version.isNullOrBlank() && !title.contains(version, ignoreCase = true)) {
            "$title ($version)"
        } else {
            title
        }

    val artistNames: String
        get() = artists.joinToString(", ") { it.name }

    /** Yandex track IDs are often passed as "trackId:albumId" when album context is known. */
    val compoundId: String
        get() = if (!albumId.isNullOrBlank()) "$id:$albumId" else id
}

data class YandexPlaylist(
    val ownerUid: String,
    val kind: String,
    val title: String,
    val description: String? = null,
    val trackCount: Int? = null,
    val ownerName: String? = null,
    val coverUrl: String? = null,
    val revision: Int = 1,
    val isEditable: Boolean = false,
    val isLiked: Boolean = false,
    val shareUrl: String = "https://music.yandex.ru/users/$ownerUid/playlists/$kind",
) {
    val compositeId: String get() = "$ownerUid:$kind"
}

data class YandexSearchBundle(
    val tracks: List<YandexTrack> = emptyList(),
    val albums: List<YandexAlbum> = emptyList(),
    val artists: List<YandexArtist> = emptyList(),
    val playlists: List<YandexPlaylist> = emptyList(),
)

data class YandexDownloadOption(
    val codec: String,
    val bitrateKbps: Int,
    val gain: Boolean,
    val preview: Boolean,
    val downloadInfoUrl: String,
    val direct: Boolean,
)

data class YandexFileInfoResult(
    val url: String,
    val codec: String,
    val bitrateKbps: Int,
    val quality: String,
    val transport: String,
)

data class YandexRotorBatch(
    val stationId: String,
    val batchId: String?,
    val tracks: List<YandexTrack>,
)

enum class YandexPlaybackEvent {
    STARTED,
    FINISHED,
    SKIPPED,
}
