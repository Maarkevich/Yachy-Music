package com.mochyy.mochymusic.module.yandexmusic

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Searches tracks, albums, artists, playlists, and suggestions in Yandex Music. */
class YandexSearchRepository(
    private val api: YandexApiClient,
) {
    fun search(
        query: String,
        type: String = "all",
        page: Int = 0,
        limit: Int = 20,
    ): YandexSearchBundle {
        val clean = query.trim()
        if (clean.isEmpty()) return YandexSearchBundle()

        val res = api.getJson(
            path = "/search",
            query = mapOf(
                "text" to clean,
                "type" to type,
                "page" to page.toString(),
                "nocorrect" to "false",
            ),
            requireAuth = false,
        )
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return YandexSearchBundle()

        val tracks = parseResultsArray(root, "tracks")
            .mapNotNull { (it as? JsonObject)?.let(api::parseTrack) }
            .take(limit)
        val albums = parseResultsArray(root, "albums")
            .mapNotNull { (it as? JsonObject)?.let(api::parseAlbum) }
            .take(limit)
        val artists = parseResultsArray(root, "artists")
            .mapNotNull { (it as? JsonObject)?.let(api::parseArtist) }
            .take(limit)
        val playlists = parseResultsArray(root, "playlists")
            .mapNotNull { (it as? JsonObject)?.let { p -> api.parsePlaylist(p) } }
            .take(limit)

        return YandexSearchBundle(
            tracks = tracks,
            albums = albums,
            artists = artists,
            playlists = playlists,
        )
    }

    fun suggestions(part: String): List<String> {
        val clean = part.trim()
        if (clean.isEmpty()) return emptyList()
        val res = api.getJson(
            path = "/search/suggest",
            query = mapOf("part" to clean),
            requireAuth = false,
        )
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return emptyList()
        return (root["suggestions"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) }
            .orEmpty()
    }

    private fun parseResultsArray(root: JsonObject, key: String): List<kotlinx.serialization.json.JsonElement> {
        val section = root[key] as? JsonObject ?: return emptyList()
        return (section["results"] as? JsonArray)?.toList().orEmpty()
    }
}
