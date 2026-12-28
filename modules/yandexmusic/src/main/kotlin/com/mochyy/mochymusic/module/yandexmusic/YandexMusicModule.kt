package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.IntegrationAlbum
import com.mochyy.mochymusic.module.IntegrationArtist
import com.mochyy.mochymusic.module.IntegrationCapability
import com.mochyy.mochymusic.module.IntegrationCategory
import com.mochyy.mochymusic.module.IntegrationHistoryEntry
import com.mochyy.mochymusic.module.IntegrationPlaylist
import com.mochyy.mochymusic.module.IntegrationProfile
import com.mochyy.mochymusic.module.IntegrationSearchResult
import com.mochyy.mochymusic.module.IntegrationShelf
import com.mochyy.mochymusic.module.IntegrationTrack
import com.mochyy.mochymusic.module.LyricsModule
import com.mochyy.mochymusic.module.ModuleChoice
import com.mochyy.mochymusic.module.ModuleFeature
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleIdentity
import com.mochyy.mochymusic.module.ModuleInfo
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.ResolvedLinkResult
import com.mochyy.mochymusic.module.ServiceIntegrationModule
import com.mochyy.mochymusic.module.SourceModule
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamOption
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.catalog.AlbumPage
import com.mochyy.mochymusic.module.catalog.ArtistPage
import com.mochyy.mochymusic.module.catalog.PlaylistPage
import com.mochyy.mochymusic.module.yandexmusic.YandexCatalogRepository.Companion.toIntegrationAlbum
import com.mochyy.mochymusic.module.yandexmusic.YandexCatalogRepository.Companion.toIntegrationPlaylist
import com.mochyy.mochymusic.module.yandexmusic.YandexCatalogRepository.Companion.toIntegrationTrack
import kotlin.concurrent.thread

/**
 * Built-in Yandex Music provider for Yachy Music.
 *
 * Implements [SourceModule], [ServiceIntegrationModule], [LyricsModule], and [ModuleIdentity]
 * so Yandex Music integrates seamlessly into Mochy's shared player, queue, Search, Home,
 * Library, Lyrics, and Integrations UI without bypassing Mochy's security model.
 */
class YandexMusicModule : SourceModule, ServiceIntegrationModule, LyricsModule, ModuleIdentity {

    override val info = ModuleInfo(
        id = Id,
        name = "Yandex Music",
        version = "1.0.0",
        description = "Yandex Music streaming, Yandex ID OAuth, My Wave, search, library, playlists, and lyrics",
        sourceUrl = "https://github.com/Maarkevich/Yachy-Music",
        author = "Yachy Music",
    )

    override val adds: Set<ModuleFeature> = setOf(
        ModuleFeature.AudioSource,
        ModuleFeature.Integration,
        ModuleFeature.Lyrics,
    )

    override val category: String = "integrations"
    override val flairs: List<String> = listOf("Yandex Plus", "My Wave", "Lyrics")

    override val integrationCapabilities: Set<IntegrationCapability> = setOf(
        IntegrationCapability.Playlists,
        IntegrationCapability.Albums,
        IntegrationCapability.LikedSongs,
        IntegrationCapability.LinkCopy,
        IntegrationCapability.LinkResolve,
        IntegrationCapability.Playback,
        IntegrationCapability.Search,
        IntegrationCapability.Recommendations,
        IntegrationCapability.MadeForYou,
        IntegrationCapability.Radio,
        IntegrationCapability.WriteLibrary,
        IntegrationCapability.WritePlaylists,
    )

    override val choices: List<ModuleChoice> = listOf(
        ModuleChoice(
            id = ChoiceQuality,
            label = "Audio quality",
            options = listOf(
                StreamOption(OptionAuto, "Auto (Best available)", "Highest unencrypted quality available for your Yandex account"),
                StreamOption(OptionLossless, "Lossless (FLAC if available)", "Requests raw FLAC with Yandex Plus, falls back to MP3 320"),
                StreamOption(OptionHigh, "High (MP3 320)", "320 kbps MP3 stream"),
                StreamOption(OptionStandard, "Standard (MP3 192)", "192 kbps MP3 stream for lower data usage"),
            ),
        ),
    )

