package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * Interfaces with Yandex Music's Rotor engine ("Моя волна" / My Wave and seed-based stations).
 * Remembers the active station and batchId for each returned track so playback feedback is accurate.
 */
class YandexRadioRepository(
    private val api: YandexApiClient,
) {
    data class RotorContext(
        val stationId: String,
        val batchId: String?,
        val albumId: String?,
    )

    private val trackContexts = ConcurrentHashMap<String, RotorContext>()

    fun myWaveTracks(queueLastTrackId: String? = null): YandexRotorBatch =
        stationTracks(MY_WAVE_STATION, queueLastTrackId)

    fun stationTracks(stationId: String, queueLastTrackId: String? = null): YandexRotorBatch {
        val params = linkedMapOf("settings2" to "true")
        if (!queueLastTrackId.isNullOrBlank()) {
            params["queue"] = queueLastTrackId
        }
        val res = api.getJson(
            path = "/rotor/station/$stationId/tracks",
            query = params,
        )
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject
            ?: return YandexRotorBatch(stationId, null, emptyList())
        val batchId = root.str("batchId")
        val seq = root["sequence"] as? JsonArray ?: return YandexRotorBatch(stationId, batchId, emptyList())
        val tracks = seq.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val trackObj = obj["track"] as? JsonObject ?: return@mapNotNull null
            api.parseTrack(trackObj)?.also { track ->
                trackContexts[track.id] = RotorContext(
                    stationId = stationId,
                    batchId = batchId,
                    albumId = track.albumId,
                )
            }
        }
        return YandexRotorBatch(stationId = stationId, batchId = batchId, tracks = tracks)
    }

    fun contextForTrack(trackId: String): RotorContext? = trackContexts[trackId.substringBefore(':')]

    fun clearContexts() {
        trackContexts.clear()
    }

    companion object {
        const val MY_WAVE_STATION = "user:onyourwave"
    }
}
