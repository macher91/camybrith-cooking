package app.toque.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.net.Inet4Address
import java.net.NetworkInterface
import app.toque.Prefs
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.i18n.trKey
import app.toque.core.machine.JobState
import app.toque.core.machine.LinkState
import app.toque.core.machine.MachineEvent
import app.toque.core.machine.RobotModel
import app.toque.core.machine.Snapshot
import app.toque.core.machine.TemperatureTable
import app.toque.core.recipes.WeighState

/**
 * Grandes parties de l'appli, une par entrée de la barre de navigation.
 * [menuKey] : clé de traduction propre au menu, quand le texte français sert ailleurs avec un autre
 * sens (« Cuisson » est aussi le repère de 60 à 99 °C). Sans traduction, on retombe sur [fr].
 */
enum class Section(val icon: Icon.Kind, private val fr: String, private val menuKey: String? = null) {
    HOME(Icon.Kind.HOME, trKey("Accueil")),
    RECIPES(Icon.Kind.BOOK, trKey("Recettes")),
    THERMOMIX(Icon.Kind.HAT, trKey("Perso")),
    COOKIDOO(Icon.Kind.COOKIDOO, trKey("Cookidoo")),
    SPOTIFY(Icon.Kind.SPOTIFY, trKey("Spotify")),
    MANUAL(Icon.Kind.POT, trKey("Cuisson"), trKey("Cuisson (menu)")),
    PROGRAMS(Icon.Kind.GRID, trKey("Programmes")),
    SCALE(Icon.Kind.SCALE, trKey("Balance")),
    SETTINGS(Icon.Kind.SLIDERS, trKey("Réglages"));

    val label: String get() = menuKey?.let { I18n.current.texts[it] } ?: tr(fr)
}

/** Écran de l'appli (vue construite une fois, réutilisée). */
abstract class Screen(val a: MainActivity) {
    abstract val title: String
    /** Partie de l'appli mise en avant dans la barre de navigation quand cet écran est à la base de la pile. */
    open val section: Section = Section.HOME
    /** Petite ligne sous le titre (« ÉTAPE 4 SUR 9 »). */
    open val subtitle: String = ""
    /** L'accueil dessine son propre en-tête. */
    open val showTopBar: Boolean = true
    /** Une recette guidée affichée attend un geste de la personne : l'anneau de la molette passe au vert. */
    open val cookWaiting: Boolean get() = false
    /** État d'une pesée avec cible affichée (utilisé pour l'anneau de la molette si l'option est active). */
    open val weighState: WeighState? get() = null
    val view: View by lazy { build() }
    val c: Context get() = a

    protected abstract fun build(): View
    open fun onShow() {}
    open fun onHide() {}
    open fun onSnapshot(s: Snapshot) {}
    open fun onEvent(e: MachineEvent) {}
    open fun onKnob(delta: Int): Boolean = false
    open fun onKnobPress(): Boolean = false
    open fun canLeave(): Boolean = true
}

