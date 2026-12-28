package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.str
import kotlinx.serialization.json.JsonObject

/** Fetches synced (LRC) or plain lyrics from Yandex Music /tracks/{id}/lyrics. */
class YandexLyricsProvider(
    private val api: YandexApiClient,
    private val auth: YandexAuthManager,
) {
    fun fetchLyrics(trackId: String): String? {
        if (auth.accessToken == null) return null
        val numericId = trackId.removePrefix("svc:${YandexMusicModule.Id}:").substringBefore(':').trim()
        if (numericId.isEmpty()) return null

        return requestFormat(numericId, "LRC") ?: requestFormat(numericId, "TEXT")
    }

    private fun requestFormat(numericTrackId: String, format: String): String? {
        val ts = System.currentTimeMillis() / 1000L
        val sign = YandexApiClient.hmacSha256Base64(YandexApiClient.LYRICS_SIGN_KEY, "$numericTrackId$ts")
        val res = api.getJson(
            path = "/tracks/$numericTrackId/lyrics",
            query = mapOf(
                "format" to format,
                "timeStamp" to ts.toString(),
                "sign" to sign,
            ),
        )
        val obj = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        val downloadUrl = obj.str("downloadUrl")?.takeIf { it.startsWith("http") } ?: return null
        val textResp = api.getRawAbsolute(downloadUrl) ?: return null
        if (!textResp.ok) return null
        return textResp.text.trim().takeIf { it.isNotEmpty() }
    }
}