    private lateinit var host: ModuleHost

    internal lateinit var authManager: YandexAuthManager
        private set
    internal lateinit var apiClient: YandexApiClient
        private set
    internal lateinit var accountRepository: YandexAccountRepository
        private set
    internal lateinit var searchRepository: YandexSearchRepository
        private set
    internal lateinit var playlistRepository: YandexPlaylistRepository
        private set
    internal lateinit var radioRepository: YandexRadioRepository
        private set
    internal lateinit var catalogRepository: YandexCatalogRepository
        private set
    internal lateinit var streamResolver: YandexStreamResolver
        private set
    internal lateinit var playbackReporter: YandexPlaybackReporter
        private set
    internal lateinit var lyricsProvider: YandexLyricsProvider
        private set

    override fun attach(host: ModuleHost) {
        this.host = host
        authManager = YandexAuthManager(hostProvider = { this.host })
        apiClient = YandexApiClient(hostProvider = { this.host }, authManager = authManager)
        accountRepository = YandexAccountRepository(apiClient, authManager)
        searchRepository = YandexSearchRepository(apiClient)
        playlistRepository = YandexPlaylistRepository(apiClient, authManager, accountRepository)
        radioRepository = YandexRadioRepository(apiClient)
        catalogRepository = YandexCatalogRepository(apiClient, playlistRepository, radioRepository)
        streamResolver = YandexStreamResolver(apiClient, authManager, searchRepository, playlistRepository)
        playbackReporter = YandexPlaybackReporter(apiClient, authManager, radioRepository)
        lyricsProvider = YandexLyricsProvider(apiClient, authManager)
    }

    // ---- Authentication & Account ----

    fun startDeviceAuth(deviceName: String = YandexAuthManager.DEFAULT_DEVICE_NAME): Result<YandexDeviceCode> =
        authManager.requestDeviceCode(deviceName)

    fun pollDeviceAuth(deviceCode: String): YandexDevicePollResult {
        val result = authManager.pollDeviceToken(deviceCode)
        if (result is YandexDevicePollResult.Authorized) {
            accountRepository.fetchStatus()
        }
        return result
    }

    fun signInWithOAuthToken(rawToken: String): AccountState {
        val clean = rawToken.trim().removePrefix("OAuth ").removePrefix("Bearer ").trim()
        if (clean.length < 16) return AccountState.Expired("Invalid OAuth token")
        authManager.saveToken(YandexOAuthToken(accessToken = clean))
        val verified = accountRepository.verifyAccount()
        if (verified !is AccountState.SignedIn) {
            authManager.clearSession()
        }
        return verified
    }

    fun accountStatus(): YandexAccountStatus? = authManager.cachedStatus()

    override fun accountState(): AccountState =
        if (::authManager.isInitialized) authManager.accountState() else AccountState.SignedOut

    override suspend fun verifyAccount(): AccountState = accountRepository.verifyAccount()

    override fun signOut() {
        if (::authManager.isInitialized) authManager.clearSession()
        if (::streamResolver.isInitialized) streamResolver.clearCaches()
        if (::radioRepository.isInitialized) radioRepository.clearContexts()
    }

    override fun profile(): IntegrationProfile? =
        if (::authManager.isInitialized) authManager.profile() else null

    // ---- SourceModule (Media3 / ExoPlayer Stream Resolution) ----

    override suspend fun resolve(track: TrackQuery, picks: Map<String, String>): ResolveResult =
        streamResolver.resolve(track, picks)

    override suspend fun diagnose(
        track: TrackQuery,
        picks: Map<String, String>,
        report: (DiagnosticStep) -> Unit,
    ): ResolveResult = streamResolver.resolve(track, picks, report)

    /** Direct track stream resolution when exact Yandex track ID is already known. */
    fun resolveExactTrack(trackId: String, track: TrackQuery?, picks: Map<String, String>): SourceStream? =
        (streamResolver.resolveByTrackId(trackId, track, picks) as? ResolveResult.Found)?.stream