/** Barre de navigation, à gauche de tous les écrans. */
class NavRail(private val a: MainActivity) : LinearLayout(a) {
    private val items = HashMap<Section, LinearLayout>()

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(Ui.RAIL)
        setPadding(0, Ui.u(12), 0, Ui.u(10))
        // Marque : la cocotte orange et le nom de l'appli, comme le logo de démarrage.
        val logo = Ui.vertical(a, Gravity.CENTER_HORIZONTAL)
        logo.addView(BrandMark(a), LayoutParams(Ui.u(34), Ui.u(30)))
        val name = try { a.applicationInfo.loadLabel(a.packageManager).toString() } catch (_: Exception) { "Camybrith Cooking" }
        val words = name.trim().split(Regex("\\s+"))
        logo.addView(Ui.text(a, words.first(), 13f, Ui.TEXT, Ui.BRAND_BOLD).apply { gravity = Gravity.CENTER; maxLines = 1 }, Ui.lp(Ui.WRAP, Ui.WRAP, t = 4))
        if (words.size > 1) logo.addView(Ui.text(a, words.drop(1).joinToString(" ").uppercase(), 7.5f, Ui.ACCENT, Ui.BRAND_LIGHT).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.3f
            maxLines = 1
        }, Ui.lp(Ui.WRAP, Ui.WRAP, t = 1))
        addView(logo, Ui.lp(Ui.WRAP, Ui.WRAP, b = 8))
        for (s in Section.values()) {
            if (s == Section.SETTINGS) addView(View(a), LayoutParams(1, 0, 1f))
            val item = item(s)
            items[s] = item
            // Huit entrées dans 600 unités de haut : 54 + 2 chacune.
            addView(item, LayoutParams(Ui.u(74), Ui.u(54)).apply { topMargin = Ui.u(2) })
        }
        refreshVisibility()
    }

    fun refreshVisibility() {
        items[Section.COOKIDOO]?.visibility = if (a.prefs.cookidooLoggedIn) View.VISIBLE else View.GONE
        items[Section.SPOTIFY]?.visibility = if (a.prefs.spotifyLoggedIn) View.VISIBLE else View.GONE
        val visibleCount = items.values.count { it.visibility == View.VISIBLE }
        val h = Ui.u(if (visibleCount >= 9) 49 else 54)
        for (v in items.values) {
            val lp = v.layoutParams as? LayoutParams ?: continue
            if (lp.height != h) {
                lp.height = h
                v.layoutParams = lp
            }
        }
    }

    private fun item(s: Section): LinearLayout {
        val v = Ui.vertical(a, Gravity.CENTER)
        v.addView(Icon(a, s.icon, Ui.TEXT2), LayoutParams(Ui.u(22), Ui.u(22)))
        v.addView(Ui.text(a, s.label, 12f, Ui.TEXT2, Ui.REGULAR).apply { gravity = Gravity.CENTER; maxLines = 1 }, Ui.lp(Ui.WRAP, Ui.WRAP, t = 3))
        v.isClickable = true
        v.contentDescription = s.label
        v.tap { a.open(s) }
        return v
    }

    fun select(sel: Section?) {
        for ((s, v) in items) {
            val on = s == sel
            val col = if (on) Ui.ACCENT else Ui.TEXT2
            v.background = if (on) Ui.round(Ui.ACCENT_SOFT, 18f) else Ui.pressable(Ui.round(0, 18f), 18f)
            (v.getChildAt(0) as Icon).color = col
            (v.getChildAt(1) as TextView).apply {
                setTextColor(col)
                typeface = if (on) Ui.MEDIUM else Ui.REGULAR
            }
        }
    }
}

/** Indicateur vectoriel de signal Wi-Fi (grille 24×24, 3 arcs + point, ou barré si déconnecté). */
class WifiIndicator(c: Context) : View(c) {
    /** -1 = déconnecté, 1..3 = niveau de signal Wi-Fi connecté. */
    var level: Int = -1
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.0f
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val slashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.0f
        color = Ui.WARN
    }
    private val arcRect = RectF()

    override fun onDraw(canvas: Canvas) {
        val s = minOf(width, height) / 24f
        if (s <= 0f) return
        canvas.save()
        canvas.translate((width - 24 * s) / 2f, (height - 24 * s) / 2f)
        canvas.scale(s, s)
        val dim = (Ui.TEXT3 and 0x00FFFFFF) or (0x66 shl 24)
        val cx = 12f
        val cy = 18.5f
        val radii = floatArrayOf(4.6f, 8.4f, 12.2f)
        if (level >= 1) {
            dotPaint.color = Ui.TEXT
            canvas.drawCircle(cx, cy, 1.55f, dotPaint)
            for (i in radii.indices) {
                val r = radii[i]
                arcPaint.color = if (level >= i + 1) Ui.TEXT else dim
                arcRect.set(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(arcRect, 225f, 90f, false, arcPaint)
            }
        } else {
            dotPaint.color = dim
            canvas.drawCircle(cx, cy, 1.55f, dotPaint)
            arcPaint.color = dim
            for (r in radii) {
                arcRect.set(cx - r, cy - r, cx + r, cy + r)
                canvas.drawArc(arcRect, 225f, 90f, false, arcPaint)
            }
            canvas.drawLine(4.5f, 4.5f, 19.5f, 19.5f, slashPaint)
        }
        canvas.restore()
    }
}

