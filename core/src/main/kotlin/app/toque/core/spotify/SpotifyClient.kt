package app.toque.core.spotify

import app.toque.core.i18n.tr
import app.toque.core.json.Json
import app.toque.core.json.bool
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

data class SpotifyTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
)

data class SpotifyProfile(
    val id: String,
    val displayName: String,
    val isPremium: Boolean,
)

data class SpotifyDevice(
    val id: String,
    val name: String,
    val type: String,
    val isActive: Boolean,
    val volumePercent: Int,
    val supportsVolume: Boolean = true,
)

data class SpotifyTrack(
    val id: String,
    val uri: String,
    val name: String,
    val artists: String,
    val album: String,
    val imageUrl: String?,
    val durationMs: Int,
)

data class SpotifyPlayback(
    val isPlaying: Boolean,
    val progressMs: Int,
    val shuffle: Boolean,
    val repeat: String,
    val track: SpotifyTrack?,
    val device: SpotifyDevice?,
)

data class SpotifyPlaylist(
    val id: String,
    val uri: String,
    val name: String,
    val owner: String,
    val trackCount: Int,
    val imageUrl: String?,
)

data class SpotifySearchResult(
    val tracks: List<SpotifyTrack>,
    val playlists: List<SpotifyPlaylist>,
)

class SpotifyException(
    message: String,
    val authError: Boolean = false,
    val noDevice: Boolean = false,
    val premiumRequired: Boolean = false,
    val volumeDisallowed: Boolean = false,
) : IOException(message)

/**
 * Pure-JVM Spotify Connect Web API client using OAuth2 Authorization Code + PKCE.
 * Compatible with Android minSdk 23 (no java.util.Base64 / java.time).
 */