    /** Direct catalog search used by SourceModules.searchCatalog / ProviderResults. */
    fun searchCatalog(query: String): List<CatalogTrack> {
        val bundle = searchRepository.search(query, type = "track", limit = 25)
        return bundle.tracks.map { t ->
            streamResolver.cacheTrack(t)
            CatalogTrack(
                id = t.id,
                title = t.fullTitle,
                artist = t.artistNames,
                album = t.albumTitle,
                durationMs = t.durationMs,
                thumbnailUrl = t.coverUrl,
            )
        }
    }

    // ---- Native Mochy Page Loaders (for CatalogBackend ym_* routing) ----

    fun loadAlbumPage(browseId: String): AlbumPage? = catalogRepository.loadAlbumPage(browseId)

    fun loadArtistPage(browseId: String): ArtistPage? = catalogRepository.loadArtistPage(browseId)

    fun loadPlaylistPage(playlistId: String): PlaylistPage? = catalogRepository.loadPlaylistPage(playlistId)

    // ---- Playback & Rotor Telemetry ----

    fun reportPlaybackAsync(
        trackId: String,
        event: YandexPlaybackEvent,
        playedSeconds: Double = 0.0,
        totalSeconds: Double = 0.0,
    ) {
        if (!::authManager.isInitialized || authManager.accessToken == null) return
        thread(name = "YandexReport", isDaemon = true) {
            runCatching {
                playbackReporter.reportLifecycleEvent(trackId, event, playedSeconds, totalSeconds)
            }
        }
    }

    // ---- LyricsModule ----

    override suspend fun lyrics(track: TrackQuery): String? {
        if (authManager.accessToken == null) return null
        val directId = track.videoId?.takeIf { it.startsWith("svc:$Id:") }
        val yandexId = directId ?: run {
            val query = "${track.artists.firstOrNull().orEmpty()} ${TrackMatcher.core(track.title)}".trim()
            val results = searchRepository.search(query, type = "track", limit = 5).tracks
            val mapped = results.map { CatalogTrack(it.id, it.fullTitle, it.artistNames, it.albumTitle, it.durationMs) }
            TrackMatcher.ranked(track, mapped).firstOrNull()?.track?.id
        } ?: return null
        return lyricsProvider.fetchLyrics(yandexId)
    }

    // ---- ServiceIntegrationModule ----

    override suspend fun playlists(limit: Int): List<IntegrationPlaylist> =
        playlistRepository.userPlaylists(limit).map { it.toIntegrationPlaylist() }

    override suspend fun playlistTracks(playlist: IntegrationPlaylist): List<IntegrationTrack> {
        val raw = playlist.id.removePrefix(YandexCatalogRepository.PLAYLIST_PREFIX)
        val tracks = if (':' in raw) {
            val owner = raw.substringBefore(':')
            val kind = raw.substringAfter(':')
            playlistRepository.playlistWithTracks(owner, kind)?.second.orEmpty()
        } else {
            playlistRepository.playlistByUuid(raw)?.second.orEmpty()
        }
        tracks.forEach(streamResolver::cacheTrack)
        return tracks.map { it.toIntegrationTrack() }
    }

    override suspend fun savedAlbums(limit: Int): List<IntegrationAlbum> =
        playlistRepository.savedAlbums(limit).map { it.toIntegrationAlbum() }

    override suspend fun albumTracks(album: IntegrationAlbum): List<IntegrationTrack> {
        val tracks = catalogRepository.albumWithTracks(album.id)?.second.orEmpty()
        tracks.forEach(streamResolver::cacheTrack)
        return tracks.map { it.toIntegrationTrack() }
    }

    override suspend fun listeningHistory(limit: Int): List<IntegrationHistoryEntry> = emptyList()

    override suspend fun search(query: String, limit: Int): IntegrationSearchResult {
        val bundle = searchRepository.search(query, type = "all", limit = limit)
        bundle.tracks.forEach(streamResolver::cacheTrack)
        return IntegrationSearchResult(
            tracks = bundle.tracks.map { it.toIntegrationTrack() },
            albums = bundle.albums.map { it.toIntegrationAlbum() },
            artists = bundle.artists.map { a ->
                IntegrationArtist(
                    id = a.id,
                    name = a.name,
                    genres = a.genres,
                    followers = a.likesCount,
                    artworkUrl = a.coverUrl,
                    shareUrl = a.shareUrl,
                )
            },
            playlists = bundle.playlists.map { it.toIntegrationPlaylist() },
        )
    }