/** Pastilles d'état du robot et heure, en haut à droite (et dans l'en-tête de l'accueil). */
class StatusPills(private val a: MainActivity, showClock: Boolean = true) : LinearLayout(a) {
    private val lid = Ui.chip(a, tr("Couvercle ouvert"), Icon.Kind.LID, Ui.WARN, Ui.WARN_SOFT)
    private val temp = Ui.chip(a, "", Icon.Kind.THERMO, Ui.TEXT2)
    private val link = Ui.chip(a, "", null, Ui.TEXT)
    private val dot = View(a)
    private val wifiIcon = WifiIndicator(a)
    private val wifiBtn = FrameLayout(a).apply {
        background = Ui.pressable(Ui.round(0, 18f), 18f)
        isClickable = true
        isLongClickable = true
        contentDescription = "Wi-Fi"
        addView(wifiIcon, Ui.flp(Ui.u(22), Ui.u(22), Gravity.CENTER))
    }
    private val clock = Ui.text(a, "", 21f, Ui.TEXT, Ui.REGULAR)
    private val handler = Handler(Looper.getMainLooper())
    private val refreshWifiTask = Runnable { refreshWifi() }
    private var wifiCallback: ConnectivityManager.NetworkCallback? = null
    private val tick = object : Runnable {
        override fun run() {
            clock.text = MainActivity.now()
            refreshWifi()
            handler.postDelayed(this, 10_000)
        }
    }
    private var adminTaps = 0
    private var adminFirst = 0L

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(lid, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        addView(temp, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        link.addView(dot, 0, LayoutParams(Ui.u(9), Ui.u(9)).apply { rightMargin = Ui.u(7) })
        addView(link, Ui.lp(Ui.WRAP, Ui.WRAP))
        addView(wifiBtn, Ui.lp(Ui.u(36), Ui.u(36), l = 6))
        if (showClock) addView(clock, Ui.lp(Ui.WRAP, Ui.WRAP, l = 8))
        lid.visibility = GONE
        temp.visibility = GONE
        wifiBtn.tap {
            refreshWifi()
            if (wifiIcon.level >= 1) {
                val ip = localIpv4()
                a.toast(if (ip != null) "Wi-Fi · $ip" else "Wi-Fi", Ui.OK)
            } else {
                a.toast(tr("Wi-Fi déconnecté"), Ui.WARN)
            }
        }
        wifiBtn.setOnLongClickListener {
            Ui.tapSound()
            a.openAndroidSettings(Settings.ACTION_WIFI_SETTINGS)
            true
        }
        // Appui long sur l'heure : commandes d'Android (Retour, Accueil, Applis récentes), utiles
        // quand la barre de navigation d'Android est retirée (module Magisk camybrith_sans_barre).
        clock.isLongClickable = true
        clock.setOnLongClickListener { Ui.tapSound(); a.androidCommands(); true }
        // Accès caché aux réglages Android : 5 appuis rapides sur l'heure.
        clock.tap {
            val now = System.currentTimeMillis()
            if (now - adminFirst > 3_000) { adminFirst = now; adminTaps = 0 }
            if (++adminTaps >= 5) {
                adminTaps = 0
                a.openAndroidSettings()
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        try {
            val cm = a.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null && wifiCallback == null) {
                val cb = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        handler.post(refreshWifiTask)
                    }

                    override fun onLost(network: Network) {
                        handler.post(refreshWifiTask)
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        handler.post(refreshWifiTask)
                    }
                }
                val req = NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                cm.registerNetworkCallback(req, cb)
                wifiCallback = cb
            }
        } catch (_: Exception) {
        }
        handler.removeCallbacks(tick)
        tick.run()
    }

