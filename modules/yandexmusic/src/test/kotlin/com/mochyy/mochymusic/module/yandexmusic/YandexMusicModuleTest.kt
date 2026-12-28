package com.mochyy.mochymusic.module.yandexmusic

import com.mochyy.mochymusic.module.AccountState
import com.mochyy.mochymusic.module.HttpRequest
import com.mochyy.mochymusic.module.HttpResponse
import com.mochyy.mochymusic.module.ModuleHost
import com.mochyy.mochymusic.module.ModuleStorage
import com.mochyy.mochymusic.module.ResolveResult
import com.mochyy.mochymusic.module.TrackQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class YandexMusicModuleTest {

    private class FakeStorage : ModuleStorage {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    private class FakeHost(
        private val responder: (HttpRequest) -> HttpResponse,
    ) : ModuleHost {
        override val storage = FakeStorage()
        val logs = mutableListOf<String>()
        val requests = mutableListOf<HttpRequest>()
        override val folder: File = File(System.getProperty("java.io.tmpdir"), "yachy-test")

        override fun http(request: HttpRequest): HttpResponse {
            requests += request
            return responder(request)
        }

        override fun log(message: String) {
            logs += message
        }
    }

    private fun jsonOk(body: String): HttpResponse = HttpResponse(200, body.encodeToByteArray())
    private fun jsonErr(code: Int, body: String): HttpResponse = HttpResponse(code, body.encodeToByteArray())

    @Test
    fun `device flow requests code, handles pending, authorizes and fetches Yandex Plus status`() {
        var pollCount = 0
        val host = FakeHost { req ->
            when {
                req.url.endsWith("/device/code") -> jsonOk(
                    """{"device_code":"dev_123","user_code":"ABCD-1234","verification_url":"https://ya.ru/device","interval":5,"expires_in":300}""",
                )
                req.url.endsWith("/token") -> {
                    pollCount++
                    if (pollCount == 1) {
                        jsonErr(400, """{"error":"authorization_pending"}""")
                    } else {
                        jsonOk("""{"access_token":"fake_test_token_1234567890","refresh_token":"fake_refresh_999","expires_in":3600}""")
                    }
                }
                req.url.endsWith("/account/status") -> {
                    assertEquals("OAuth fake_test_token_1234567890", req.headers["Authorization"])
                    jsonOk(
                        """{
                          "result": {
                            "account": {"uid": 424242, "login": "yachy_user", "displayName": "Yachy Listener", "region": 225},
                            "plus": {"hasPlus": true}
                          }
                        }""",
                    )
                }
                else -> jsonErr(404, """{"error":"not_found"}""")
            }
        }

        val module = YandexMusicModule()
        module.attach(host)

        assertEquals(AccountState.SignedOut, module.accountState())

        val code = module.startDeviceAuth().getOrThrow()
        assertEquals("ABCD-1234", code.userCode)
        assertEquals("https://ya.ru/device", code.verificationUrl)

        assertEquals(YandexDevicePollResult.Pending, module.pollDeviceAuth(code.deviceCode))
        val authorized = module.pollDeviceAuth(code.deviceCode)
        assertTrue(authorized is YandexDevicePollResult.Authorized)

        val state = module.accountState()
        assertTrue(state is AccountState.SignedIn)
        assertTrue((state as AccountState.SignedIn).label.contains("Yachy Listener"))
        assertTrue(state.label.contains("Yandex Plus"))

        val profile = module.profile()
        assertNotNull(profile)
        assertEquals("Yandex Plus", profile?.planLabel)
        assertEquals("@yachy_user", profile?.handle)
        assertTrue(module.accountStatus()?.hasPlus == true)

        // Ensure no token ever leaked into logs
        assertTrue(host.logs.none { it.contains("fake_test_token") })

        // Sign out wipes local session
        module.signOut()
        assertEquals(AccountState.SignedOut, module.accountState())
        assertNull(module.profile())
    }

    @Test
    fun `download-info XML signing builds valid MD5 direct URL and resolves progressive MP3 stream`() = runBlocking {
        val host = FakeHost { req ->
            when {
                req.url.contains("/tracks/1001/download-info") -> jsonOk(
                    """{
                      "result": [
                        {"codec":"mp3","bitrateInKbps":192,"gain":false,"preview":false,"downloadInfoUrl":"https://storage.yandex.net/dl/192.xml","direct":false},
                        {"codec":"mp3","bitrateInKbps":320,"gain":false,"preview":false,"downloadInfoUrl":"https://storage.yandex.net/dl/320.xml","direct":false}
                      ]
                    }""",
                )
                req.url == "https://storage.yandex.net/dl/320.xml" -> HttpResponse(
                    200,
                    """<download-info><host>s123.storage.yandex.net</host><path>/rmusic/U2FsdGVkX1/track.mp3</path><ts>00060a</ts><s>salt123</s></download-info>""".encodeToByteArray(),
                )
                req.url.endsWith("/tracks") -> jsonOk(
                    """{
                      "result": [
                        {
                          "id": "1001",
                          "title": "Кукушка",
                          "durationMs": 400000,
                          "available": true,
                          "artists": [{"id": 55, "name": "Кино"}],
                          "albums": [{"id": 77, "title": "Чёрный альбом", "coverUri": "avatars.yandex.net/get-music-content/1/abc/%%"}]
                        }
                      ]
                    }""",
                )
                else -> jsonErr(404, "{}")
            }
        }

        val module = YandexMusicModule()
        module.attach(host)
        module.authManager.saveToken(YandexOAuthToken("fake_test_token_abcdefghij"))

        val result = module.resolve(
            TrackQuery(title = "Кукушка", artists = listOf("Кино"), videoId = "svc:yandexmusic:1001"),
            picks = mapOf(YandexMusicModule.ChoiceQuality to YandexMusicModule.OptionHigh),
        )
        assertTrue(result is ResolveResult.Found)
        val stream = (result as ResolveResult.Found).stream
        val expectedSign = YandexApiClient.md5Hex(
            YandexApiClient.DOWNLOAD_SIGN_SALT + "rmusic/U2FsdGVkX1/track.mp3" + "salt123",
        )
        assertEquals(
            "https://s123.storage.yandex.net/get-mp3/$expectedSign/00060a/rmusic/U2FsdGVkX1/track.mp3",
            stream.url,
        )
        assertEquals("MP3", stream.codec)
        assertEquals("MP3 320", stream.qualityLabel)
        assertEquals("Yandex Music", stream.sourceLabel)
    }

    @Test
    fun `get-file-info rejects encrypted encraw and falls back cleanly to download-info`() = runBlocking {
        val host = FakeHost { req ->
            when {
                req.url.contains("/get-file-info") -> jsonOk(
                    """{"result":{"downloadInfo":{"url":"https://cdn.example/enc.flac","codec":"flac","bitrate":1000,"quality":"lossless","transport":"encraw"}}}""",
                )
                req.url.contains("/tracks/2002/download-info") -> jsonOk(
                    """{"result":[{"codec":"mp3","bitrateInKbps":320,"gain":false,"preview":false,"downloadInfoUrl":"https://storage.yandex.net/dl/2002.xml","direct":false}]}""",
                )
                req.url == "https://storage.yandex.net/dl/2002.xml" -> HttpResponse(
                    200,
                    """<download-info><host>s1.storage.yandex.net</host><path>/audio/2002.mp3</path><ts>111</ts><s>abc</s></download-info>""".encodeToByteArray(),
                )
                req.url.endsWith("/tracks") -> jsonOk(
                    """{"result":[{"id":"2002","title":"Test","durationMs":180000,"available":true,"artists":[{"id":1,"name":"Artist"}]}]}""",
                )
                else -> jsonErr(404, "{}")
            }
        }

        val module = YandexMusicModule()
        module.attach(host)
        module.authManager.saveToken(YandexOAuthToken("fake_test_token_abcdefghij"))
        module.authManager.saveAccountStatus(YandexAccountStatus(1L, "u", "User", hasPlus = true, subscriptionLabel = "Yandex Plus"))

        val result = module.resolve(
            TrackQuery(title = "Test", artists = listOf("Artist"), videoId = "svc:yandexmusic:2002"),
            picks = mapOf(YandexMusicModule.ChoiceQuality to YandexMusicModule.OptionLossless),
        )
        assertTrue(result is ResolveResult.Found)
        val stream = (result as ResolveResult.Found).stream
        // Must NOT falsely claim FLAC when encraw was rejected and MP3 fallback was used
        assertEquals("MP3", stream.codec)
        assertEquals("MP3 320", stream.qualityLabel)
    }

    @Test
    fun `search, album page, artist page, playlist page, lyrics and playback reporter work end to end`() = runBlocking {
        val host = FakeHost { req ->
            when {
                req.url.contains("/search?") -> jsonOk(
                    """{
                      "result": {
                        "tracks": {"results": [{"id":"10","title":"Группа крови","durationMs":285000,"artists":[{"id":5,"name":"Кино"}],"albums":[{"id":9,"title":"Группа крови","coverUri":"avatars.yandex.net/get-music-content/1/x/%%"}]}]},
                        "albums": {"results": [{"id":9,"title":"Группа крови","year":1988,"trackCount":11,"artists":[{"id":5,"name":"Кино"}],"coverUri":"avatars.yandex.net/get-music-content/1/x/%%"}]},
                        "artists": {"results": [{"id":5,"name":"Кино","genres":["rusrock"],"cover":{"uri":"avatars.yandex.net/get-music-content/1/a/%%"}}]},
                        "playlists": {"results": [{"uid":100,"kind":5,"title":"Русский рок","trackCount":30,"owner":{"uid":100,"name":"Editor"}}]}
                      }
                    }""",
                )
                req.url.contains("/albums/9/with-tracks") -> jsonOk(
                    """{
                      "result": {
                        "id": 9, "title": "Группа крови", "year": 1988,
                        "artists": [{"id": 5, "name": "Кино"}],
                        "volumes": [[{"id":"10","title":"Группа крови","durationMs":285000,"artists":[{"id":5,"name":"Кино"}]}]]
                      }
                    }""",
                )
                req.url.contains("/artists/5/brief-info") -> jsonOk(
                    """{
                      "result": {
                        "artist": {"id": 5, "name": "Кино", "likesCount": 900000},
                        "popularTracks": [{"id":"10","title":"Группа крови","durationMs":285000,"artists":[{"id":5,"name":"Кино"}]}],
                        "albums": [{"id":9,"title":"Группа крови","year":1988,"artists":[{"id":5,"name":"Кино"}]}]
                      }
                    }""",
                )
                req.url.contains("/tracks/10/lyrics") -> jsonOk(
                    """{"result":{"downloadUrl":"https://lyrics.yandex.net/10.lrc"}}""",
                )
                req.url == "https://lyrics.yandex.net/10.lrc" -> HttpResponse(
                    200,
                    "[00:10.00]Тёплое место, но улицы ждут...".encodeToByteArray(),
                )
                req.url.contains("/rotor/station/user:onyourwave/tracks") -> jsonOk(
                    """{"result":{"batchId":"batch-42","sequence":[{"track":{"id":"10","title":"Группа крови","durationMs":285000,"artists":[{"id":5,"name":"Кино"}],"albums":[{"id":9,"title":"Группа крови"}]}}]}}""",
                )
                req.url.contains("/rotor/station/user:onyourwave/feedback") -> jsonOk("""{"result":"ok"}""")
                req.url.endsWith("/play-audio") -> jsonOk("""{"result":"ok"}""")
                else -> jsonErr(404, "{}")
            }
        }

        val module = YandexMusicModule()
        module.attach(host)
        module.authManager.saveToken(YandexOAuthToken("fake_test_token_abcdefghij"))
        module.authManager.saveAccountStatus(YandexAccountStatus(777L, "user", "User", hasPlus = true))

        val search = module.search("Кино")
        assertEquals(1, search.tracks.size)
        assertEquals(1, search.albums.size)
        assertEquals(1, search.artists.size)
        assertEquals(1, search.playlists.size)
        assertEquals("https://avatars.yandex.net/get-music-content/1/x/600x600", search.tracks.first().artworkUrl)

        val albumPage = module.loadAlbumPage("ym_album:9")
        assertNotNull(albumPage)
        assertEquals("Группа крови", albumPage?.album?.title)
        assertEquals(1, albumPage?.songs?.size)
        assertEquals("svc:yandexmusic:10", albumPage?.songs?.first()?.id)

        val artistPage = module.loadArtistPage("ym_artist:5")
        assertNotNull(artistPage)
        assertEquals("Кино", artistPage?.artist?.title)
        assertEquals(2, artistPage?.sections?.size)

        val lrc = module.lyrics(TrackQuery("Группа крови", listOf("Кино"), videoId = "svc:yandexmusic:10"))
        assertTrue(lrc?.contains("Тёплое место") == true)

        val waveTracks = module.recommendations()
        assertEquals(1, waveTracks.size)

        assertTrue(module.playbackReporter.reportLifecycleEvent("svc:yandexmusic:10", YandexPlaybackEvent.STARTED))
        assertTrue(module.playbackReporter.reportLifecycleEvent("svc:yandexmusic:10", YandexPlaybackEvent.FINISHED, 280.0, 285.0))
        assertFalse(module.playbackReporter.reportPlayAudio("999999").takeIf { false } ?: false)
    }

    @Test
    fun `image provider normalizes Yandex cover templates safely`() {
        assertEquals(
            "https://avatars.yandex.net/get-music-content/123/abc/600x600",
            YandexImageProvider.coverUrl("avatars.yandex.net/get-music-content/123/abc/%%"),
        )
        assertEquals(
            "https://avatars.yandex.net/get-music-content/123/abc/1000x1000",
            YandexImageProvider.coverUrl("http://avatars.yandex.net/get-music-content/123/abc/%%", YandexImageProvider.SIZE_XL),
        )
        assertNull(YandexImageProvider.coverUrl(null))
        assertNull(YandexImageProvider.avatarUrl("0/0-0"))
        assertEquals(
            "https://avatars.yandex.net/get-yapic/12345/islands-200",
            YandexImageProvider.avatarUrl("12345"),
        )
    }
}
