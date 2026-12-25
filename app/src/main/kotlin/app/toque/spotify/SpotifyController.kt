package app.toque.spotify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.toque.Logbook
import app.toque.Prefs
import app.toque.core.i18n.tr
import app.toque.core.spotify.SpotifyClient
import app.toque.core.spotify.SpotifyDevice
import app.toque.core.spotify.SpotifyException
import app.toque.core.spotify.SpotifyPlayback
import app.toque.core.spotify.SpotifyPlaylist
import app.toque.core.spotify.SpotifyProfile
import app.toque.core.spotify.SpotifySearchResult
import app.toque.core.spotify.SpotifyTokens
import app.toque.core.spotify.SpotifyTrack
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Contrôleur Spotify Connect (OAuth2 PKCE + Web API) avec serveur de rappel temporaire
 * sur le port 8888 pour permettre la connexion par QR code depuis un téléphone.
 */
class SpotifyController(
    private val prefs: Prefs,
    private val log: Logbook,
) {
    private fun storedTokens(): SpotifyTokens? {
        if (!prefs.spotifyLoggedIn) return null
        return SpotifyTokens(prefs.spotifyAccessToken, prefs.spotifyRefreshToken, prefs.spotifyExpiresAtMs)
    }

    private fun saveTokens(t: SpotifyTokens) {
        prefs.spotifyAccessToken = t.accessToken
        prefs.spotifyRefreshToken = t.refreshToken
        prefs.spotifyExpiresAtMs = t.expiresAtMs
    }

    private fun client(clientId: String = prefs.spotifyClientId): SpotifyClient =
        SpotifyClient(clientId, storedTokens()) { updated -> saveTokens(updated) }

    fun beginAuth(clientId: String): SpotifyClient.AuthRequest {
        val clean = clientId.trim()
        require(clean.isNotEmpty()) { tr("Saisissez votre Client ID Spotify") }
        prefs.spotifyClientId = clean
        return SpotifyClient.createAuthRequest(clean)
    }

    fun completeAuth(callbackInput: String, auth: SpotifyClient.AuthRequest): SpotifyProfile {
        val code = SpotifyClient.extractCodeFromCallback(callbackInput, auth.state)
            ?: throw SpotifyException(tr("Code de connexion Spotify invalide"), authError = true)
        val c = SpotifyClient(prefs.spotifyClientId) { updated -> saveTokens(updated) }
        c.exchangeCode(code, auth.verifier)
        val profile = c.getProfile()
        prefs.spotifyUser = profile.displayName
        log.write("spotify", "connecté : ${profile.displayName} (premium=${profile.isPremium})")
        return profile
    }

    fun getPlayback(): SpotifyPlayback? = client().getPlaybackState()

    fun getDevices(): List<SpotifyDevice> = client().getDevices()

    fun transferPlayback(deviceId: String, play: Boolean = true) {
        prefs.spotifyDeviceId = deviceId
        client().transferPlayback(deviceId, play)
    }

    fun play(contextUri: String? = null, trackUri: String? = null, deviceId: String? = null) {
        val c = client()
        val preferred = deviceId?.takeIf { it.isNotBlank() } ?: prefs.spotifyDeviceId.takeIf { it.isNotBlank() }
        try {
            c.play(deviceId = preferred, contextUri = contextUri, trackUri = trackUri)
        } catch (e: SpotifyException) {
            if (!e.noDevice) throw e
            val fallback = c.getDevices().firstOrNull { it.isActive } ?: c.getDevices().firstOrNull()
                ?: throw e
            prefs.spotifyDeviceId = fallback.id
            c.play(deviceId = fallback.id, contextUri = contextUri, trackUri = trackUri)
        }
    }

    fun pause() = client().pause(prefs.spotifyDeviceId.takeIf { it.isNotBlank() })

    fun next() = client().next(prefs.spotifyDeviceId.takeIf { it.isNotBlank() })

    fun previous() = client().previous(prefs.spotifyDeviceId.takeIf { it.isNotBlank() })

    fun setVolume(percent: Int) = client().setVolume(percent, prefs.spotifyDeviceId.takeIf { it.isNotBlank() })

    fun setShuffle(enabled: Boolean) = client().setShuffle(enabled, prefs.spotifyDeviceId.takeIf { it.isNotBlank() })

    fun getPlaylists(limit: Int = 40, offset: Int = 0): List<SpotifyPlaylist> =
        client().getUserPlaylists(limit, offset)

    fun getRecentlyPlayed(limit: Int = 20): List<SpotifyTrack> =
        client().getRecentlyPlayed(limit)

    fun search(query: String, limit: Int = 20): SpotifySearchResult =
        client().search(query, limit)

    fun downloadThumbnail(url: String): Bitmap? = try {
        val bytes = client().downloadBytes(url, maxBytes = 2 * 1024 * 1024)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }

    companion object {
        fun localIpAddress(): String? {
            return try {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
                var fallback: String? = null
                while (ifaces.hasMoreElements()) {
                    val ni = ifaces.nextElement()
                    if (!ni.isUp || ni.isLoopback) continue
                    val addrs = ni.inetAddresses
                    while (addrs.hasMoreElements()) {
                        val addr = addrs.nextElement()
                        if (addr is Inet4Address && !addr.isLoopbackAddress) {
                            if (addr.isSiteLocalAddress) return addr.hostAddress
                            if (fallback == null) fallback = addr.hostAddress
                        }
                    }
                }
                fallback
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Petit serveur HTTP temporaire (port 8888) lancé uniquement pendant la connexion par QR code.
 * Accepte GET /callback?code=...&state=... depuis le robot (127.0.0.1) ou le téléphone (IP LAN).
 */
class SpotifyCallbackServer(
    private val port: Int = SpotifyClient.CALLBACK_PORT,
    private val onCallback: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    @Volatile
    private var socket: ServerSocket? = null
    private var thread: Thread? = null

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            val ss = ServerSocket().apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress("0.0.0.0", port))
                soTimeout = 1000
            }
            socket = ss
            thread = Thread {
                try {
                    while (running.get()) {
                        val client = try {
                            ss.accept()
                        } catch (_: SocketTimeoutException) {
                            continue
                        } catch (_: Exception) {
                            break
                        }
                        client.use { s ->
                            s.soTimeout = 3000
                            val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                            val firstLine = reader.readLine().orEmpty()
                            val path = firstLine.split(' ').getOrNull(1).orEmpty()
                            val ok = path.startsWith("/callback") && path.contains("code=")
                            val html = if (ok) {
                                "<!doctype html><meta charset='utf-8'><body style='font-family:sans-serif;text-align:center;padding:48px'><h2>Spotify connecté !</h2><p>Vous pouvez fermer cette page et revenir sur le robot.</p></body>"
                            } else {
                                "<!doctype html><meta charset='utf-8'><body style='font-family:sans-serif;text-align:center;padding:48px'><p>En attente de /callback…</p></body>"
                            }
                            val bytes = html.toByteArray(Charsets.UTF_8)
                            val resp = "HTTP/1.1 ${if (ok) "200 OK" else "404 Not Found"}\r\n" +
                                "Content-Type: text/html; charset=utf-8\r\n" +
                                "Content-Length: ${bytes.size}\r\n" +
                                "Connection: close\r\n\r\n"
                            s.getOutputStream().apply {
                                write(resp.toByteArray(Charsets.US_ASCII))
                                write(bytes)
                                flush()
                            }
                            if (ok) {
                                running.set(false)
                                onCallback("http://127.0.0.1:$port$path")
                            }
                        }
                    }
                } finally {
                    stop()
                }
            }.apply {
                isDaemon = true
                name = "spotify-callback"
                start()
            }
            true
        } catch (_: Exception) {
            running.set(false)
            false
        }
    }

    fun stop() {
        running.set(false)
        try {
            socket?.close()
        } catch (_: Exception) {
        }
        socket = null
    }
}