    override fun onDetachedFromWindow() {
        try {
            val cm = a.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            wifiCallback?.let { cm?.unregisterNetworkCallback(it) }
        } catch (_: Exception) {
        }
        wifiCallback = null
        handler.removeCallbacks(refreshWifiTask)
        handler.removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun refreshWifi() {
        try {
            val cm = a.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val caps = cm?.activeNetwork?.let { cm.getNetworkCapabilities(it) }
            val connected = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            if (!connected) {
                wifiIcon.level = -1
                return
            }
            val wm = a.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            @Suppress("DEPRECATION")
            val rssi = wm?.connectionInfo?.rssi ?: -127
            wifiIcon.level = when {
                rssi <= -127 || rssi >= 0 -> 3
                rssi >= -62 -> 3
                rssi >= -76 -> 2
                else -> 1
            }
        } catch (_: Exception) {
            wifiIcon.level = -1
        }
    }

    private fun localIpv4(): String? {
        return try {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return null
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (!addr.isLoopbackAddress && addr is Inet4Address) {
                        return addr.hostAddress
                    }
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    fun update(s: Snapshot) {
        lid.visibility = if (s.hasSample && s.lidOpen) VISIBLE else GONE
        if (s.hasSample) {
            temp.visibility = VISIBLE
            Ui.chipText(temp).text = MainActivity.bowlTemperature(a, s)
            val col = if (s.actualTempC >= 40) Ui.tempColor(s.actualTempC) else Ui.TEXT2
            Ui.chipText(temp).setTextColor(col)
            Ui.chipIcon(temp)?.color = col
        } else temp.visibility = GONE
        val demo = a.prefs.mode == Prefs.Mode.DEMO
        val (label, color) = when {
            s.hasFault -> tr("Alerte") to Ui.DANGER
            s.link == LinkState.READY -> (if (demo) tr("Démo") else tr("Prête")) to (if (demo) Ui.COOL else Ui.OK)
            s.link == LinkState.ARMING -> tr("Connexion…") to Ui.WARN
            s.link == LinkState.LOST -> tr("Liaison perdue") to Ui.DANGER
            else -> tr("Base absente") to Ui.TEXT3
        }
        Ui.chipText(link).text = label
        dot.background = Ui.round(color, 5f)
    }
}

/** Barre du haut : retour, titre, état du robot, heure. */
class TopBar(private val a: MainActivity) : LinearLayout(a) {
    private val back = FrameLayout(a)
    private val titleView = Ui.ellipsize(Ui.title(a, "", 29f))
    private val subtitleView = Ui.label(a, "", Ui.TEXT2, 12.5f)
    val status = StatusPills(a)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(Ui.u(24), 0, Ui.u(22), 0)
        back.background = Ui.pressable(Ui.round(Ui.SURFACE2, 21f), 21f)
        back.addView(Icon(a, Icon.Kind.BACK, Ui.TEXT).apply { strokeWidth = 2.2f }, Ui.flp(Ui.u(22), Ui.u(22), Gravity.CENTER))
        back.isClickable = true
        back.contentDescription = tr("Retour")
        back.tap { a.back() }
        addView(back, LayoutParams(Ui.u(42), Ui.u(42)).apply { rightMargin = Ui.u(12) })
        val col = Ui.vertical(a)
        col.addView(titleView)
        col.addView(subtitleView, Ui.lp(t = 1))
        addView(col, LayoutParams(0, Ui.WRAP, 1f))
        addView(status, Ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
    }

    fun setTitle(t: String, subtitle: String, canGoBack: Boolean) {
        titleView.text = t
        subtitleView.text = subtitle.uppercase()
        subtitleView.visibility = if (subtitle.isEmpty()) GONE else VISIBLE
        back.visibility = if (canGoBack) VISIBLE else GONE
    }

    fun update(s: Snapshot) = status.update(s)
}

/** Fine barre de progression arrondie. */
class ProgressLine(c: Context) : View(c) {
    var progress = 0f
        set(v) {
            field = v.coerceIn(0f, 1f)
            invalidate()
        }
    var color = Ui.ACCENT
    var track = Ui.SURFACE3
    var rounded = true
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        val rad = if (rounded) h / 2 else 0f
        if (track != 0) {
            paint.color = track
            r.set(0f, 0f, width.toFloat(), h)
            canvas.drawRoundRect(r, rad, rad, paint)
        }
        paint.color = color
        r.set(0f, 0f, maxOf(h, width * progress), h)
        if (progress > 0f) canvas.drawRoundRect(r, rad, rad, paint)
    }
}

/**
 * Barre de cuisson : visible sur tous les écrans dès qu'un programme tourne, est en pause, vient
 * de finir, ou qu'une alerte est active.
 */
class MachineDock(private val a: MainActivity) : FrameLayout(a) {
    private val jobRow = Ui.horizontal(a)
    private val faultRow = Ui.horizontal(a)
    private val label = Ui.ellipsize(Ui.text(a, "", 17f, Ui.DOCK_TEXT, Ui.MEDIUM))
    private val state = Ui.ellipsize(Ui.text(a, "", 14f, Ui.DOCK_TEXT2))
    private val time = Ui.text(a, "", 44f, Ui.DOCK_TEXT, Ui.LIGHT)
    private val progress = ProgressLine(a).apply { track = 0; rounded = false }
    private val chips = Ui.horizontal(a, Gravity.CENTER_VERTICAL or Gravity.END)
    private val speedChip = Ui.chip(a, "", Icon.Kind.SPEED, Ui.DOCK_TEXT, Ui.DOCK_SURFACE)
    private val tempChip = Ui.chip(a, "", Icon.Kind.THERMO, Ui.DOCK_TEXT, Ui.DOCK_SURFACE)
    private val dirChip = Ui.chip(a, tr("Inverse"), Icon.Kind.REVERSE, Ui.DOCK_TEXT, Ui.DOCK_SURFACE)
    private val pauseBtn: LinearLayout
    private val stopBtn: LinearLayout
    private val okBtn: LinearLayout
    private val faultText = Ui.text(a, "", 18f, Ui.ON_DANGER, Ui.MEDIUM)
    private var last: Snapshot? = null

    init {
        background = Ui.round(Ui.DOCK, 26f)
        clipToOutline = true
        elevation = Ui.uf(10f)
        // Programme
        jobRow.setPadding(Ui.u(22), 0, Ui.u(12), 0)
        val left = Ui.vertical(a)
        left.addView(label)
        left.addView(state, Ui.lp(t = 3))
        left.isClickable = true
        left.tap { a.openActiveCook() }
        time.isClickable = true
        time.tap { a.openActiveCook() }
        jobRow.addView(left, LinearLayout.LayoutParams(Ui.u(190), Ui.WRAP))
        jobRow.addView(time, Ui.lp(Ui.WRAP, Ui.WRAP, l = 12))
        chips.addView(speedChip, Ui.lp(Ui.WRAP, Ui.WRAP, l = 7))
        chips.addView(tempChip, Ui.lp(Ui.WRAP, Ui.WRAP, l = 7))
        chips.addView(dirChip, Ui.lp(Ui.WRAP, Ui.WRAP, l = 7))
        jobRow.addView(chips, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(14) })
        pauseBtn = Ui.button(a, "", Ui.Style.DOCK, Icon.Kind.PAUSE, height = 56, textSize = 21f) { onPause() }
        stopBtn = Ui.button(a, "", Ui.Style.DANGER, Icon.Kind.STOP, height = 56, textSize = 21f) { a.machine.stop() }
        okBtn = Ui.button(a, "OK", Ui.Style.DOCK, Icon.Kind.CHECK, height = 56) { a.machine.clearFinished() }
        jobRow.addView(pauseBtn, Ui.lp(Ui.WRAP, Ui.WRAP))
        jobRow.addView(stopBtn, Ui.lp(Ui.WRAP, Ui.WRAP, l = 10))
        jobRow.addView(okBtn, Ui.lp(Ui.WRAP, Ui.WRAP, l = 10))
        addView(jobRow, Ui.flp(Ui.MATCH, Ui.MATCH))
        addView(progress, Ui.flp(Ui.MATCH, Ui.u(4), Gravity.TOP))
        // Alerte
        faultRow.setPadding(Ui.u(22), 0, Ui.u(12), 0)
        faultRow.setBackgroundColor(Ui.DANGER)
        faultRow.addView(Icon(a, Icon.Kind.WARNING, Ui.ON_DANGER), LinearLayout.LayoutParams(Ui.u(30), Ui.u(30)).apply { rightMargin = Ui.u(14) })
        faultRow.addView(faultText, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val ack = Ui.button(a, tr("Acquitter"), Ui.Style.DOCK, Icon.Kind.CHECK, height = 52) {
            a.machine.acknowledge { v -> a.refusal(v) }
        }
        faultRow.addView(ack)
        addView(faultRow, Ui.flp(Ui.MATCH, Ui.MATCH))
        visibility = View.GONE
    }

    private fun onPause() {
        val s = last ?: return
        if (s.state == JobState.PAUSED) {
            a.machine.resume(s.hotBlendConfirmed) { v ->
                if (!v.ok && v.has(app.toque.core.machine.SafetyPolicy.HOT_BLEND)) {
                    a.confirm(tr("Contenu chaud"), tr("Le bol est à %d °C. Reprendre le mixage ?", s.actualTempC), tr("Reprendre"), icon = Icon.Kind.THERMO) {
                        a.machine.resume(true) { a.refusal(it) }
                    }
                } else a.refusal(v)
            }
        } else a.machine.pause { a.refusal(it) }
    }

    fun update(s: Snapshot) {
        last = s
        val st = s.state
        val showJob = s.jobActive || s.turboActive
        visibility = if (showJob || s.hasFault) View.VISIBLE else View.GONE
        faultRow.visibility = if (s.hasFault) View.VISIBLE else View.GONE
        jobRow.visibility = if (!s.hasFault && showJob) View.VISIBLE else View.GONE
        progress.visibility = jobRow.visibility
        if (s.hasFault) {
            faultText.text = s.faultMessage
            return
        }
        if (!showJob) return
        if (s.turboActive) {
            label.text = "Turbo"
            state.text = tr("Relâchez pour arrêter")
            time.text = "●"
            progress.progress = 0f
            setButtons(running = false, ended = false, turbo = true)
            return
        }
        label.text = s.jobLabel
        val targetC = if (s.jobExactTempC > 0) s.jobExactTempC else TemperatureTable.current.celsius(s.jobTempLevel)
        state.text = when (st) {
            JobState.STARTING -> if (s.elapsedMs == 0L) tr("Démarrage…") else tr("Reprise…")
            JobState.RUNNING -> when {
                s.preheating && s.preheatRemainingMs > 0L -> tr("Préchauffage · %s", Ui.clock(s.preheatRemainingMs))
                s.preheating && targetC > 0 -> tr("Préchauffage vers %d °C…", targetC)
                s.preheating -> tr("Préchauffage…")
                s.waitingStop -> tr("Changement de sens…")
                s.phaseCount > 1 -> tr("En cours · phase %d/%d", s.phaseIndex + 1, s.phaseCount)
                else -> tr("En cours")
            }
            JobState.STOPPING -> tr("Arrêt du moteur…")
            JobState.PAUSED -> when (s.pauseReason) {
                "LID" -> tr("Pause : couvercle ouvert")
                "SAFETY" -> tr("Interrompu par sécurité")
                else -> tr("En pause")
            }
            JobState.FINISHED -> tr("Terminé")
            JobState.ABORTED -> s.endReason
            null -> ""
        }
        state.setTextColor(when {
            st == JobState.RUNNING && s.preheating -> DOCK_ACCENT
            st == JobState.PAUSED -> DOCK_WARN
            st == JobState.FINISHED -> DOCK_OK
            st == JobState.ABORTED -> DOCK_DANGER
            else -> Ui.DOCK_TEXT2
        })
        time.text = if (st == JobState.FINISHED) "00:00" else Ui.clock(s.remainingMs)
        progress.progress = if (st == JobState.FINISHED) 1f else if (s.totalMs > 0) s.elapsedMs.toFloat() / s.totalMs else 0f
        progress.color = if (s.jobTempLevel > 0 || s.jobExactTempC > 0) DOCK_ACCENT else DOCK_COOL
        Ui.chipText(speedChip).text = if (s.jobKind == "STEAM") tr("Vapeur") else tr("Vitesse %d", s.jobSpeed)
        Ui.chipIcon(speedChip)?.color = DOCK_COOL
        tempChip.visibility = if (targetC > 0) View.VISIBLE else View.GONE
        Ui.chipText(tempChip).text = "$targetC °C"
        Ui.chipIcon(tempChip)?.color = DOCK_ACCENT
        dirChip.visibility = if (s.jobReverse && s.jobKind == "MANUAL") View.VISIBLE else View.GONE
        Ui.chipIcon(dirChip)?.color = DOCK_COOL
        val ended = st == JobState.FINISHED || st == JobState.ABORTED
        setButtons(running = st != JobState.PAUSED, ended = ended, turbo = false)
    }

    private fun setButtons(running: Boolean, ended: Boolean, turbo: Boolean) {
        pauseBtn.visibility = if (ended || turbo) View.GONE else View.VISIBLE
        stopBtn.visibility = if (ended) View.GONE else View.VISIBLE
        okBtn.visibility = if (ended) View.VISIBLE else View.GONE
        Ui.buttonIcon(pauseBtn)?.set(if (running) Icon.Kind.PAUSE else Icon.Kind.PLAY)
        chips.visibility = if (turbo) View.INVISIBLE else View.VISIBLE
    }

    companion object {
        // Couleurs vives lisibles sur le fond foncé de la barre, dans les deux thèmes.
        const val DOCK_OK = 0xFF6FCF97.toInt()
        const val DOCK_WARN = 0xFFE9B860.toInt()
        const val DOCK_DANGER = 0xFFF06A5E.toInt()
        const val DOCK_ACCENT = 0xFFE0915F.toInt()
        const val DOCK_COOL = 0xFF7CC4B4.toInt()
    }
}

/** Modèle de robot (pour l'affichage). */
fun MainActivity.isSmart(): Boolean = try { prefs.robotModel.isSmart } catch (_: Exception) { false }

/** Cocotte de la marque Camybrith Cooking (même dessin que l'icône et le logo de démarrage). */
class BrandMark(c: Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()

    override fun onDraw(canvas: Canvas) {
        // Dessin d'origine sur une grille 200 × 200 (tools/smart/marque/marque.py), recadré sur la cocotte.
        val s = minOf(width / 160f, height / 112f)
        val ox = (width - 160f * s) / 2 - 20f * s
        val oy = (height - 112f * s) / 2 - 56f * s
        fun x(v: Float) = ox + v * s
        fun y(v: Float) = oy + v * s
        p.style = Paint.Style.FILL
        p.color = ORANGE
        r.set(x(20f), y(104f), x(42f), y(120f)); canvas.drawRoundRect(r, 7 * s, 7 * s, p)
        r.set(x(158f), y(104f), x(180f), y(120f)); canvas.drawRoundRect(r, 7 * s, 7 * s, p)
        r.set(x(38f), y(96f), x(162f), y(168f)); canvas.drawRoundRect(r, 26 * s, 26 * s, p)
        canvas.drawRect(x(38f), y(96f), x(162f), y(120f), p)
        r.set(x(28f), y(82f), x(172f), y(98f)); canvas.drawRoundRect(r, 8 * s, 8 * s, p)
        r.set(x(86f), y(68f), x(114f), y(84f)); canvas.drawRoundRect(r, 7 * s, 7 * s, p)
        p.color = SHADE
        canvas.drawRect(x(38f), y(98f), x(162f), y(104f), p)
    }

    companion object {
        const val ORANGE = 0xFFFF8A3D.toInt()
        const val SHADE = 0xFFA65A2A.toInt()
    }
}
