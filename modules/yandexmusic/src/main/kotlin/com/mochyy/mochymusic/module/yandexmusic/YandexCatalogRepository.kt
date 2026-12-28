package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.IntegrationAlbum
import com.mochyy.mochymusic.module.IntegrationCategory
import com.mochyy.mochymusic.module.IntegrationPlaylist
import com.mochyy.mochymusic.module.IntegrationShelf
import com.mochyy.mochymusic.module.IntegrationTrack
import com.mochyy.mochymusic.module.catalog.AlbumItem
import com.mochyy.mochymusic.module.catalog.AlbumPage
import com.mochyy.mochymusic.module.catalog.ArtistItem
import com.mochyy.mochymusic.module.catalog.ArtistPage
import com.mochyy.mochymusic.module.catalog.ArtistSection
import com.mochyy.mochymusic.module.catalog.CatalogAlbumRef
import com.mochyy.mochymusic.module.catalog.CatalogArtistRef
import com.mochyy.mochymusic.module.catalog.PlaylistItem
import com.mochyy.mochymusic.module.catalog.PlaylistPage
import com.mochyy.mochymusic.module.catalog.SongItem
import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.idString
import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Loads Yandex Music albums, artists, playlists, charts, new releases, feed playlists,
 * and genres, converting them into both Mochy ServiceIntegration models and native CatalogModels.
 */
