package app.toque.core

import app.toque.core.json.Json
import app.toque.core.spotify.SpotifyClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class SpotifyClientTest {
    @Test
    fun pkceAndAuthRequestUseLoopbackRedirectUri() {
        val (verifier, challenge) = SpotifyClient.pkcePair()
        assertTrue(verifier.length >= 43)
        assertFalse(verifier.contains('='))
        val expected = SpotifyClient.base64UrlNoPad(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(expected, challenge)

        val req = SpotifyClient.createAuthRequest("my-client-id")
        assertTrue(req.url.contains("client_id=my-client-id"))
        assertTrue(req.url.contains("redirect_uri=http%3A%2F%2F127.0.0.1%3A8888%2Fcallback"))
        assertTrue(req.url.contains("code_challenge_method=S256"))
        assertFalse(req.url.contains("localhost"))
    }

    @Test
    fun extractCodeHandlesUrlsStateAndBareCode() {
        assertEquals(
            "AQD123456789",
            SpotifyClient.extractCodeFromCallback("http://127.0.0.1:8888/callback?code=AQD123456789&state=abc", "abc"),
        )
        assertEquals(
            "AQD123456789",
            SpotifyClient.extractCodeFromCallback("http://192.168.31.226:8888/callback?code=AQD123456789&state=abc", "abc"),
        )
        assertNull(
            SpotifyClient.extractCodeFromCallback("http://127.0.0.1:8888/callback?code=AQD123456789&state=wrong", "abc"),
        )
        assertNull(
            SpotifyClient.extractCodeFromCallback("http://127.0.0.1:8888/callback?error=access_denied", "abc"),
        )
        assertEquals("AQD_bare_code_123", SpotifyClient.extractCodeFromCallback("AQD_bare_code_123", "abc"))
    }

    @Test
    fun parsesPlaybackDevicesPlaylistsRecentAndSearch() {
        val playbackJson = """{
          "is_playing": true,
          "progress_ms": 45000,
          "shuffle_state": true,
          "repeat_state": "context",
          "device": {"id": "dev1", "name": "Kuchnia", "type": "Speaker", "is_active": true, "volume_percent": 65},
          "item": {
            "id": "t1",
            "uri": "spotify:track:t1",
            "name": "Test Song",
            "duration_ms": 180000,
            "artists": [{"name": "Artist A"}, {"name": "Artist B"}],
            "album": {"name": "Album X", "images": [{"url": "https://img/a.jpg"}]}
          }
        }"""
        val pb = SpotifyClient.parsePlayback(Json.parse(playbackJson) as Map<String, Any?>)
        assertTrue(pb.isPlaying)
        assertEquals(45000, pb.progressMs)
        assertTrue(pb.shuffle)
        assertEquals("Kuchnia", pb.device!!.name)
        assertEquals(65, pb.device!!.volumePercent)
        assertTrue(pb.device!!.supportsVolume)
        assertEquals("Artist A, Artist B", pb.track!!.artists)
        assertEquals("https://img/a.jpg", pb.track!!.imageUrl)

        val devicesJson = """{"devices":[{"id":"d1","name":"Phone","type":"Smartphone","is_active":false,"volume_percent":40,"supports_volume":false}]}"""
        val devs = SpotifyClient.parseDevices(Json.parse(devicesJson) as Map<String, Any?>)
        assertEquals(1, devs.size)
        assertEquals("d1", devs[0].id)
        assertFalse(devs[0].supportsVolume)

        val searchJson = """{
          "tracks": {"items": [{"id":"t2","name":"Pasta Beat","duration_ms":120000,"artists":[{"name":"Chef"}],"album":{"name":"Kitchen","images":[]}}]},
          "playlists": {"items": [null, {"id":"p1","name":"Cooking Hits","owner":{"display_name":"Spotify"},"tracks":{"total":42},"images":[{"url":"https://img/p.jpg"}]}]}
        }"""
        val sr = SpotifyClient.parseSearch(Json.parse(searchJson) as Map<String, Any?>)
        assertEquals(1, sr.tracks.size)
        assertEquals("Pasta Beat", sr.tracks[0].name)
        assertEquals(1, sr.playlists.size)
        assertEquals(42, sr.playlists[0].trackCount)

        val recentJson = """{"items":[
          {"track":{"id":"t1","name":"Song 1","duration_ms":1000,"artists":[{"name":"A"}],"album":{"name":"Al","images":[]}}},
          {"track":{"id":"t1","name":"Song 1","duration_ms":1000,"artists":[{"name":"A"}],"album":{"name":"Al","images":[]}}},
          {"track":{"id":"t3","name":"Song 3","duration_ms":2000,"artists":[{"name":"B"}],"album":{"name":"Al","images":[]}}}
        ]}"""
        val recent = SpotifyClient.parseRecentlyPlayed(Json.parse(recentJson) as Map<String, Any?>)
        assertEquals(listOf("t1", "t3"), recent.map { it.id })
        assertNotNull(recent[0].uri)
    }

    @Test
    fun mapsHttpErrorsWithSpecificReasonsAndFallbackDetail() {
        val volErr = SpotifyClient.mapHttpError(
            403,
            """{"error":{"status":403,"message":"Player command failed: Cannot control device volume","reason":"VOLUME_CONTROL_DISALLOW"}}""",
        )
        assertTrue(volErr.volumeDisallowed)
        assertFalse(volErr.premiumRequired)

        val premErr = SpotifyClient.mapHttpError(
            403,
            """{"error":{"status":403,"message":"Premium required","reason":"PREMIUM_REQUIRED"}}""",
        )
        assertTrue(premErr.premiumRequired)

        val devErr = SpotifyClient.mapHttpError(
            404,
            """{"error":{"status":404,"message":"No active device","reason":"NO_ACTIVE_DEVICE"}}""",
        )
        assertTrue(devErr.noDevice)

        val genericErr = SpotifyClient.mapHttpError(
            403,
            """{"error":{"status":403,"message":"Custom reason"}}""",
        )
        assertTrue(genericErr.message!!.contains("Custom reason"))
    }
}
