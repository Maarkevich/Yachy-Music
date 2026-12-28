package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.CatalogTrack
import com.mochyy.mochymusic.module.DiagnosticStep
import com.mochyy.mochymusic.module.MatchedTrack
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.SourceStream
import com.mochyy.mochymusic.module.StreamFormat
import com.mochyy.mochymusic.module.TrackMatcher
import com.mochyy.mochymusic.module.TrackQuery
import com.mochyy.mochymusic.module.yandexmusic.YandexApiClient.Companion.str
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves playable audio stream URLs from Yandex Music.
 *
 * Strategy:
 * 1. Never caches direct stream URLs long-term because Yandex download-info links expire quickly (~60s).
 * 2. When requested quality is "lossless" or "auto" with an active Yandex Plus subscription, tries
 *    /get-file-info with unencrypted transport="raw" first (strictly no DRM bypass / no encraw).
 *    Only reports FLAC if the server explicitly confirms codec="flac" or "flac-mp4" on a raw URL.
 * 3. Primary/fallback path uses /tracks/{trackId}/download-info -> fresh XML fetch -> MD5 signature ->
 *    direct progressive HTTPS URL (MP3 320 / 192 / AAC).
 */
class YandexStreamResolver(
    private val api: YandexApiClient,
    private val auth: YandexAuthManager,
    private val searchRepository: YandexSearchRepository,
    private val playlistRepository: YandexPlaylistRepository,
) {
    private val trackMetaCache = ConcurrentHashMap<String, YandexTrack>()
    private val matchCache = ConcurrentHashMap<String, YandexTrack>()
    private val missCache = ConcurrentHashMap<String, Long>()

    fun clearCaches() {
        trackMetaCache.clear()
        matchCache.clear()
        missCache.clear()
    }

    fun cacheTrack(track: YandexTrack) {
        trackMetaCache[track.id] = track
    }

    fun cachedTrack(trackId: String): YandexTrack? = trackMetaCache[trackId.substringBefore(':')]

    /** Resolves an exact Yandex track ID without fuzzy text search. */
    fun resolveByTrackId(
        rawTrackId: String,
        fallbackQuery: TrackQuery?,
        picks: Map<String, String>,
        report: (DiagnosticStep) -> Unit = {},
    ): ResolveResult {
        if (auth.accessToken == null) {
            report(DiagnosticStep("Account", false, "Sign in to Yandex ID first"))
            return ResolveResult.Unavailable("Not signed in to Yandex Music")
        }
        val cleanId = rawTrackId
            .removePrefix("svc:${YandexMusicModule.Id}:")
            .substringBefore(':')
            .trim()
        if (cleanId.isEmpty()) {
            return ResolveResult.NotFound("Empty Yandex track ID")
        }

        val track = trackMetaCache[cleanId]
            ?: playlistRepository.fetchTracksByIds(listOf(cleanId)).firstOrNull()?.also { trackMetaCache[it.id] = it }
            ?: YandexTrack(
                id = cleanId,
                title = fallbackQuery?.title ?: "Track $cleanId",
                artists = fallbackQuery?.artists?.map { YandexArtist(id = "", name = it) }.orEmpty(),
                albumTitle = fallbackQuery?.album,
                durationMs = fallbackQuery?.durationMs,
            )

        if (!track.available && !(auth.hasPlus && track.availableForPremiumUsers)) {
            report(DiagnosticStep("Availability", false, "Track is unavailable on Yandex Music"))
            return ResolveResult.Unavailable("Track is not available in your Yandex Music account")
        }

        return openStreamForTrack(track, confidence = 1.0f, picks = picks, report = report)
    }

    /** Resolves a TrackQuery (exact if videoId is a Yandex track ID, otherwise search + TrackMatcher). */
    fun resolve(
        query: TrackQuery,
        picks: Map<String, String>,
        report: (DiagnosticStep) -> Unit = {},
    ): ResolveResult {
        if (auth.accessToken == null) {
            report(DiagnosticStep("Account", false, "Sign in to Yandex ID first"))
            return ResolveResult.Unavailable("Not signed in to Yandex Music")
        }

        // Fast-path: if the TrackQuery already carries a Yandex Music media ID, resolve directly.
        val directId = query.videoId?.takeIf { it.startsWith("svc:${YandexMusicModule.Id}:") }
        if (directId != null) {
            return resolveByTrackId(directId, query, picks, report)
        }

        val cacheKey = "${query.title.lowercase()}|${query.artists.joinToString(",").lowercase()}"
        val missedAt = missCache[cacheKey]
        if (missedAt != null && System.currentTimeMillis() - missedAt < MISS_MEMORY_MS) {
            report(DiagnosticStep("Search", false, "Not found on Yandex Music"))
            return ResolveResult.NotFound("Not on Yandex Music")
        }

        report(DiagnosticStep("Search", null, "Searching Yandex Music…"))
        val matched = matchCache[cacheKey] ?: run {
            val searchText = "${query.artists.firstOrNull().orEmpty()} ${TrackMatcher.core(query.title)}".trim()
            val results = searchRepository.search(searchText, type = "track", limit = 10).tracks
            val catalogTracks = results.map { t ->
                CatalogTrack(
                    id = t.id,
                    title = t.fullTitle,
                    artist = t.artistNames,
                    album = t.albumTitle,
                    durationMs = t.durationMs,
                ) to t
            }
            val best = TrackMatcher.ranked(query, catalogTracks.map { it.first }).firstOrNull()
                ?.let { scored -> catalogTracks.firstOrNull { it.first === scored.track }?.second to scored.score }

            if (best == null || best.first == null) {
                missCache[cacheKey] = System.currentTimeMillis()
                report(DiagnosticStep("Search", false, "No matching track on Yandex Music"))
                return ResolveResult.NotFound("No matching track on Yandex Music")
            }
            val found = best.first!!
            matchCache[cacheKey] = found
            trackMetaCache[found.id] = found
            found
        }

        val score = TrackMatcher.score(
            query,
            CatalogTrack(
                id = matched.id,
                title = matched.fullTitle,
                artist = matched.artistNames,
                album = matched.albumTitle,
                durationMs = matched.durationMs,
            ),
        )
        return openStreamForTrack(matched, confidence = score, picks = picks, report = report)
    }

    private fun openStreamForTrack(
        track: YandexTrack,
        confidence: Float,
        picks: Map<String, String>,
        report: (DiagnosticStep) -> Unit,
    ): ResolveResult {
        report(DiagnosticStep("Track", true, "${track.fullTitle} · ${track.artistNames}"))
        report(DiagnosticStep("Stream", null, "Requesting Yandex Music stream…"))

        val qualityPick = picks[YandexMusicModule.ChoiceQuality] ?: YandexMusicModule.OptionAuto

        // Optional /get-file-info (raw unencrypted transport only) when Lossless or Auto with Plus
        if (auth.hasPlus && (qualityPick == YandexMusicModule.OptionLossless || qualityPick == YandexMusicModule.OptionAuto)) {
            val rawFileInfo = fetchRawFileInfo(
                trackId = track.id,
                quality = if (qualityPick == YandexMusicModule.OptionLossless) "lossless" else "hq",
            )
            if (rawFileInfo != null) {
                val (codecLabel, qualityLabel) = formatCodecAndQuality(rawFileInfo.codec, rawFileInfo.bitrateKbps)
                report(DiagnosticStep("Stream", true, "$qualityLabel (direct raw)"))
                return ResolveResult.Found(
                    SourceStream(
                        url = rawFileInfo.url,
                        format = StreamFormat.Progressive,
                        headers = STREAM_HEADERS,
                        sourceLabel = "Yandex Music",
                        qualityLabel = qualityLabel,
                        codec = codecLabel,
                        sampleRateHz = if (codecLabel == "FLAC") 44_100 else 44_100,
                        matched = MatchedTrack(
                            id = track.id,
                            title = track.fullTitle,
                            artist = track.artistNames,
                            album = track.albumTitle,
                            durationMs = track.durationMs,
                            confidence = confidence,
                        ),
                    ),
                )
            }
        }

        // Standard /tracks/{trackId}/download-info path
        val options = fetchDownloadOptions(track.id)
        if (options.isEmpty()) {
            val reason = if (!auth.hasPlus) {
                "No full audio stream available (active Yandex Plus subscription may be required)"
            } else {
                "Yandex Music returned no playable streams for this track"
            }
            report(DiagnosticStep("Stream", false, reason))
            return ResolveResult.Unavailable(reason)
        }

        val fullOptions = options.filterNot { it.preview }
        val pool = fullOptions.ifEmpty { options }
        val chosen = selectDownloadOption(pool, qualityPick)
        val directUrl = resolveDirectDownloadUrl(chosen.downloadInfoUrl)
        if (directUrl == null) {
            report(DiagnosticStep("Stream", false, "Failed to resolve signed audio URL from Yandex CDN"))
            return ResolveResult.Unavailable("Could not resolve Yandex audio stream URL")
        }

        val (codecLabel, baseQuality) = formatCodecAndQuality(chosen.codec, chosen.bitrateKbps)
        val qualityLabel = if (chosen.preview) "$baseQuality (Preview)" else baseQuality
        report(DiagnosticStep("Stream", true, qualityLabel))

        return ResolveResult.Found(
            SourceStream(
                url = directUrl,
                format = StreamFormat.Progressive,
                headers = STREAM_HEADERS,
                sourceLabel = "Yandex Music",
                qualityLabel = qualityLabel,
                codec = codecLabel,
                sampleRateHz = 44_100,
                matched = MatchedTrack(
                    id = track.id,
                    title = track.fullTitle,
                    artist = track.artistNames,
                    album = track.albumTitle,
                    durationMs = track.durationMs,
                    confidence = confidence,
                ),
            ),
        )
    }

    /**
     * Queries /get-file-info requesting strictly unencrypted transport="raw".
     * Never decrypts DRM/encraw payloads.
     */
    internal fun fetchRawFileInfo(trackId: String, quality: String): YandexFileInfoResult? {
        val codecs = if (quality == "lossless") {
            listOf("flac", "flac-mp4", "aac-mp4", "aac", "mp3")
        } else {
            listOf("aac-mp4", "aac", "mp3")
        }
        val transport = "raw"
        val ts = System.currentTimeMillis() / 1000L
        val signPayload = "$ts$trackId$quality${codecs.joinToString("")}$transport"
        val sign = YandexApiClient.hmacSha256Base64(YandexApiClient.FILE_INFO_SIGN_KEY, signPayload).dropLast(1)

        val res = api.getJson(
            path = "/get-file-info",
            query = mapOf(
                "ts" to ts.toString(),
                "trackId" to trackId,
                "quality" to quality,
                "codecs" to codecs.joinToString(","),
                "transports" to transport,
                "sign" to sign,
            ),
            extraHeaders = mapOf("X-Yandex-Music-Client" to YandexApiClient.DESKTOP_CLIENT_HEADER),
        )
        val root = (res as? YandexApiResult.Ok)?.data as? JsonObject ?: return null
        val info = (root["downloadInfo"] as? JsonObject) ?: root
        val returnedTransport = info.str("transport")?.lowercase() ?: transport
        if (returnedTransport != "raw") return null

        val url = info.str("url")?.takeIf { it.startsWith("https://") }
            ?: (info["urls"] as? JsonArray)?.firstOrNull()?.let { (it as? JsonPrimitive)?.content }
                ?.takeIf { it.startsWith("https://") }
            ?: return null

        val codec = info.str("codec")?.lowercase() ?: return null
        val bitrate = (info["bitrate"] as? JsonPrimitive)?.intOrNull ?: 0
        val returnedQuality = info.str("quality") ?: quality
        return YandexFileInfoResult(
            url = url,
            codec = codec,
            bitrateKbps = bitrate,
            quality = returnedQuality,
            transport = returnedTransport,
        )
    }

    internal fun fetchDownloadOptions(trackId: String): List<YandexDownloadOption> {
        val res = api.getJson("/tracks/$trackId/download-info")
        val arr = (res as? YandexApiResult.Ok)?.data as? JsonArray ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val url = obj.str("downloadInfoUrl")?.takeIf { it.startsWith("http") } ?: return@mapNotNull null
            YandexDownloadOption(
                codec = obj.str("codec")?.lowercase() ?: "mp3",
                bitrateKbps = (obj["bitrateInKbps"] as? JsonPrimitive)?.intOrNull ?: 192,
                gain = (obj["gain"] as? JsonPrimitive)?.booleanOrNull ?: false,
                preview = (obj["preview"] as? JsonPrimitive)?.booleanOrNull ?: false,
                downloadInfoUrl = url,
                direct = (obj["direct"] as? JsonPrimitive)?.booleanOrNull ?: false,
            )
        }
    }

    internal fun selectDownloadOption(options: List<YandexDownloadOption>, qualityPick: String): YandexDownloadOption {
        val mp3Preferred = options.filter { it.codec == "mp3" }.ifEmpty { options }
        return when (qualityPick) {
            YandexMusicModule.OptionStandard -> {
                mp3Preferred.minByOrNull { kotlin.math.abs(it.bitrateKbps - 192) } ?: options.first()
            }
            YandexMusicModule.OptionHigh,
            YandexMusicModule.OptionLossless,
            YandexMusicModule.OptionAuto,
            -> {
                mp3Preferred.maxByOrNull { it.bitrateKbps } ?: options.maxByOrNull { it.bitrateKbps } ?: options.first()
            }
            else -> mp3Preferred.maxByOrNull { it.bitrateKbps } ?: options.first()
        }
    }

    internal fun resolveDirectDownloadUrl(downloadInfoUrl: String): String? {
        val response = api.getRawAbsolute(downloadInfoUrl) ?: return null
        if (!response.ok) return null
        return buildDirectUrlFromXml(response.text)
    }

    /**
     * Parses Yandex's download-info XML document (<host>, <path>, <ts>, <s>) and builds
     * the signed direct audio URL: https://{host}/get-mp3/{md5(salt + path[1..] + s)}/{ts}{path}
     */
    internal fun buildDirectUrlFromXml(xml: String): String? {
        val host = extractXmlTag(xml, "host") ?: return null
        val path = extractXmlTag(xml, "path") ?: return null
        val ts = extractXmlTag(xml, "ts") ?: return null
        val s = extractXmlTag(xml, "s") ?: return null
        val pathWithoutLeadingSlash = if (path.startsWith('/')) path.substring(1) else path
        val sign = YandexApiClient.md5Hex(YandexApiClient.DOWNLOAD_SIGN_SALT + pathWithoutLeadingSlash + s)
        val normalizedPath = if (path.startsWith('/')) path else "/$path"
        return "https://$host/get-mp3/$sign/$ts$normalizedPath"
    }

    private fun extractXmlTag(xml: String, tag: String): String? {
        val regex = Regex("<$tag>([^<]+)</$tag>")
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    internal fun formatCodecAndQuality(rawCodec: String, bitrateKbps: Int): Pair<String, String> {
        val lower = rawCodec.lowercase()
        val codec = when {
            lower.startsWith("flac") -> "FLAC"
            lower.startsWith("he-aac") -> "HE-AAC"
            lower.startsWith("aac") -> "AAC"
            lower.startsWith("mp3") -> "MP3"
            else -> rawCodec.uppercase()
        }
        val label = when {
            codec == "FLAC" && bitrateKbps > 0 -> "FLAC · $bitrateKbps kbps"
            codec == "FLAC" -> "FLAC"
            bitrateKbps > 0 -> "$codec $bitrateKbps"
            else -> codec
        }
        return codec to label
    }

    companion object {
        private const val MISS_MEMORY_MS = 20L * 60L * 1000L
        private val STREAM_HEADERS = mapOf("User-Agent" to YandexApiClient.USER_AGENT)
    }
}