class YandexCatalogRepository(
    private val api: YandexApiClient,
    private val playlistRepository: YandexPlaylistRepository,
    private val radioRepository: YandexRadioRepository,
) {
    fun albumWithTracks(albumId: String): Pair<YandexAlbum, List<YandexTrack>>? {
        val cleanId = albumId.removePrefix(ALBUM_PREFIX)
        val res = api.getJson("/albums/$cleanId/with-tracks", requireAuth = false)
        val obj = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        val album = api.parseAlbum(obj) ?: return null
        val volumes = obj["volumes"] as? JsonArray ?: return album to emptyList()
        val tracks = mutableListOf<YandexTrack>()
        volumes.forEach { vol ->
            (vol as? JsonArray)?.forEach { item ->
                val tObj = item as? JsonObject ?: return@forEach
                api.parseTrack(tObj)?.let { t ->
                    tracks += t.copy(
                        albumId = t.albumId ?: album.id,
                        albumTitle = t.albumTitle ?: album.title,
                        coverUrl = t.coverUrl ?: album.coverUrl,
                    )
                }
            }
        }
        return album.copy(trackCount = tracks.size) to tracks
    }

    fun loadAlbumPage(browseId: String): AlbumPage? {
        val (album, tracks) = albumWithTracks(browseId) ?: return null
        val albumItem = album.toCatalogAlbumItem()
        return AlbumPage(
            album = albumItem,
            songs = tracks.map { it.toCatalogSongItem() },
        )
    }

    fun loadArtistPage(browseId: String): ArtistPage? {
        val artistId = browseId.removePrefix(ARTIST_PREFIX)
        val res = api.getJson("/artists/$artistId/brief-info", requireAuth = false)
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        val artistObj = root["artist"] as? JsonObject ?: return null
        val artist = api.parseArtist(artistObj) ?: return null

        val popularTracks = (root["popularTracks"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(api::parseTrack) }
            .orEmpty()
        val albums = (root["albums"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(api::parseAlbum) }
            .orEmpty()
        val alsoAlbums = (root["alsoAlbums"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(api::parseAlbum) }
            .orEmpty()
        val similarArtists = (root["similarArtists"] as? JsonArray)
            ?.mapNotNull { (it as? JsonObject)?.let(api::parseArtist) }
            .orEmpty()

        val sections = mutableListOf<ArtistSection>()
        if (popularTracks.isNotEmpty()) {
            sections += ArtistSection(
                title = "Популярные треки",
                items = popularTracks.map { it.toCatalogSongItem() },
            )
        }
        if (albums.isNotEmpty()) {
            sections += ArtistSection(
                title = "Альбомы",
                items = albums.map { it.toCatalogAlbumItem() },
            )
        }
        if (alsoAlbums.isNotEmpty()) {
            sections += ArtistSection(
                title = "Сборники и участия",
                items = alsoAlbums.take(15).map { it.toCatalogAlbumItem() },
            )
        }
        if (similarArtists.isNotEmpty()) {
            sections += ArtistSection(
                title = "Похожие исполнители",
                items = similarArtists.take(15).map { it.toCatalogArtistItem() },
            )
        }

        return ArtistPage(
            artist = artist.toCatalogArtistItem(),
            sections = sections,
            description = artist.description,
            subscriberCountText = artist.likesCount?.let { "$it" },
        )
    }

    fun loadPlaylistPage(playlistId: String): PlaylistPage? {
        val raw = playlistId.removePrefix(PLAYLIST_PREFIX)
        val pair = if (':' in raw) {
            val owner = raw.substringBefore(':')
            val kind = raw.substringAfter(':')
            playlistRepository.playlistWithTracks(owner, kind)
        } else {
            playlistRepository.playlistByUuid(raw)
        } ?: return null

        val (playlist, tracks) = pair
        return PlaylistPage(
            playlist = PlaylistItem(
                id = "$PLAYLIST_PREFIX${playlist.compositeId}",
                title = playlist.title,
                author = playlist.ownerName?.let { CatalogArtistRef(name = it) },
                songCountText = playlist.trackCount?.let { "$it" },
                thumbnail = playlist.coverUrl,
                isEditable = playlist.isEditable,
                externalShareUrl = playlist.shareUrl,
            ),
            songs = tracks.map { it.toCatalogSongItem() },
        )
    }

    fun personalizedShelves(): List<IntegrationShelf> {
        val shelves = mutableListOf<IntegrationShelf>()

        // 1. "Моя волна" (My Wave) from Rotor
        val wave = radioRepository.myWaveTracks()
        if (wave.tracks.isNotEmpty()) {
            shelves += IntegrationShelf(
                id = "ym_my_wave",
                title = "Моя волна",
                subtitle = "Яндекс Музыка",
                kind = "tracks",
                tracks = wave.tracks.map { it.toIntegrationTrack() },
            )
        }

        // 2. Personal feed playlists (Плейлист дня, Дежавю, Премьера, Тайник)
        val feedRes = api.getJson("/feed")
        val feedObj = (feedRes as? YandexApiResult.Ok)?.data as? JsonObject
        val generated = (feedObj?.get("generatedPlaylists") as? JsonArray)
            ?.mapNotNull { el ->
                val data = (el as? JsonObject)?.get("data") as? JsonObject ?: return@mapNotNull null
                api.parsePlaylist(data)?.toIntegrationPlaylist()
            }
            .orEmpty()
        if (generated.isNotEmpty()) {
            shelves += IntegrationShelf(
                id = "ym_daily_playlists",
                title = "Собрано для вас",
                subtitle = "Плейлист дня и подборки",
                kind = "playlists",
                playlists = generated,
            )
        }

        // 3. Chart
        val chartTracks = chartTracks(limit = 20)
        if (chartTracks.isNotEmpty()) {
            shelves += IntegrationShelf(
                id = "ym_chart",
                title = "Чарт Яндекс Музыки",
                subtitle = "Популярное сейчас",
                kind = "tracks",
                tracks = chartTracks.map { it.toIntegrationTrack() },
            )
        }

        // 4. New Releases
        val releases = newReleaseAlbums(limit = 16)
        if (releases.isNotEmpty()) {
            shelves += IntegrationShelf(
                id = "ym_new_releases",
                title = "Новые релизы",
                subtitle = "Свежие альбомы и синглы",
                kind = "albums",
                albums = releases.map { it.toIntegrationAlbum() },
            )
        }

        return shelves
    }

    fun chartTracks(limit: Int = 25): List<YandexTrack> {
        val res = api.getJson("/landing3/chart", requireAuth = false)
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return emptyList()
        val chart = root["chart"] as? JsonObject ?: root
        val rawTracks = chart["tracks"] as? JsonArray ?: return emptyList()
        return rawTracks.take(limit).mapNotNull { el ->
            val item = el as? JsonObject ?: return@mapNotNull null
            api.parseTrack((item["track"] as? JsonObject) ?: item)
        }
    }

    fun newReleaseAlbums(limit: Int = 20): List<YandexAlbum> {
        val res = api.getJson("/landing3/new-releases", requireAuth = false)
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return emptyList()
        val ids = (root["newReleases"] as? JsonArray)
            ?.take(limit)
            ?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            .orEmpty()
        if (ids.isEmpty()) return emptyList()
        val albumsRes = api.postFormJson("/albums", mapOf("album-ids" to ids.joinToString(",")), requireAuth = false)
        val arr = (albumsRes as? YandexApiResult.Ok)?.data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { (it as? JsonObject)?.let(api::parseAlbum) }
    }

    fun categories(): List<IntegrationCategory> {
        val res = api.getJson("/genres", requireAuth = false)
        val arr = (res as? YandexApiResult.Ok)?.data as? JsonArray ?: return emptyList()
        return arr.take(24).mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.idString("id") ?: return@mapNotNull null
            val title = obj.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val colorStr = obj.str("color")?.removePrefix("#")
            val colorHex = colorStr?.toLongOrNull(16)?.let { 0xFF000000L or it }
            IntegrationCategory(
                id = id,
                title = title,
                colorHex = colorHex,
                query = title,
            )
        }
    }

    companion object {
        const val ALBUM_PREFIX = "ym_album:"
        const val ARTIST_PREFIX = "ym_artist:"
        const val PLAYLIST_PREFIX = "ym_playlist:"

        fun YandexTrack.toCatalogSongItem(): SongItem = SongItem(
            id = "svc:${YandexMusicModule.Id}:$id",
            title = fullTitle,
            artists = artists.map { CatalogArtistRef(name = it.name, id = "$ARTIST_PREFIX${it.id}") }
                .ifEmpty { listOf(CatalogArtistRef(name = "Неизвестный исполнитель")) },
            album = albumTitle?.let { name ->
                CatalogAlbumRef(name = name, id = "$ALBUM_PREFIX${albumId ?: id}")
            },
            duration = durationMs?.let { (it / 1000L).toInt() },
            thumbnail = coverUrl.orEmpty(),
            explicit = explicit,
            externalShareUrl = shareUrl,
        )

        fun YandexAlbum.toCatalogAlbumItem(): AlbumItem = AlbumItem(
            browseId = "$ALBUM_PREFIX$id",
            playlistId = "$ALBUM_PREFIX$id",
            title = title,
            artists = artists.map { CatalogArtistRef(name = it.name, id = "$ARTIST_PREFIX${it.id}") },
            year = year,
            thumbnail = coverUrl.orEmpty(),
            explicit = explicit,
            externalShareUrl = shareUrl,
        )

        fun YandexArtist.toCatalogArtistItem(): ArtistItem = ArtistItem(
            id = "$ARTIST_PREFIX$id",
            title = name,
            thumbnail = coverUrl,
            externalShareUrl = shareUrl,
        )

        fun YandexTrack.toIntegrationTrack(): IntegrationTrack = IntegrationTrack(
            id = id,
            title = fullTitle,
            artist = artistNames,
            album = albumTitle,
            durationMs = durationMs,
            artworkUrl = coverUrl,
            shareUrl = shareUrl,
            sourceId = YandexMusicModule.Id,
        )

        fun YandexAlbum.toIntegrationAlbum(): IntegrationAlbum = IntegrationAlbum(
            id = id,
            name = title,
            artist = artistNames,
            trackCount = trackCount,
            releaseYear = year?.toString(),
            artworkUrl = coverUrl,
            shareUrl = shareUrl,
        )

        fun YandexPlaylist.toIntegrationPlaylist(): IntegrationPlaylist = IntegrationPlaylist(
            id = compositeId,
            name = title,
            description = description,
            trackCount = trackCount,
            ownerName = ownerName,
            artworkUrl = coverUrl,
            shareUrl = shareUrl,
            isLiked = isLiked,
            isEditable = isEditable,
        )
    }
}