class SpotifyClient(
    val clientId: String,
    initialTokens: SpotifyTokens? = null,
    private val onTokensUpdated: (SpotifyTokens) -> Unit = {},
) {
    data class AuthRequest(
        val url: String,
        val verifier: String,
        val state: String,
    )

    @Volatile
    var tokens: SpotifyTokens? = initialTokens
        private set

    fun exchangeCode(
        code: String,
        verifier: String,
        redirectUri: String = REDIRECT_URI,
    ): SpotifyTokens {
        val newTokens = requestToken(linkedMapOf(
            "grant_type" to "authorization_code",
            "client_id" to clientId.trim(),
            "code" to code.trim(),
            "redirect_uri" to redirectUri,
            "code_verifier" to verifier,
        ))
        applyTokens(newTokens)
        return newTokens
    }

    @Synchronized
    fun refresh(): SpotifyTokens {
        val cur = tokens ?: throw SpotifyException(tr("Non connecté à Spotify"), authError = true)
        if (cur.refreshToken.isBlank()) {
            throw SpotifyException(tr("Session Spotify expirée"), authError = true)
        }
        val newTokens = requestToken(
            linkedMapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to cur.refreshToken,
                "client_id" to clientId.trim(),
            ),
            fallbackRefresh = cur.refreshToken,
        )
        applyTokens(newTokens)
        return newTokens
    }

    fun getProfile(): SpotifyProfile {
        val json = requestJson("GET", "$API_BASE/me") as? Map<*, *>
            ?: throw SpotifyException(tr("Profil Spotify illisible"))
        return parseProfile(json.obj())
    }

    fun getPlaybackState(): SpotifyPlayback? {
        val json = requestJson("GET", "$API_BASE/me/player") ?: return null
        val m = json as? Map<*, *> ?: return null
        return parsePlayback(m.obj())
    }

    fun getDevices(): List<SpotifyDevice> {
        val json = requestJson("GET", "$API_BASE/me/player/devices") as? Map<*, *> ?: return emptyList()
        return parseDevices(json.obj())
    }

    fun transferPlayback(deviceId: String, play: Boolean = true) {
        val body = Json.write(linkedMapOf(
            "device_ids" to listOf(deviceId),
            "play" to play,
        ))
        requestNoContent("PUT", "$API_BASE/me/player", body)
    }

    fun play(deviceId: String? = null, contextUri: String? = null, trackUri: String? = null) {
        val qs = deviceId?.takeIf { it.isNotBlank() }?.let { "?device_id=${enc(it)}" }.orEmpty()
        val body = when {
            !contextUri.isNullOrBlank() -> Json.write(linkedMapOf("context_uri" to contextUri))
            !trackUri.isNullOrBlank() -> Json.write(linkedMapOf("uris" to listOf(trackUri)))
            else -> null
        }
        requestNoContent("PUT", "$API_BASE/me/player/play$qs", body)
    }

    fun pause(deviceId: String? = null) {
        val qs = deviceId?.takeIf { it.isNotBlank() }?.let { "?device_id=${enc(it)}" }.orEmpty()
        requestNoContent("PUT", "$API_BASE/me/player/pause$qs")
    }

    fun next(deviceId: String? = null) {
        val qs = deviceId?.takeIf { it.isNotBlank() }?.let { "?device_id=${enc(it)}" }.orEmpty()
        requestNoContent("POST", "$API_BASE/me/player/next$qs")
    }

    fun previous(deviceId: String? = null) {
        val qs = deviceId?.takeIf { it.isNotBlank() }?.let { "?device_id=${enc(it)}" }.orEmpty()
        requestNoContent("POST", "$API_BASE/me/player/previous$qs")
    }

    fun setVolume(percent: Int, deviceId: String? = null) {
        val clamped = percent.coerceIn(0, 100)
        val params = LinkedHashMap<String, String>()
        params["volume_percent"] = clamped.toString()
        deviceId?.takeIf { it.isNotBlank() }?.let { params["device_id"] = it }
        requestNoContent("PUT", "$API_BASE/me/player/volume?${formEncode(params)}")
    }

    fun setShuffle(enabled: Boolean, deviceId: String? = null) {
        val params = LinkedHashMap<String, String>()
        params["state"] = enabled.toString()
        deviceId?.takeIf { it.isNotBlank() }?.let { params["device_id"] = it }
        requestNoContent("PUT", "$API_BASE/me/player/shuffle?${formEncode(params)}")
    }

    fun getUserPlaylists(limit: Int = 40, offset: Int = 0): List<SpotifyPlaylist> {
        val qs = formEncode(linkedMapOf(
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to offset.coerceAtLeast(0).toString(),
        ))
        val json = requestJson("GET", "$API_BASE/me/playlists?$qs") as? Map<*, *> ?: return emptyList()
        return parsePlaylists(json.obj())
    }

    fun getRecentlyPlayed(limit: Int = 20): List<SpotifyTrack> {
        val qs = formEncode(linkedMapOf("limit" to limit.coerceIn(1, 50).toString()))
        val json = requestJson("GET", "$API_BASE/me/player/recently-played?$qs") as? Map<*, *> ?: return emptyList()
        return parseRecentlyPlayed(json.obj())
    }

    fun search(query: String, limit: Int = 20): SpotifySearchResult {
        val q = query.trim()
        if (q.isEmpty()) return SpotifySearchResult(emptyList(), emptyList())
        val qs = formEncode(linkedMapOf(
            "q" to q,
            "type" to "track,playlist",
            "limit" to limit.coerceIn(1, 50).toString(),
        ))
        val json = requestJson("GET", "$API_BASE/search?$qs") as? Map<*, *>
            ?: return SpotifySearchResult(emptyList(), emptyList())
        return parseSearch(json.obj())
    }

    fun downloadBytes(url: String, maxBytes: Int = 2 * 1024 * 1024): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = true
            if (c.responseCode != 200) throw SpotifyException(tr("réponse %d du serveur", c.responseCode))
            return readStream(c.inputStream, maxBytes)
        } finally {
            c.disconnect()
        }
    }

    // ------------------------------------------------------------------ private HTTP

    private fun applyTokens(t: SpotifyTokens) {
        tokens = t
        try {
            onTokensUpdated(t)
        } catch (_: Exception) {
        }
    }

    private fun ensureAccessToken(): String {
        val cur = tokens ?: throw SpotifyException(tr("Non connecté à Spotify"), authError = true)
        if (System.currentTimeMillis() >= cur.expiresAtMs - TOKEN_EXPIRY_MARGIN_MS) {
            return refresh().accessToken
        }
        return cur.accessToken
    }

    private fun requestToken(params: Map<String, String>, fallbackRefresh: String = ""): SpotifyTokens {
        val c = URL(TOKEN_URL).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.setRequestProperty("Accept", "application/json")
            c.outputStream.use { it.write(formEncode(params).toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val stream = if (code in 200..299) c.inputStream else c.errorStream
            val body = if (stream != null) String(readStream(stream, 256 * 1024), Charsets.UTF_8) else ""
            if (code !in 200..299) {
                throw SpotifyException(tr("Session Spotify expirée"), authError = true)
            }
            val obj = (Json.parse(body) as? Map<*, *>)?.obj()
                ?: throw SpotifyException(tr("Réponse Spotify invalide"), authError = true)
            val access = obj.str("access_token").orEmpty()
            val refresh = obj.str("refresh_token").orEmpty().ifBlank { fallbackRefresh }
            val expiresIn = obj.int("expires_in")?.takeIf { it > 0 } ?: 3600
            if (access.isBlank()) throw SpotifyException(tr("Réponse Spotify invalide"), authError = true)
            return SpotifyTokens(access, refresh, System.currentTimeMillis() + expiresIn * 1000L)
        } finally {
            c.disconnect()
        }
    }

    private fun requestJson(method: String, url: String, jsonBody: String? = null, retried: Boolean = false): Any? {
        val body = execute(method, url, jsonBody, retried) ?: return null
        return if (body.isBlank()) null else Json.parse(body)
    }

    private fun requestNoContent(method: String, url: String, jsonBody: String? = null, retried: Boolean = false) {
        execute(method, url, jsonBody, retried)
    }

    private fun execute(method: String, url: String, jsonBody: String?, retried: Boolean): String? {
        val token = ensureAccessToken()
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.requestMethod = method
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("Accept", "application/json")
            if (jsonBody != null) {
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            } else if (method == "POST" || method == "PUT") {
                c.setRequestProperty("Content-Length", "0")
            }
            val code = c.responseCode
            if (code == 204) return null
            if (code == 401 && !retried) {
                c.disconnect()
                refresh()
                return execute(method, url, jsonBody, retried = true)
            }
            if (code in 200..299) {
                val s = c.inputStream ?: return null
                return String(readStream(s, 4 * 1024 * 1024), Charsets.UTF_8)
            }
            val errBody = c.errorStream?.let { String(readStream(it, 128 * 1024), Charsets.UTF_8) }.orEmpty()
            throw mapHttpError(code, errBody)
        } finally {
            c.disconnect()
        }
    }

    private fun readStream(stream: java.io.InputStream, maxBytes: Int): ByteArray = stream.use { input ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            if (out.size() > maxBytes) throw SpotifyException(tr("réponse trop grande"))
        }
        out.toByteArray()
    }

    companion object {
        const val REDIRECT_URI = "http://127.0.0.1:8888/callback"
        const val CALLBACK_PORT = 8888
        const val AUTH_URL = "https://accounts.spotify.com/authorize"
        const val TOKEN_URL = "https://accounts.spotify.com/api/token"
        const val API_BASE = "https://api.spotify.com/v1"
        const val SCOPES =
            "user-read-playback-state user-modify-playback-state user-read-currently-playing " +
                "playlist-read-private playlist-read-collaborative user-library-read user-read-recently-played"
        private const val TOKEN_EXPIRY_MARGIN_MS = 120_000L
        private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val random = SecureRandom()

        private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

        fun formEncode(params: Map<String, String>): String =
            params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }

        fun base64UrlNoPad(bytes: ByteArray): String {
            val sb = StringBuilder((bytes.size * 4 + 2) / 3)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val has1 = i + 1 < bytes.size
                val has2 = i + 2 < bytes.size
                val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
                val triple = (b0 shl 16) or (b1 shl 8) or b2
                sb.append(B64[(triple ushr 18) and 0x3F])
                sb.append(B64[(triple ushr 12) and 0x3F])
                if (has1) sb.append(B64[(triple ushr 6) and 0x3F])
                if (has2) sb.append(B64[triple and 0x3F])
                i += 3
            }
            return sb.toString()
        }

        fun pkcePair(): Pair<String, String> {
            val bytes = ByteArray(48).also { random.nextBytes(it) }
            val verifier = base64UrlNoPad(bytes)
            val challenge = base64UrlNoPad(
                MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            )
            return verifier to challenge
        }

        fun createAuthRequest(clientId: String, redirectUri: String = REDIRECT_URI): AuthRequest {
            val (verifier, challenge) = pkcePair()
            val state = base64UrlNoPad(ByteArray(12).also { random.nextBytes(it) })
            val qs = formEncode(linkedMapOf(
                "client_id" to clientId.trim(),
                "response_type" to "code",
                "redirect_uri" to redirectUri,
                "scope" to SCOPES,
                "state" to state,
                "code_challenge_method" to "S256",
                "code_challenge" to challenge,
            ))
            return AuthRequest("$AUTH_URL?$qs", verifier, state)
        }

        fun extractCodeFromCallback(input: String, expectedState: String? = null): String? {
            val raw = input.trim()
            if (raw.isEmpty()) return null
            if (!raw.contains('?') && !raw.contains('=')) {
                return raw.takeIf { it.length >= 8 }
            }
            val query = raw.substringAfter('?', raw)
            val params = LinkedHashMap<String, String>()
            for (part in query.split('&')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(part.substring(idx + 1).substringBefore('#'), "UTF-8")
                params[k] = v
            }
            if (!params["error"].isNullOrBlank()) return null
            val gotState = params["state"]
            if (expectedState != null && gotState != null && gotState != expectedState) return null
            return params["code"]?.takeIf { it.isNotBlank() }
        }

        private fun pickImage(images: List<Any?>): String? {
            if (images.isEmpty()) return null
            val urls = images.mapNotNull { (it as? Map<*, *>)?.obj()?.str("url")?.takeIf { u -> u.isNotBlank() } }
            return urls.firstOrNull()
        }

        fun parseProfile(m: Map<String, Any?>): SpotifyProfile {
            val id = m.str("id").orEmpty()
            val name = m.str("display_name")?.takeIf { it.isNotBlank() } ?: id
            val product = m.str("product").orEmpty()
            return SpotifyProfile(id, name, product.equals("premium", ignoreCase = true))
        }

        fun mapHttpError(code: Int, errBody: String): SpotifyException {
            if (code == 401) return SpotifyException(tr("Session Spotify expirée"), authError = true)
            if (code == 403 && errBody.contains("VOLUME_CONTROL_DISALLOW", true)) {
                return SpotifyException(tr("Volume non réglable sur cet appareil"), volumeDisallowed = true)
            }
            if (code == 403 && (errBody.contains("PREMIUM_REQUIRED", true) || errBody.contains("Restricted", true))) {
                return SpotifyException(tr("Spotify Premium requis pour contrôler la lecture"), premiumRequired = true)
            }
            if (code == 404 && errBody.contains("NO_ACTIVE_DEVICE", true)) {
                return SpotifyException(tr("Aucun appareil Spotify actif"), noDevice = true)
            }
            val detail = try {
                ((Json.parse(errBody) as? Map<*, *>)?.get("error") as? Map<*, *>)?.obj()?.str("message")
                    ?.takeIf { it.isNotBlank() }
            } catch (_: Exception) {
                null
            }
            return if (detail != null) {
                SpotifyException("${tr("réponse %d du serveur", code)} ($detail)")
            } else {
                SpotifyException(tr("réponse %d du serveur", code))
            }
        }

        fun parseDevice(m: Map<String, Any?>): SpotifyDevice? {
            val id = m.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val name = m.str("name")?.takeIf { it.isNotBlank() } ?: id
            val type = m.str("type").orEmpty()
            val active = m.bool("is_active") ?: false
            val vol = (m.int("volume_percent") ?: 50).coerceIn(0, 100)
            val supportsVol = m.bool("supports_volume") ?: true
            return SpotifyDevice(id, name, type, active, vol, supportsVol)
        }

        fun parseDevices(m: Map<String, Any?>): List<SpotifyDevice> =
            m["devices"].list().mapNotNull { (it as? Map<*, *>)?.obj()?.let(::parseDevice) }

        fun parseTrack(m: Map<String, Any?>): SpotifyTrack? {
            val id = m.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val name = m.str("name")?.takeIf { it.isNotBlank() } ?: return null
            val uri = m.str("uri")?.takeIf { it.isNotBlank() } ?: "spotify:track:$id"
            val artists = m["artists"].list()
                .mapNotNull { (it as? Map<*, *>)?.obj()?.str("name")?.takeIf { s -> s.isNotBlank() } }
                .joinToString(", ")
            val albumObj = (m["album"] as? Map<*, *>)?.obj()
            val album = albumObj?.str("name").orEmpty()
            val imageUrl = albumObj?.let { pickImage(it["images"].list()) }
            val durationMs = (m.int("duration_ms") ?: 0).coerceAtLeast(0)
            return SpotifyTrack(id, uri, name, artists, album, imageUrl, durationMs)
        }

        fun parsePlayback(m: Map<String, Any?>): SpotifyPlayback {
            val playing = m.bool("is_playing") ?: false
            val progress = (m.int("progress_ms") ?: 0).coerceAtLeast(0)
            val shuffle = m.bool("shuffle_state") ?: false
            val repeat = m.str("repeat_state") ?: "off"
            val track = (m["item"] as? Map<*, *>)?.obj()?.let(::parseTrack)
            val device = (m["device"] as? Map<*, *>)?.obj()?.let(::parseDevice)
            return SpotifyPlayback(playing, progress, shuffle, repeat, track, device)
        }

        fun parsePlaylist(m: Map<String, Any?>): SpotifyPlaylist? {
            val id = m.str("id")?.takeIf { it.isNotBlank() } ?: return null
            val name = m.str("name")?.takeIf { it.isNotBlank() } ?: return null
            val uri = m.str("uri")?.takeIf { it.isNotBlank() } ?: "spotify:playlist:$id"
            val owner = (m["owner"] as? Map<*, *>)?.obj()?.str("display_name").orEmpty()
            val count = (m["tracks"] as? Map<*, *>)?.obj()?.int("total") ?: 0
            val imageUrl = pickImage(m["images"].list())
            return SpotifyPlaylist(id, uri, name, owner, count, imageUrl)
        }

        fun parsePlaylists(m: Map<String, Any?>): List<SpotifyPlaylist> =
            m["items"].list().mapNotNull { (it as? Map<*, *>)?.obj()?.let(::parsePlaylist) }

        fun parseRecentlyPlayed(m: Map<String, Any?>): List<SpotifyTrack> {
            val seen = LinkedHashSet<String>()
            val out = ArrayList<SpotifyTrack>()
            for (raw in m["items"].list()) {
                val trackObj = ((raw as? Map<*, *>)?.obj()?.get("track") as? Map<*, *>)?.obj() ?: continue
                val t = parseTrack(trackObj) ?: continue
                if (seen.add(t.id)) out += t
            }
            return out
        }

        fun parseSearch(m: Map<String, Any?>): SpotifySearchResult {
            val tracks = (m["tracks"] as? Map<*, *>)?.obj()?.get("items").list()
                .mapNotNull { (it as? Map<*, *>)?.obj()?.let(::parseTrack) }
            val playlists = (m["playlists"] as? Map<*, *>)?.obj()?.get("items").list()
                .mapNotNull { (it as? Map<*, *>)?.obj()?.let(::parsePlaylist) }
            return SpotifySearchResult(tracks, playlists)
        }
    }
}
