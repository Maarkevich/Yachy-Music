package com.mochyy.mochymusic.module.yandexmusic

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Reports playback and Rotor ("Моя волна") feedback events to Yandex Music.
 * Never fakes success: returns true strictly when the server confirms the event.
 */
class YandexPlaybackReporter(
    private val api: YandexApiClient,
    private val auth: YandexAuthManager,
    private val radioRepository: YandexRadioRepository,
) {
    fun reportPlayAudio(
        trackId: String,
        albumId: String? = null,
        playlistId: String? = null,
        trackLengthSeconds: Int = 0,
        totalPlayedSeconds: Double = 0.0,
        endPositionSeconds: Double = 0.0,
        playId: String = UUID.randomUUID().toString(),
    ): Boolean {
        val uid = auth.uid ?: return false
        val nowIso = utcNowIso()
        val form = linkedMapOf(
            "track-id" to trackId.substringBefore(':'),
            "from-cache" to "false",
            "from" to "android-yachy",
            "play-id" to playId,
            "uid" to uid.toString(),
            "timestamp" to nowIso,
            "track-length-seconds" to trackLengthSeconds.coerceAtLeast(0).toString(),
            "total-played-seconds" to "%.2f".format(java.util.Locale.US, totalPlayedSeconds.coerceAtLeast(0.0)),
            "end-position-seconds" to "%.2f".format(java.util.Locale.US, endPositionSeconds.coerceAtLeast(0.0)),
            "client-now" to nowIso,
        )
        if (!albumId.isNullOrBlank()) form["album-id"] = albumId
        if (!playlistId.isNullOrBlank()) form["playlist-id"] = playlistId

        val res = api.postFormJson("/play-audio", form)
        if (res !is YandexApiResult.Ok) return false
        val primitive = (res.data as? JsonPrimitive)?.contentOrNull
        return primitive.equals("ok", ignoreCase = true)
    }

    fun reportRotorFeedback(
        stationId: String,
        type: String,
        batchId: String? = null,
        trackId: String? = null,
        totalPlayedSeconds: Double? = null,
    ): Boolean {
        val payload = buildJsonObject {
            put("type", type)
            put("timestamp", utcNowIso())
            if (!trackId.isNullOrBlank()) put("trackId", trackId)
            if (totalPlayedSeconds != null) put("totalPlayedSeconds", totalPlayedSeconds)
        }.toString()

        val query = if (!batchId.isNullOrBlank()) mapOf("batch-id" to batchId) else emptyMap()
        val res = api.postBodyJson(
            path = "/rotor/station/$stationId/feedback",
            jsonBody = payload,
            query = query,
        )
        return res is YandexApiResult.Ok
    }

    /**
     * Dispatches a high-level playback lifecycle event to both /play-audio (on finish/skip)
     * and Rotor feedback if the track came from a Rotor station ("Моя волна" / radio).
     */
    fun reportLifecycleEvent(
        trackId: String,
        event: YandexPlaybackEvent,
        playedSeconds: Double = 0.0,
        totalSeconds: Double = 0.0,
    ): Boolean {
        val cleanId = trackId.removePrefix("svc:${YandexMusicModule.Id}:").substringBefore(':')
        val rotorCtx = radioRepository.contextForTrack(cleanId)
        val compoundId = rotorCtx?.albumId?.let { "$cleanId:$it" } ?: cleanId

        var confirmed = false
        if (rotorCtx != null) {
            val rotorType = when (event) {
                YandexPlaybackEvent.STARTED -> "trackStarted"
                YandexPlaybackEvent.FINISHED -> "trackFinished"
                YandexPlaybackEvent.SKIPPED -> "skip"
            }
            confirmed = reportRotorFeedback(
                stationId = rotorCtx.stationId,
                type = rotorType,
                batchId = rotorCtx.batchId,
                trackId = compoundId,
                totalPlayedSeconds = if (event == YandexPlaybackEvent.STARTED) null else playedSeconds,
            )
        }

        if (event == YandexPlaybackEvent.FINISHED || (event == YandexPlaybackEvent.SKIPPED && playedSeconds >= 5.0)) {
            val playOk = reportPlayAudio(
                trackId = cleanId,
                albumId = rotorCtx?.albumId,
                trackLengthSeconds = totalSeconds.toInt(),
                totalPlayedSeconds = playedSeconds,
                endPositionSeconds = playedSeconds,
            )
            confirmed = confirmed || playOk
        }

        return confirmed
    }

    private fun utcNowIso(): String = DateTimeFormatter.ISO_INSTANT.format(Instant.now())
}
