package app.toque.ui.screens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.spotify.SpotifyDevice
import app.toque.core.spotify.SpotifyException
import app.toque.core.spotify.SpotifyPlayback
import app.toque.core.spotify.SpotifyPlaylist
import app.toque.core.spotify.SpotifyTrack
import app.toque.spotify.SpotifyController
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.ProgressLine
import app.toque.ui.Screen
import app.toque.ui.Section
import app.toque.ui.Ui
import app.toque.ui.tap
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.ceil

/**
 * Contrôleur Spotify Connect : lecteur « En cours », choix de l'appareil,
 * contrôle du volume et Play/Pause via la molette, playlists, récents et recherche.
 */
class SpotifyScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Spotify")
    override val section = Section.SPOTIFY

    private val ctrl = SpotifyController(a.prefs, a.app.log)
    private val handler = Handler(Looper.getMainLooper())
    private var visible = false
    private var activeTab = TAB_PLAYLISTS

    private var playback: SpotifyPlayback? = null
    private var localVolume = 50
    private var pendingVolume: Int? = null
    private var volumeSupported = true
    private val sendVolumeRunnable = Runnable {
        val target = pendingVolume ?: return@Runnable
        pendingVolume = null
        Thread {
            try {
                ctrl.setVolume(target)
            } catch (e: Exception) {
                view.post {
                    if (e is SpotifyException && e.volumeDisallowed) {
                        updateVolumeEnabled(false)
                        a.toast(e.message ?: tr("Volume non réglable sur cet appareil"), Ui.WARN)
                    } else {
                        if (isNetworkError(e)) offline = true
                        a.toast(errorMessage(e), Ui.WARN)
                    }
                }
            }
        }.start()
    }
    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!visible) return
            fetchPlayback()
            handler.postDelayed(this, 4_000)
        }
    }

    // Now-playing UI
    private lateinit var rootBox: FrameLayout
    private lateinit var artImg: ImageView
    private lateinit var artPlaceholder: FrameLayout
    private lateinit var artInitials: TextView
    private lateinit var trackTitle: TextView
    private lateinit var trackSub: TextView
    private lateinit var progressLine: ProgressLine
    private lateinit var timeText: TextView
    private var timeDuration: TextView? = null
    private lateinit var deviceBtn: LinearLayout
    private lateinit var shuffleBtn: LinearLayout
    private lateinit var playBtn: LinearLayout
    private lateinit var volDownBtn: LinearLayout
    private lateinit var volUpBtn: LinearLayout
    private lateinit var volText: TextView
    private var boundArtUrl = ""

    // Bottom / side tabs
    private lateinit var tabHost: FrameLayout
    private lateinit var playlistsView: LinearLayout
    private lateinit var recentView: LinearLayout
    private lateinit var searchView: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchStatus: TextView
    private lateinit var playlistsStatus: TextView
    private lateinit var recentStatus: TextView
    private var playlistsStatusText = tr("Chargement des playlists…")
    private var recentStatusText = tr("Chargement des titres récents…")
    private var searchStatusText = ""
    private var searchQuery = ""
    private var playlists: List<SpotifyPlaylist> = emptyList()
    private var recentTracks: List<SpotifyTrack> = emptyList()
    private var searchEntries: List<MediaEntry> = emptyList()
    private var playlistsLoaded = false
    private var recentLoaded = false
    private var playlistsLoading = false
    private var recentLoading = false
    private var searchNeedsRetry = false
    private var offline = false
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val reconnectRunnable = Runnable {
        if (!visible) return@Runnable
        fetchPlayback()
        retryUnloaded()
    }
    private val playlistsAdapter = MediaAdapter { playlists.map { MediaEntry.Playlist(it) } }
    private val recentAdapter = MediaAdapter { recentTracks.map { MediaEntry.Track(it) } }
    private val searchAdapter = MediaAdapter { searchEntries }

    private var appliedLayout = ""
    private var appliedSide = ""

    override fun build(): View {
        rootBox = FrameLayout(c)
        rebuildLayout()
        return rootBox
    }

    private fun rebuildLayout() {
        rootBox.removeAllViews()
        boundArtUrl = ""
        timeDuration = null
        appliedLayout = a.prefs.spotifyLayout
        appliedSide = a.prefs.spotifyPlayerSide
        val content = if (appliedLayout == LAYOUT_HORIZONTAL) buildHorizontalLayout() else buildClassicLayout()
        rootBox.addView(content, Ui.flp())
        searchInput.setText(searchQuery)
        playlistsStatus.text = playlistsStatusText
        recentStatus.text = recentStatusText
        searchStatus.text = searchStatusText
        switchTab(activeTab)
        renderPlayback(playback)
        updateVolumeEnabled(volumeSupported)
    }

    private fun buildClassicLayout(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(2), Ui.u(22), Ui.u(8))
        root.addView(buildNowPlayingCard(), Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        root.addView(buildTabBar(height = 44), Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        root.addView(buildTabHost(columns = 4, compactSearch = false), LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        return root
    }

    private fun buildHorizontalLayout(): View {
        val root = Ui.horizontal(c, Gravity.TOP)
        root.setPadding(Ui.u(24), Ui.u(2), Ui.u(22), Ui.u(10))
        val player = buildAndroidAutoCard()
        val browse = Ui.vertical(c).apply {
            addView(buildTabBar(height = 42), Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
            addView(buildTabHost(columns = 2, compactSearch = true), LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        }
        val playerRight = a.prefs.spotifyPlayerSide == SIDE_RIGHT
        if (playerRight) {
            root.addView(browse, LinearLayout.LayoutParams(0, Ui.MATCH, 0.57f).apply { rightMargin = Ui.u(16) })
            root.addView(player, LinearLayout.LayoutParams(0, Ui.MATCH, 0.43f))
        } else {
            root.addView(player, LinearLayout.LayoutParams(0, Ui.MATCH, 0.43f).apply { rightMargin = Ui.u(16) })
            root.addView(browse, LinearLayout.LayoutParams(0, Ui.MATCH, 0.57f))
        }
        return root
    }

    private fun buildTabBar(height: Int): LinearLayout {
        val tabBar = Ui.horizontal(c)
        tabBar.addView(
            Ui.segmented(
                c,
                listOf(
                    Icon.Kind.GRID to tr("Playlists"),
                    Icon.Kind.CLOCK to tr("Récents"),
                    Icon.Kind.SEARCH to tr("Rechercher"),
                ),
                selected = activeTab,
                height = height,
            ) { pick -> switchTab(pick) },
            Ui.lp(Ui.WRAP, Ui.WRAP),
        )
        tabBar.addView(Ui.spacer(c, weight = 1f))
        tabBar.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.SYNC, height = height, textSize = 16f) {
            fetchPlayback()
            when (activeTab) {
                TAB_PLAYLISTS -> loadPlaylists()
                TAB_RECENT -> loadRecent()
                TAB_SEARCH -> runSearch()
            }
        })
        return tabBar
    }

    private fun buildTabHost(columns: Int, compactSearch: Boolean): FrameLayout {
        tabHost = FrameLayout(c)
        playlistsView = buildPlaylistsTab(columns)
        recentView = buildRecentTab(columns)
        searchView = buildSearchTab(columns, compactSearch)
        tabHost.addView(playlistsView, Ui.flp())
        tabHost.addView(recentView, Ui.flp())
        tabHost.addView(searchView, Ui.flp())
        return tabHost
    }

    private fun buildAndroidAutoCard(): View {
        val card = Ui.card(c, radius = 22f)
        card.setPadding(Ui.u(16), Ui.u(14), Ui.u(16), Ui.u(14))

        deviceBtn = Ui.button(c, tr("Appareil"), Ui.Style.SECONDARY, Icon.Kind.LINK, height = 40, textSize = 13.5f) {
            showDevicePicker()
        }.apply {
            Ui.buttonText(this)?.let { Ui.ellipsize(it, 1) }
        }
        card.addView(deviceBtn, Ui.lp(Ui.MATCH, Ui.WRAP))

        val artBox = FrameLayout(c).apply {
            background = Ui.round(Ui.SURFACE2, 20f)
            clipToOutline = true
            Ui.lift(this, 2f)
        }
        artPlaceholder = FrameLayout(c).apply { background = Ui.gradient(Ui.placeholderColors("spotify"), 0f) }
        artInitials = Ui.title(c, "♪", 46f, Ui.placeholderInk)
        artPlaceholder.addView(artInitials, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        artImg = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        artBox.addView(artPlaceholder, Ui.flp())
        artBox.addView(artImg, Ui.flp())
        val artHost = object : FrameLayout(c) {
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val wSize = MeasureSpec.getSize(widthMeasureSpec)
                val wMode = MeasureSpec.getMode(widthMeasureSpec)
                val hSize = MeasureSpec.getSize(heightMeasureSpec)
                val hMode = MeasureSpec.getMode(heightMeasureSpec)
                val availW = if (wMode == MeasureSpec.UNSPECIFIED) Ui.u(192) else wSize
                val availH = if (hMode == MeasureSpec.UNSPECIFIED) Ui.u(192) else hSize
                val side = minOf(availW, availH, Ui.u(192)).coerceAtLeast(Ui.u(84))
                val spec = MeasureSpec.makeMeasureSpec(side, MeasureSpec.EXACTLY)
                artBox.measure(spec, spec)
                setMeasuredDimension(
                    if (wMode == MeasureSpec.EXACTLY) wSize else side,
                    if (hMode == MeasureSpec.EXACTLY) hSize else side,
                )
            }
        }
        artHost.addView(artBox, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        card.addView(
            artHost,
            LinearLayout.LayoutParams(Ui.MATCH, 0, 1f).apply {
                topMargin = Ui.u(10)
                bottomMargin = Ui.u(10)
            },
        )

        trackTitle = Ui.ellipsize(Ui.text(c, tr("Aucune lecture en cours"), 19.5f, Ui.TEXT, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }, 1)
        trackSub = Ui.ellipsize(Ui.text(c, tr("Choisissez un appareil ou une playlist"), 14f, Ui.TEXT2).apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }, 1)
        card.addView(trackTitle, Ui.lp(Ui.MATCH, Ui.WRAP))
        card.addView(trackSub, Ui.lp(Ui.MATCH, Ui.WRAP, t = 3, b = 10))

        progressLine = ProgressLine(c).apply { progress = 0f; color = Ui.ACCENT; track = Ui.SURFACE3 }
        card.addView(progressLine, Ui.lp(Ui.MATCH, Ui.u(5), b = 4))
        val timeRow = Ui.horizontal(c)
        timeText = Ui.text(c, "0:00", 12f, Ui.TEXT3)
        val dur = Ui.text(c, "0:00", 12f, Ui.TEXT3)
        timeDuration = dur
        timeRow.addView(timeText)
        timeRow.addView(Ui.spacer(c, weight = 1f))
        timeRow.addView(dur)
        card.addView(timeRow, Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))

        val controls = Ui.horizontal(c, Gravity.CENTER)
        shuffleBtn = Ui.button(c, "", Ui.Style.GHOST, Icon.Kind.REVERSE, height = 44, textSize = 16f) {
            val nextShuffle = !(playback?.shuffle ?: false)
            runAction { ctrl.setShuffle(nextShuffle) }
        }
        controls.addView(shuffleBtn, Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
        controls.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.BACK, height = 48, textSize = 18f) {
            runAction { ctrl.previous() }
        }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 12))
        playBtn = Ui.button(c, "", Ui.Style.PRIMARY, Icon.Kind.PLAY, height = 58, textSize = 22f) {
            togglePlayPause()
        }
        controls.addView(playBtn, Ui.lp(Ui.WRAP, Ui.WRAP, r = 12))
        controls.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.CHEVRON, height = 48, textSize = 18f) {
            runAction { ctrl.next() }
        }, Ui.lp(Ui.WRAP, Ui.WRAP))
        card.addView(controls, Ui.lp(Ui.MATCH, Ui.WRAP))

        val volRow = Ui.horizontal(c, Gravity.CENTER)
        volDownBtn = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.MINUS, height = 38, textSize = 15f) {
            adjustVolume(-10)
        }
        volText = Ui.text(c, "50 %", 14.5f, Ui.TEXT, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER
            minWidth = Ui.u(56)
        }
        volUpBtn = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.PLUS, height = 38, textSize = 15f) {
            adjustVolume(10)
        }
        volRow.addView(volDownBtn)
        volRow.addView(volText, Ui.lp(Ui.WRAP, Ui.WRAP, l = 6, r = 6))
        volRow.addView(volUpBtn)
        card.addView(volRow, Ui.lp(Ui.MATCH, Ui.WRAP, t = 10))

        return card
    }

    override fun onShow() {
        if (appliedLayout != a.prefs.spotifyLayout || appliedSide != a.prefs.spotifyPlayerSide) {
            searchQuery = searchInput.text.toString()
            rebuildLayout()
        }
        visible = true
        registerNetworkWatch()
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
        if (!playlistsLoaded && !playlistsLoading) loadPlaylists()
    }

    override fun onHide() {
        visible = false
        unregisterNetworkWatch()
        handler.removeCallbacks(reconnectRunnable)
        handler.removeCallbacks(pollRunnable)
        handler.removeCallbacks(sendVolumeRunnable)
    }

    private fun isNetworkError(e: Throwable): Boolean {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is SpotifyException) return false
            if (cur is IOException) return true
            cur = cur.cause
        }
        return false
    }

    private fun errorMessage(e: Exception): String =
        if (isNetworkError(e)) tr("En attente du réseau…") else (e.message ?: tr("Erreur Spotify"))

    private fun retryUnloaded() {
        when (activeTab) {
            TAB_PLAYLISTS -> if (!playlistsLoaded && !playlistsLoading) loadPlaylists()
            TAB_RECENT -> if (!recentLoaded && !recentLoading) loadRecent()
            TAB_SEARCH -> if (searchNeedsRetry && searchQuery.isNotBlank()) runSearch()
        }
    }

    private fun registerNetworkWatch() {
        if (networkCallback != null) return
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    handler.removeCallbacks(reconnectRunnable)
                    handler.postDelayed(reconnectRunnable, 600)
                }

                override fun onLost(network: Network) {
                    handler.post { offline = true }
                }
            }
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        } catch (_: Throwable) {
        }
    }

    private fun unregisterNetworkWatch() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.unregisterNetworkCallback(cb)
        } catch (_: Throwable) {
        }
    }

    override fun onKnob(delta: Int): Boolean {
        if (!visible) return false
        adjustVolume(delta * 5)
        return true
    }

    override fun onKnobPress(): Boolean {
        if (!visible) return false
        togglePlayPause()
        return true
    }

    private fun buildNowPlayingCard(): View {
        val card = Ui.card(c, radius = 22f)
        card.setPadding(Ui.u(16), Ui.u(14), Ui.u(16), Ui.u(14))

        val top = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        val artBox = FrameLayout(c).apply {
            background = Ui.round(Ui.SURFACE2, 16f)
            clipToOutline = true
        }
        artPlaceholder = FrameLayout(c).apply { background = Ui.gradient(Ui.placeholderColors("spotify"), 0f) }
        artInitials = Ui.title(c, "♪", 30f, Ui.placeholderInk)
        artPlaceholder.addView(artInitials, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        artImg = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        artBox.addView(artPlaceholder, Ui.flp())
        artBox.addView(artImg, Ui.flp())
        top.addView(artBox, LinearLayout.LayoutParams(Ui.u(96), Ui.u(96)).apply { rightMargin = Ui.u(16) })

        val info = Ui.vertical(c)
        trackTitle = Ui.ellipsize(Ui.text(c, tr("Aucune lecture en cours"), 20f, Ui.TEXT, Ui.MEDIUM), 1)
        trackSub = Ui.ellipsize(Ui.text(c, tr("Choisissez un appareil ou une playlist"), 14.5f, Ui.TEXT2), 1)
        progressLine = ProgressLine(c).apply { progress = 0f; color = Ui.ACCENT; track = Ui.SURFACE3 }
        timeText = Ui.text(c, "0:00 / 0:00", 12.5f, Ui.TEXT3)
        info.addView(trackTitle, Ui.lp(b = 3))
        info.addView(trackSub, Ui.lp(b = 10))
        info.addView(progressLine, Ui.lp(Ui.MATCH, Ui.u(5), b = 5))
        info.addView(timeText)
        top.addView(info, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(16) })

        deviceBtn = Ui.button(c, tr("Appareil"), Ui.Style.SECONDARY, Icon.Kind.LINK, height = 44, textSize = 14.5f) {
            showDevicePicker()
        }.apply {
            Ui.buttonText(this)?.let {
                Ui.ellipsize(it, 1)
                it.maxWidth = Ui.u(200)
            }
        }
        top.addView(deviceBtn, Ui.lp(Ui.WRAP, Ui.WRAP))
        card.addView(top, Ui.lp(b = 10))

        val controls = Ui.horizontal(c, Gravity.CENTER_VERTICAL)
        shuffleBtn = Ui.button(c, "", Ui.Style.GHOST, Icon.Kind.REVERSE, height = 46, textSize = 16f) {
            val nextShuffle = !(playback?.shuffle ?: false)
            runAction { ctrl.setShuffle(nextShuffle) }
        }
        controls.addView(shuffleBtn, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        controls.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.BACK, height = 46, textSize = 18f) {
            runAction { ctrl.previous() }
        }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        playBtn = Ui.button(c, tr("Lecture"), Ui.Style.PRIMARY, Icon.Kind.PLAY, height = 48, textSize = 15.5f) {
            togglePlayPause()
        }.apply {
            val p = Ui.buttonText(this)?.paint
            val maxLabel = if (p != null) maxOf(p.measureText(tr("Lecture")), p.measureText(tr("Pause"))) else 0f
            minimumWidth = maxOf(Ui.u(132), ceil(maxLabel).toInt() + Ui.u(72))
        }
        controls.addView(playBtn, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        controls.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.CHEVRON, height = 46, textSize = 18f) {
            runAction { ctrl.next() }
        }, Ui.lp(Ui.WRAP, Ui.WRAP))
        controls.addView(Ui.spacer(c, weight = 1f))
        volDownBtn = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.MINUS, height = 42, textSize = 16f) {
            adjustVolume(-10)
        }
        controls.addView(volDownBtn)
        volText = Ui.text(c, "50 %", 15f, Ui.TEXT, Ui.MEDIUM).apply {
            gravity = Gravity.CENTER
            minWidth = Ui.u(58)
        }
        controls.addView(volText, Ui.lp(Ui.WRAP, Ui.WRAP, l = 4, r = 4))
        volUpBtn = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.PLUS, height = 42, textSize = 16f) {
            adjustVolume(10)
        }
        controls.addView(volUpBtn)
        card.addView(controls)
        return card
    }

    private fun switchTab(tab: Int) {
        activeTab = tab
        playlistsView.visibility = if (tab == TAB_PLAYLISTS) View.VISIBLE else View.GONE
        recentView.visibility = if (tab == TAB_RECENT) View.VISIBLE else View.GONE
        searchView.visibility = if (tab == TAB_SEARCH) View.VISIBLE else View.GONE
        if (tab == TAB_PLAYLISTS && !playlistsLoaded) loadPlaylists()
        if (tab == TAB_RECENT && !recentLoaded) loadRecent()
    }

    private fun buildPlaylistsTab(columns: Int): LinearLayout {
        val v = Ui.vertical(c)
        playlistsStatus = Ui.text(c, playlistsStatusText, 14.5f, Ui.TEXT2)
        v.addView(playlistsStatus, Ui.lp(b = 6))
        v.addView(makeGrid(playlistsAdapter, columns) { pos ->
            playlists.getOrNull(pos)?.let { playPlaylist(it) }
        }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        return v
    }

    private fun buildRecentTab(columns: Int): LinearLayout {
        val v = Ui.vertical(c)
        recentStatus = Ui.text(c, recentStatusText, 14.5f, Ui.TEXT2)
        v.addView(recentStatus, Ui.lp(b = 6))
        v.addView(makeGrid(recentAdapter, columns) { pos ->
            recentTracks.getOrNull(pos)?.let { playTrack(it) }
        }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        return v
    }

    private fun buildSearchTab(columns: Int, compact: Boolean): LinearLayout {
        val v = Ui.vertical(c)
        val bar = Ui.horizontal(c)
        val field = Ui.horizontal(c)
        field.setPadding(Ui.u(16), 0, Ui.u(6), 0)
        field.background = Ui.round(Ui.SURFACE, 24f)
        Ui.lift(field, 2f)
        field.addView(Icon(c, Icon.Kind.SEARCH, Ui.TEXT2).apply { strokeWidth = 2.1f }, LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)).apply { rightMargin = Ui.u(10) })
        searchInput = EditText(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(16.5f))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            hint = tr("Rechercher sur Spotify…")
            background = null
            setPadding(0, 0, 0, 0)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, _, _ -> runSearch(); true }
        }
        field.addView(searchInput, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        val clear = FrameLayout(c)
        clear.background = Ui.pressable(Ui.round(Ui.SURFACE2, 18f), 18f)
        clear.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2).apply { strokeWidth = 2.3f }, Ui.flp(Ui.u(15), Ui.u(15), Gravity.CENTER))
        clear.isClickable = true
        clear.tap {
            searchInput.setText("")
            searchQuery = ""
            searchNeedsRetry = false
            searchEntries = emptyList()
            searchAdapter.notifyDataSetChanged()
            searchStatusText = ""
            searchStatus.text = ""
        }
        field.addView(clear, LinearLayout.LayoutParams(Ui.u(36), Ui.u(36)))
        bar.addView(field, LinearLayout.LayoutParams(0, Ui.u(48), 1f).apply { rightMargin = Ui.u(10) })
        bar.addView(Ui.button(c, if (compact) "" else tr("Rechercher"), Ui.Style.PRIMARY, Icon.Kind.SEARCH, height = 48, textSize = 15f) {
            runSearch()
        })
        v.addView(bar, Ui.lp(b = 6))
        searchStatus = Ui.text(c, searchStatusText, 14.5f, Ui.TEXT2)
        v.addView(searchStatus, Ui.lp(b = 6))
        v.addView(makeGrid(searchAdapter, columns) { pos ->
            when (val e = searchEntries.getOrNull(pos)) {
                is MediaEntry.Track -> playTrack(e.track)
                is MediaEntry.Playlist -> playPlaylist(e.playlist)
                null -> {}
            }
        }, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        return v
    }

    private fun makeGrid(adapter: BaseAdapter, columns: Int, onClick: (Int) -> Unit): GridView = GridView(c).apply {
        numColumns = columns
        horizontalSpacing = Ui.u(12)
        verticalSpacing = Ui.u(12)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        selector = ColorDrawable(0)
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(Ui.u(2), Ui.u(2), Ui.u(2), Ui.u(10))
        clipToPadding = false
        this.adapter = adapter
        setOnItemClickListener { _, _, pos, _ -> onClick(pos) }
    }

    private fun fetchPlayback() {
        Thread {
            try {
                val pb = ctrl.getPlayback()
                view.post {
                    val wasOffline = offline
                    offline = false
                    renderPlayback(pb)
                    if (wasOffline ||
                        (activeTab == TAB_PLAYLISTS && !playlistsLoaded && !playlistsLoading) ||
                        (activeTab == TAB_RECENT && !recentLoaded && !recentLoading) ||
                        (activeTab == TAB_SEARCH && searchNeedsRetry)
                    ) {
                        retryUnloaded()
                    }
                }
            } catch (e: Exception) {
                if (isNetworkError(e)) {
                    view.post {
                        offline = true
                        if (playback == null) trackSub.text = tr("En attente du réseau…")
                    }
                }
            }
        }.start()
    }

    private fun renderPlayback(pb: SpotifyPlayback?) {
        playback = pb
        if (pb == null || pb.track == null) {
            trackTitle.text = tr("Aucune lecture en cours")
            trackSub.text = if (offline) tr("En attente du réseau…") else tr("Choisissez un appareil ou une playlist")
            progressLine.progress = 0f
            val dur = timeDuration
            if (dur != null) {
                timeText.text = "0:00"
                dur.text = "0:00"
            } else {
                timeText.text = "0:00 / 0:00"
            }
            Ui.buttonIcon(playBtn)?.set(Icon.Kind.PLAY)
            Ui.buttonText(playBtn)?.text = tr("Lecture")
            Ui.buttonIcon(shuffleBtn)?.color = Ui.TEXT2
            Ui.buttonText(deviceBtn)?.text = pb?.device?.name ?: tr("Appareil")
            pb?.device?.let { updateVolumeEnabled(it.supportsVolume) }
            if (boundArtUrl.isNotEmpty()) {
                boundArtUrl = ""
                artImg.setImageBitmap(null)
            }
            return
        }
        val t = pb.track!!
        trackTitle.text = t.name
        trackSub.text = listOf(t.artists, t.album).filter { it.isNotBlank() }.joinToString(" · ")
        progressLine.progress = if (t.durationMs > 0) pb.progressMs.toFloat() / t.durationMs else 0f
        val dur = timeDuration
        if (dur != null) {
            timeText.text = fmtMs(pb.progressMs)
            dur.text = fmtMs(t.durationMs)
        } else {
            timeText.text = "${fmtMs(pb.progressMs)} / ${fmtMs(t.durationMs)}"
        }
        Ui.buttonIcon(playBtn)?.set(if (pb.isPlaying) Icon.Kind.PAUSE else Icon.Kind.PLAY)
        Ui.buttonText(playBtn)?.text = if (pb.isPlaying) tr("Pause") else tr("Lecture")
        Ui.buttonIcon(shuffleBtn)?.color = if (pb.shuffle) Ui.ACCENT else Ui.TEXT2
        pb.device?.let { dev ->
            Ui.buttonText(deviceBtn)?.text = dev.name
            updateVolumeEnabled(dev.supportsVolume)
            if (dev.supportsVolume && pendingVolume == null) {
                localVolume = dev.volumePercent
                volText.text = "$localVolume %"
            }
            a.prefs.spotifyDeviceId = dev.id
        }
        val url = t.imageUrl.orEmpty()
        if (url != boundArtUrl) {
            boundArtUrl = url
            artImg.setImageBitmap(null)
            if (url.isNotEmpty()) loadThumb(url) { bmp -> if (boundArtUrl == url) artImg.setImageBitmap(bmp) }
        }
    }

    private fun togglePlayPause() {
        val playing = playback?.isPlaying == true
        runAction {
            if (playing) ctrl.pause() else ctrl.play()
        }
    }

    private fun updateVolumeEnabled(supported: Boolean) {
        volumeSupported = supported
        volDownBtn.isEnabled = supported
        volUpBtn.isEnabled = supported
        volDownBtn.alpha = if (supported) 1f else 0.35f
        volUpBtn.alpha = if (supported) 1f else 0.35f
        volText.alpha = if (supported) 1f else 0.45f
        if (!supported) volText.text = "—"
    }

    private fun adjustVolume(delta: Int) {
        if (!volumeSupported) {
            a.toast(tr("Volume non réglable sur cet appareil"), Ui.WARN)
            return
        }
        localVolume = (localVolume + delta).coerceIn(0, 100)
        volText.text = "$localVolume %"
        pendingVolume = localVolume
        handler.removeCallbacks(sendVolumeRunnable)
        handler.postDelayed(sendVolumeRunnable, 250)
    }

    private fun runAction(block: () -> Unit) {
        Thread {
            try {
                block()
                Thread.sleep(250)
                val pb = ctrl.getPlayback()
                view.post { renderPlayback(pb) }
            } catch (e: Exception) {
                view.post {
                    if (isNetworkError(e)) offline = true
                    a.toast(errorMessage(e), Ui.WARN)
                }
            }
        }.start()
    }

    private fun playPlaylist(p: SpotifyPlaylist) {
        a.toast(p.name)
        runAction { ctrl.play(contextUri = p.uri) }
    }

    private fun playTrack(t: SpotifyTrack) {
        a.toast(t.name)
        runAction { ctrl.play(trackUri = t.uri) }
    }

    private fun showDevicePicker() {
        val card = Ui.vertical(c)
        card.background = Ui.round(Ui.SURFACE, 24f)
        card.setPadding(Ui.u(22), Ui.u(18), Ui.u(22), Ui.u(18))
        val head = Ui.horizontal(c)
        head.addView(Ui.title(c, tr("Appareils Spotify"), 22f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        head.addView(Ui.button(c, tr("Fermer"), Ui.Style.GHOST, Icon.Kind.CLOSE, height = 42, textSize = 14.5f) {
            a.closeOverlay()
        })
        card.addView(head, Ui.lp(b = 10))
        val list = Ui.vertical(c)
        val loading = Ui.text(c, tr("Recherche d'appareils…"), 15f, Ui.TEXT2)
        list.addView(loading)
        card.addView(list)
        a.showOverlay(card, width = 540)

        Thread {
            val devs: List<SpotifyDevice> = try { ctrl.getDevices() } catch (e: Exception) {
                view.post {
                    if (isNetworkError(e)) offline = true
                    loading.text = errorMessage(e)
                }
                return@Thread
            }
            view.post {
                list.removeAllViews()
                if (devs.isEmpty()) {
                    list.addView(Ui.text(c, tr("Aucun appareil Spotify actif"), 15.5f, Ui.TEXT2))
                    return@post
                }
                for (d in devs) {
                    val row = Ui.horizontal(c)
                    row.setPadding(Ui.u(14), Ui.u(12), Ui.u(14), Ui.u(12))
                    row.background = Ui.pressable(if (d.isActive) Ui.round(Ui.ACCENT_SOFT, 14f) else Ui.round(Ui.SURFACE2, 14f), 14f)
                    row.addView(Icon(c, Icon.Kind.LINK, if (d.isActive) Ui.ACCENT else Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)).apply { rightMargin = Ui.u(12) })
                    val col = Ui.vertical(c)
                    col.addView(Ui.text(c, d.name, 16.5f, if (d.isActive) Ui.ACCENT else Ui.TEXT, Ui.MEDIUM))
                    col.addView(Ui.text(c, if (d.supportsVolume) "${d.type} · ${d.volumePercent} %" else d.type, 13f, Ui.TEXT2))
                    row.addView(col, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
                    if (d.isActive) row.addView(Icon(c, Icon.Kind.CHECK, Ui.ACCENT), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)))
                    row.isClickable = true
                    row.tap {
                        a.closeOverlay()
                        runAction { ctrl.transferPlayback(d.id, play = true) }
                    }
                    list.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
                }
            }
        }.start()
    }

    private fun loadPlaylists() {
        if (playlistsLoading) return
        playlistsLoading = true
        playlistsStatusText = tr("Chargement des playlists…")
        playlistsStatus.text = playlistsStatusText
        Thread {
            try {
                val res = ctrl.getPlaylists(limit = 40)
                view.post {
                    playlistsLoading = false
                    playlistsLoaded = true
                    offline = false
                    playlists = res
                    playlistsAdapter.notifyDataSetChanged()
                    playlistsStatusText = if (res.isEmpty()) tr("Aucune playlist trouvée.") else tr("%d playlists", res.size)
                    playlistsStatus.text = playlistsStatusText
                }
            } catch (e: Exception) {
                view.post {
                    playlistsLoading = false
                    if (isNetworkError(e)) offline = true
                    playlistsStatusText = errorMessage(e)
                    playlistsStatus.text = playlistsStatusText
                }
            }
        }.start()
    }

    private fun loadRecent() {
        if (recentLoading) return
        recentLoading = true
        recentStatusText = tr("Chargement des titres récents…")
        recentStatus.text = recentStatusText
        Thread {
            try {
                val res = ctrl.getRecentlyPlayed(limit = 24)
                view.post {
                    recentLoading = false
                    recentLoaded = true
                    offline = false
                    recentTracks = res
                    recentAdapter.notifyDataSetChanged()
                    recentStatusText = if (res.isEmpty()) tr("Aucun titre récent.") else tr("%d titres", res.size)
                    recentStatus.text = recentStatusText
                }
            } catch (e: Exception) {
                view.post {
                    recentLoading = false
                    if (isNetworkError(e)) offline = true
                    recentStatusText = errorMessage(e)
                    recentStatus.text = recentStatusText
                }
            }
        }.start()
    }

    private fun runSearch() {
        val q = searchInput.text.toString().trim()
        searchQuery = searchInput.text.toString()
        if (q.isEmpty()) return
        searchNeedsRetry = false
        a.hideKeyboard()
        searchStatusText = tr("Recherche sur Spotify…")
        searchStatus.text = searchStatusText
        Thread {
            try {
                val res = ctrl.search(q, limit = 20)
                val merged = ArrayList<MediaEntry>(res.tracks.size + res.playlists.size)
                res.playlists.forEach { merged += MediaEntry.Playlist(it) }
                res.tracks.forEach { merged += MediaEntry.Track(it) }
                view.post {
                    offline = false
                    searchNeedsRetry = false
                    searchEntries = merged
                    searchAdapter.notifyDataSetChanged()
                    searchStatusText = if (merged.isEmpty()) tr("Aucun résultat.") else tr("%d résultats", merged.size)
                    searchStatus.text = searchStatusText
                }
            } catch (e: Exception) {
                view.post {
                    if (isNetworkError(e)) {
                        offline = true
                        searchNeedsRetry = true
                    }
                    searchStatusText = errorMessage(e)
                    searchStatus.text = searchStatusText
                }
            }
        }.start()
    }

    private fun loadThumb(url: String, onReady: (Bitmap) -> Unit) {
        val cached = thumbs.get(url)
        if (cached != null) {
            onReady(cached)
            return
        }
        imgExec.execute {
            val bmp = ctrl.downloadThumbnail(url) ?: return@execute
            thumbs.put(url, bmp)
            handler.post { onReady(bmp) }
        }
    }

    private fun fmtMs(ms: Int): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60)
    }

    private sealed class MediaEntry {
        class Playlist(val playlist: SpotifyPlaylist) : MediaEntry()
        class Track(val track: SpotifyTrack) : MediaEntry()
    }

    private inner class MediaAdapter(private val provider: () -> List<MediaEntry>) : BaseAdapter() {
        override fun getCount() = provider().size
        override fun getItem(pos: Int) = provider()[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val card = (convertView as? MediaCard) ?: MediaCard()
            when (val e = provider()[pos]) {
                is MediaEntry.Playlist -> card.bind(e.playlist.id, e.playlist.name, e.playlist.owner, e.playlist.imageUrl)
                is MediaEntry.Track -> card.bind(e.track.id, e.track.name, e.track.artists, e.track.imageUrl)
            }
            return card
        }
    }

    private inner class MediaCard : LinearLayout(c) {
        private val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val placeholder = FrameLayout(c)
        private val initials = Ui.title(c, "", 24f, Ui.placeholderInk)
        private val title = Ui.ellipsize(Ui.text(c, "", 14.5f, Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.06f) }, 2)
        private val sub = Ui.ellipsize(Ui.text(c, "", 12f, Ui.TEXT2), 1)
        private var boundUrl = ""

        init {
            orientation = VERTICAL
            background = Ui.round(Ui.SURFACE, 16f)
            clipToOutline = true
            Ui.lift(this, 2f)
            val top = FrameLayout(c)
            placeholder.addView(initials, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
            top.addView(placeholder, Ui.flp(Ui.MATCH, Ui.u(96)))
            top.addView(img, Ui.flp(Ui.MATCH, Ui.u(96)))
            addView(top, Ui.lp(Ui.MATCH, Ui.u(96)))
            val body = Ui.vertical(c)
            body.setPadding(Ui.u(9), Ui.u(7), Ui.u(9), Ui.u(8))
            body.addView(title, Ui.lp(Ui.MATCH, Ui.u(34)))
            body.addView(sub, Ui.lp(Ui.MATCH, Ui.WRAP, t = 2))
            addView(body)
        }

        fun bind(id: String, name: String, subtitle: String, imageUrl: String?) {
            title.text = name
            sub.text = subtitle
            placeholder.background = Ui.gradient(Ui.placeholderColors(id), 0f)
            initials.text = Ui.initials(name)
            val url = imageUrl.orEmpty()
            if (url == boundUrl && img.drawable != null) return
            boundUrl = url
            img.setImageBitmap(null)
            if (url.isNotEmpty()) loadThumb(url) { bmp -> if (boundUrl == url) img.setImageBitmap(bmp) }
        }
    }

    companion object {
        private const val TAB_PLAYLISTS = 0
        private const val TAB_RECENT = 1
        private const val TAB_SEARCH = 2
        private const val LAYOUT_CLASSIC = "classic"
        private const val LAYOUT_HORIZONTAL = "horizontal"
        private const val SIDE_LEFT = "left"
        private const val SIDE_RIGHT = "right"
        private val thumbs = LruCache<String, Bitmap>(80)
        private val imgExec = Executors.newFixedThreadPool(3)
    }
}