    override suspend fun personalizedShelves(): List<IntegrationShelf> =
        catalogRepository.personalizedShelves()

    override suspend fun categories(): List<IntegrationCategory> =
        catalogRepository.categories()

    override suspend fun recommendations(
        seedTracks: List<String>,
        seedArtists: List<String>,
        limit: Int,
    ): List<IntegrationTrack> {
        val station = when {
            seedTracks.isNotEmpty() -> "track:${seedTracks.first().removePrefix("svc:$Id:").substringBefore(':')}"
            seedArtists.isNotEmpty() -> "artist:${seedArtists.first().removePrefix(YandexCatalogRepository.ARTIST_PREFIX)}"
            else -> YandexRadioRepository.MY_WAVE_STATION
        }
        val batch = radioRepository.stationTracks(station)
        if (batch.tracks.isNotEmpty()) {
            playbackReporter.reportRotorFeedback(
                stationId = batch.stationId,
                type = "radioStarted",
                batchId = batch.batchId,
            )
        }
        batch.tracks.forEach(streamResolver::cacheTrack)
        return batch.tracks.take(limit).map { it.toIntegrationTrack() }
    }

    override suspend fun resolveLink(url: String): ResolvedLinkResult? {
        val trimmed = url.trim()
        // Track link: https://music.yandex.ru/album/{albumId}/track/{trackId}
        TRACK_URL_REGEX.find(trimmed)?.let { m ->
            val trackId = m.groupValues[1]
            val track = playlistRepository.fetchTracksByIds(listOf(trackId)).firstOrNull() ?: return null
            streamResolver.cacheTrack(track)
            return ResolvedLinkResult(
                kind = "track",
                id = track.id,
                name = track.fullTitle,
                ownerName = track.artistNames,
                artworkUrl = track.coverUrl,
                shareUrl = track.shareUrl,
                tracks = listOf(track.toIntegrationTrack()),
            )
        }
        // Album link: https://music.yandex.ru/album/{albumId}
        ALBUM_URL_REGEX.find(trimmed)?.let { m ->
            val albumId = m.groupValues[1]
            val (album, tracks) = catalogRepository.albumWithTracks(albumId) ?: return null
            tracks.forEach(streamResolver::cacheTrack)
            return ResolvedLinkResult(
                kind = "album",
                id = album.id,
                name = album.title,
                ownerName = album.artistNames,
                artworkUrl = album.coverUrl,
                shareUrl = album.shareUrl,
                tracks = tracks.map { it.toIntegrationTrack() },
            )
        }
        // User playlist link: https://music.yandex.ru/users/{user}/playlists/{kind}
        USER_PLAYLIST_URL_REGEX.find(trimmed)?.let { m ->
            val owner = m.groupValues[1]
            val kind = m.groupValues[2]
            val (pl, tracks) = playlistRepository.playlistWithTracks(owner, kind) ?: return null
            tracks.forEach(streamResolver::cacheTrack)
            return ResolvedLinkResult(
                kind = "playlist",
                id = pl.compositeId,
                name = pl.title,
                ownerName = pl.ownerName,
                artworkUrl = pl.coverUrl,
                shareUrl = pl.shareUrl,
                tracks = tracks.map { it.toIntegrationTrack() },
            )
        }
        // UUID playlist link: https://music.yandex.ru/playlists/{uuid}
        UUID_PLAYLIST_URL_REGEX.find(trimmed)?.let { m ->
            val uuid = m.groupValues[1]
            val (pl, tracks) = playlistRepository.playlistByUuid(uuid) ?: return null
            tracks.forEach(streamResolver::cacheTrack)
            return ResolvedLinkResult(
                kind = "playlist",
                id = pl.compositeId,
                name = pl.title,
                ownerName = pl.ownerName,
                artworkUrl = pl.coverUrl,
                shareUrl = pl.shareUrl,
                tracks = tracks.map { it.toIntegrationTrack() },
            )
        }
        return null
    }

