package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.idString
import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Reads and updates the signed-in user's Yandex Music library:
 * liked tracks, playlists, saved albums, liked artists, and two-way playlist/like writes.
 */
class YandexPlaylistRepository(
    private val api: YandexApiClient,
    private val auth: YandexAuthManager,
    private val accountRepository: YandexAccountRepository,
) {
    private fun ensureUid(): Long? {
        auth.uid?.let { return it }
        return (accountRepository.fetchStatus() as? YandexApiResult.Ok)?.data?.uid
    }

    fun fetchTracksByIds(trackIds: List<String>): List<YandexTrack> {
        if (trackIds.isEmpty()) return emptyList()
        val out = mutableListOf<YandexTrack>()
        for (chunk in trackIds.chunked(TRACK_BATCH_SIZE)) {
            val res = api.postFormJson(
                path = "/tracks",
                form = mapOf(
                    "track-ids" to chunk.joinToString(","),
                    "with-positions" to "false",
                ),
            )
            val arr = (res as? YandexApiResult.Ok)?.data as? JsonArray ?: continue
            arr.forEach { el ->
                (el as? JsonObject)?.let(api::parseTrack)?.let(out::add)
            }
        }
        return out
    }

    fun likedTrackIds(limit: Int = 500): List<String> {
        val uid = ensureUid() ?: return emptyList()
        val res = api.getJson("/users/$uid/likes/tracks")
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return emptyList()
        val library = root["library"] as? JsonObject ?: root
        val tracks = library["tracks"] as? JsonArray ?: return emptyList()
        return tracks.take(limit).mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.idString("id") ?: return@mapNotNull null
            val albumId = obj.idString("albumId")
            if (!albumId.isNullOrBlank()) "$id:$albumId" else id
        }
    }

    fun likedTracks(limit: Int = 200): List<YandexTrack> {
        val ids = likedTrackIds(limit)
        return fetchTracksByIds(ids)
    }

    fun userPlaylists(limit: Int = 100): List<YandexPlaylist> {
        val uid = ensureUid() ?: return emptyList()
        val list = mutableListOf<YandexPlaylist>()

        // Always include the virtual "Мне нравится" (Liked tracks, kind=3) collection first
        val likedCount = likedTrackIds(limit = 1000).size
        list += YandexPlaylist(
            ownerUid = uid.toString(),
            kind = LIKED_KIND,
            title = "Мне нравится",
            description = "Понравившиеся треки Яндекс Музыки",
            trackCount = likedCount,
            ownerName = auth.displayName ?: auth.login,
            isEditable = false,
            isLiked = true,
            shareUrl = "https://music.yandex.ru/users/${auth.login ?: uid}/playlists/$LIKED_KIND",
        )

        val res = api.getJson("/users/$uid/playlists/list")
        val arr = (res as? YandexApiResult.Ok)?.data as? JsonArray
        if (arr != null) {
            arr.take(limit).forEach { el ->
                val obj = el as? JsonObject ?: return@forEach
                val pl = api.parsePlaylist(obj, uid) ?: return@forEach
                if (pl.kind != LIKED_KIND) list += pl
            }
        }
        return list
    }

    fun playlistWithTracks(ownerUid: String, kind: String): Pair<YandexPlaylist, List<YandexTrack>>? {
        if (kind == LIKED_KIND && ownerUid == ensureUid()?.toString()) {
            val tracks = likedTracks(limit = 300)
            val pl = YandexPlaylist(
                ownerUid = ownerUid,
                kind = LIKED_KIND,
                title = "Мне нравится",
                trackCount = tracks.size,
                ownerName = auth.displayName ?: auth.login,
                coverUrl = tracks.firstOrNull()?.coverUrl,
                isLiked = true,
            )
            return pl to tracks
        }
        val res = api.getJson("/users/$ownerUid/playlists/$kind", requireAuth = false)
        val obj = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        val playlist = api.parsePlaylist(obj, auth.uid) ?: return null
        val tracks = extractPlaylistTracks(obj)
        return playlist.copy(trackCount = tracks.size) to tracks
    }

    fun playlistByUuid(uuid: String): Pair<YandexPlaylist, List<YandexTrack>>? {
        val res = api.getJson("/playlist/$uuid", requireAuth = false)
        val obj = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        val playlist = api.parsePlaylist(obj, auth.uid) ?: return null
        val tracks = extractPlaylistTracks(obj)
        return playlist.copy(trackCount = tracks.size) to tracks
    }

    fun savedAlbums(limit: Int = 100): List<YandexAlbum> {
        val uid = ensureUid() ?: return emptyList()
        val res = api.getJson("/users/$uid/likes/albums")
        val arr = (res as? YandexApiResult.Ok)?.data as? JsonArray ?: return emptyList()
        val ids = arr.take(limit).mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            obj.idString("id") ?: (obj["album"] as? JsonObject)?.idString("id")
        }
        if (ids.isEmpty()) return emptyList()
        val out = mutableListOf<YandexAlbum>()
        for (chunk in ids.chunked(50)) {
            val albumsRes = api.postFormJson("/albums", mapOf("album-ids" to chunk.joinToString(",")))
            val albumsArr = (albumsRes as? YandexApiResult.Ok)?.data as? JsonArray ?: continue
            albumsArr.forEach { el ->
                (el as? JsonObject)?.let(api::parseAlbum)?.let(out::add)
            }
        }
        return out
    }

    fun likedArtists(limit: Int = 100): List<YandexArtist> {
        val uid = ensureUid() ?: return emptyList()
        val res = api.getJson("/users/$uid/likes/artists")
        val arr = (res as? YandexApiResult.Ok)?.data as? JsonArray ?: return emptyList()
        return arr.take(limit).mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            api.parseArtist((obj["artist"] as? JsonObject) ?: obj)
        }
    }

    // ---- Two-way writes ----

    fun setTrackLiked(trackId: String, liked: Boolean): Boolean {
        val uid = ensureUid() ?: return false
        val action = if (liked) "add-multiple" else "remove"
        val res = api.postFormJson(
            path = "/users/$uid/likes/tracks/$action",
            form = mapOf("track-ids" to trackId.substringBefore(':')),
        )
        return res is YandexApiResult.Ok
    }

    fun createPlaylist(title: String, visibility: String = "private"): YandexPlaylist? {
        val uid = ensureUid() ?: return null
        val res = api.postFormJson(
            path = "/users/$uid/playlists/create",
            form = mapOf("title" to title, "visibility" to visibility),
        )
        val obj = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        return api.parsePlaylist(obj, uid)
    }

    fun renamePlaylist(kind: String, newName: String): Boolean {
        val uid = ensureUid() ?: return false
        val res = api.postFormJson(
            path = "/users/$uid/playlists/$kind/name",
            form = mapOf("value" to newName),
        )
        return res is YandexApiResult.Ok
    }

    fun addTracksToPlaylist(kind: String, trackIds: List<String>): Boolean {
        val uid = ensureUid() ?: return false
        if (trackIds.isEmpty()) return true
        val current = playlistWithTracks(uid.toString(), kind)?.first ?: return false
        val fullTracks = fetchTracksByIds(trackIds)
        val tracksToInsert = if (fullTracks.isNotEmpty()) {
            fullTracks.map { it.id to it.albumId }
        } else {
            trackIds.map { id ->
                val parts = id.split(':')
                parts[0] to parts.getOrNull(1)
            }
        }
        val diff = buildJsonArray {
            addJsonObject {
                put("op", "insert")
                put("at", 0)
                putJsonArray("tracks") {
                    tracksToInsert.forEach { (id, albumId) ->
                        addJsonObject {
                            put("id", id)
                            if (!albumId.isNullOrBlank()) put("albumId", albumId)
                        }
                    }
                }
            }
        }.toString()
        val res = api.postFormJson(
            path = "/users/$uid/playlists/$kind/change",
            form = mapOf(
                "kind" to kind,
                "revision" to current.revision.toString(),
                "diff" to diff,
            ),
        )
        return res is YandexApiResult.Ok
    }

    fun removeTracksFromPlaylist(kind: String, trackIds: List<String>): Boolean {
        val uid = ensureUid() ?: return false
        val (playlist, existing) = playlistWithTracks(uid.toString(), kind) ?: return false
        val wanted = trackIds.map { it.substringBefore(':') }.toSet()
        val indices = existing.mapIndexedNotNull { idx, t -> if (t.id in wanted) idx else null }.sortedDescending()
        if (indices.isEmpty()) return true
        val diff = buildJsonArray {
            indices.forEach { idx ->
                addJsonObject {
                    put("op", "delete")
                    put("from", idx)
                    put("to", idx + 1)
                }
            }
        }.toString()
        val res = api.postFormJson(
            path = "/users/$uid/playlists/$kind/change",
            form = mapOf(
                "kind" to kind,
                "revision" to playlist.revision.toString(),
                "diff" to diff,
            ),
        )
        return res is YandexApiResult.Ok
    }

    private fun extractPlaylistTracks(obj: JsonObject): List<YandexTrack> {
        val raw = obj["tracks"] as? JsonArray ?: return emptyList()
        val direct = mutableListOf<YandexTrack>()
        val missingIds = mutableListOf<String>()
        raw.forEach { el ->
            val item = el as? JsonObject ?: return@forEach
            val trackObj = item["track"] as? JsonObject
            if (trackObj != null) {
                api.parseTrack(trackObj)?.let(direct::add)
            } else {
                val id = item.idString("id") ?: return@forEach
                val albumId = item.idString("albumId")
                missingIds += if (!albumId.isNullOrBlank()) "$id:$albumId" else id
            }
        }
        if (missingIds.isNotEmpty()) {
            direct += fetchTracksByIds(missingIds)
        }
        return direct
    }

    companion object {
        const val LIKED_KIND = "3"
        private const val TRACK_BATCH_SIZE = 100
    }
}