    override fun shareUrlFor(kind: String, id: String): String? {
        val clean = id.removePrefix("svc:$Id:")
            .removePrefix(YandexCatalogRepository.ALBUM_PREFIX)
            .removePrefix(YandexCatalogRepository.ARTIST_PREFIX)
            .removePrefix(YandexCatalogRepository.PLAYLIST_PREFIX)
        return when (kind) {
            "track" -> "https://music.yandex.ru/track/${clean.substringBefore(':')}"
            "album" -> "https://music.yandex.ru/album/$clean"
            "artist" -> "https://music.yandex.ru/artist/$clean"
            "playlist" -> if (':' in clean) {
                "https://music.yandex.ru/users/${clean.substringBefore(':')}/playlists/${clean.substringAfter(':')}"
            } else {
                "https://music.yandex.ru/playlists/$clean"
            }
            else -> null
        }
    }

    override suspend fun matchTrackLink(
        title: String,
        artists: List<String>,
        album: String?,
        durationMs: Long?,
        isrc: String?,
    ): String? {
        val query = TrackQuery(title = title, artists = artists, album = album, durationMs = durationMs, isrc = isrc)
        val results = searchRepository.search("${artists.firstOrNull().orEmpty()} ${TrackMatcher.core(title)}".trim(), "track", limit = 6).tracks
        val mapped = results.map { CatalogTrack(it.id, it.fullTitle, it.artistNames, it.albumTitle, it.durationMs) to it }
        val best = TrackMatcher.ranked(query, mapped.map { it.first }).firstOrNull()
            ?.let { scored -> mapped.firstOrNull { it.first === scored.track }?.second }
        return best?.shareUrl
    }

    override suspend fun setTrackLiked(trackId: String, liked: Boolean): Boolean =
        playlistRepository.setTrackLiked(trackId.removePrefix("svc:$Id:"), liked)

    override suspend fun createServicePlaylist(name: String, description: String?): IntegrationPlaylist? =
        playlistRepository.createPlaylist(name)?.toIntegrationPlaylist()

    override suspend fun renameServicePlaylist(playlistId: String, newName: String): Boolean {
        val kind = playlistId.substringAfter(':', playlistId)
        return playlistRepository.renamePlaylist(kind, newName)
    }

    override suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>): Boolean {
        val kind = playlistId.substringAfter(':', playlistId)
        return playlistRepository.addTracksToPlaylist(kind, trackIds.map { it.removePrefix("svc:$Id:") })
    }

    override suspend fun removeTracksFromPlaylist(playlistId: String, trackIds: List<String>): Boolean {
        val kind = playlistId.substringAfter(':', playlistId)
        return playlistRepository.removeTracksFromPlaylist(kind, trackIds.map { it.removePrefix("svc:$Id:") })
    }

    override fun trimMemory() {
        if (::streamResolver.isInitialized) streamResolver.clearCaches()
    }

    companion object {
        const val Id = "yandexmusic"
        const val ChoiceQuality = "quality"
        const val OptionAuto = "auto"
        const val OptionLossless = "lossless"
        const val OptionHigh = "high"
        const val OptionStandard = "standard"

        private val TRACK_URL_REGEX = Regex("""https?://music\.yandex\.(?:ru|com|by|kz|uz)/(?:album/\d+/)?track/(\d+)""")
        private val ALBUM_URL_REGEX = Regex("""https?://music\.yandex\.(?:ru|com|by|kz|uz)/album/(\d+)(?:[/?#]|$)""")
        private val USER_PLAYLIST_URL_REGEX = Regex("""https?://music\.yandex\.(?:ru|com|by|kz|uz)/users/([^/?#]+)/playlists/(\d+)""")
        private val UUID_PLAYLIST_URL_REGEX = Regex("""https?://music\.yandex\.(?:ru|com|by|kz|uz)/playlists/([a-zA-Z0-9._-]+)""")
    }
}
