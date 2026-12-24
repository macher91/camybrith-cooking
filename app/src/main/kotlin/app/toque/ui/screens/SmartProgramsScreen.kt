package app.toque.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.Prefs
import app.toque.core.i18n.tr
import app.toque.core.machine.Snapshot
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.ProgressLine
import app.toque.ui.Screen
import app.toque.ui.Section
import app.toque.ui.Ui
import app.toque.ui.accelerateOnHold
import app.toque.ui.tap

/**
 * Grille unifiée de tous les programmes (classiques + Smart), avec cartes de hauteur identique
 * et étoiles permettant de choisir jusqu'à 3 programmes favoris pour l'écran principal Programmes.
 */
class SmartProgramsScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Tous les programmes")
    override val section = Section.PROGRAMS
    override val subtitle: String
        get() = tr("Favoris : %d / %d", a.prefs.favoritePrograms.size, Prefs.MAX_FAVORITE_PROGRAMS)

    private class Item(val entry: ProgramEntry) {
        var seconds = entry.defaultS
        var celsius = entry.defaultC
        var presetIndex = entry.defaultPreset
        var presetLabel: TextView? = null
        lateinit var duration: TextView
        lateinit var finish: TextView
        var temperature: TextView? = null
        lateinit var card: LinearLayout
        lateinit var start: View
        lateinit var starBox: FrameLayout
        lateinit var starIcon: Icon
    }

    private val items = ProgramCatalog.all().map { Item(it) }
    private var water: ProgressLine? = null
    private var waterText: TextView? = null
    private var selected = 0

    override fun build(): View {
        val list = Ui.vertical(c)
        list.setPadding(Ui.u(24), Ui.u(2), Ui.u(22), Ui.u(20))
        var row: LinearLayout? = null
        for ((i, it) in items.withIndex()) {
            if (i % 3 == 0) {
                row = Ui.horizontal(c, Gravity.TOP)
                list.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, t = if (i == 0) 0 else 14))
            }
            row!!.addView(
                card(i, it),
                LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { if (i % 3 < 2) rightMargin = Ui.u(14) },
            )
        }
        val rest = (3 - items.size % 3) % 3
        repeat(rest) { k ->
            row!!.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { if (k < rest - 1) rightMargin = Ui.u(14) })
        }
        refresh()
        return Ui.scroll(c, list)
    }

    private fun card(i: Int, item: Item): LinearLayout {
        val e = item.entry
        val card = Ui.vertical(c)
        card.minimumHeight = Ui.u(404)
        card.setPadding(Ui.u(20), Ui.u(18), Ui.u(20), Ui.u(18))
        item.card = card
        Ui.lift(card)

        val head = Ui.horizontal(c)
        head.addView(
            Ui.badge(c, e.icon, Ui.ACCENT, Ui.ACCENT_SOFT, 42),
            LinearLayout.LayoutParams(Ui.u(42), Ui.u(42)).apply { rightMargin = Ui.u(8) },
        )
        head.addView(
            Ui.ellipsize(Ui.title(c, e.name, 20.5f), 2),
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(6) },
        )
        if (e.measuringCup) {
            head.addView(
                ProgramCatalog.cupBadge(a, size = 36),
                LinearLayout.LayoutParams(Ui.u(36), Ui.u(36)).apply { rightMargin = Ui.u(6) },
            )
        }
        val (starBox, starIcon) = ProgramCatalog.starButton(c, e.key in a.prefs.favoritePrograms, size = 38) {
            if (ProgramCatalog.toggleFavorite(a, e.key)) {
                refreshStars()
                a.refreshTitle()
            }
        }
        item.starBox = starBox
        item.starIcon = starIcon
        head.addView(starBox, LinearLayout.LayoutParams(Ui.u(38), Ui.u(38)))
        card.addView(head)

        card.addView(
            Ui.ellipsize(Ui.text(c, e.description, 14f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) }, 3),
            Ui.lp(t = 8),
        )

        if (e.presets.isNotEmpty()) {
            val (pill, pLabel) = ProgramCatalog.presetPill(c) {
                ProgramCatalog.showPresetPicker(a, e, item.presetIndex) { idx ->
                    selected = i
                    item.presetIndex = idx
                    val pr = e.presets[idx]
                    item.seconds = pr.seconds
                    if (e.heated && pr.celsius > 0) item.celsius = pr.celsius
                    refresh()
                }
            }
            item.presetLabel = pLabel
            card.addView(pill, Ui.lp(Ui.MATCH, Ui.WRAP, t = 8))
        }

        if (e.showWater) {
            val w = Ui.vertical(c)
            w.background = Ui.round(Ui.COOL_SOFT, 14f)
            w.setPadding(Ui.u(10), Ui.u(8), Ui.u(10), Ui.u(9))
            val wt = Ui.text(c, "", 12.5f, Ui.COOL, Ui.MEDIUM)
            waterText = wt
            w.addView(wt)
            val wl = ProgressLine(c).apply { color = 0xFF5DA9DD.toInt(); track = Ui.SURFACE }
            water = wl
            w.addView(wl, Ui.lp(Ui.MATCH, Ui.u(7), t = 6))
            card.addView(w, Ui.lp(t = 8))
        }

        card.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(1, 0, 1f))

        item.duration = stepper(card, Icon.Kind.CLOCK, e.adjustableDuration, fast = true) { d ->
            selected = i
            item.seconds = ProgramCatalog.bumpDuration(e, item.seconds, d)
            refresh()
        }
        item.finish = Ui.text(c, "", 13f, Ui.TEXT2).apply { gravity = Gravity.CENTER }
        card.addView(item.finish, Ui.lp(Ui.MATCH, Ui.WRAP, t = 5))
        if (e.heated) {
            item.temperature = stepper(card, Icon.Kind.THERMO, e.adjustableTemperature) { d ->
                selected = i
                item.celsius = e.clampTemp(item.celsius + d * e.stepC)
                refresh()
            }
        }
        item.start = Ui.button(c, tr("Démarrer"), Ui.Style.PRIMARY, Icon.Kind.PLAY, height = 54, textSize = 18f) {
            selected = i
            start(item)
        }
        card.addView(item.start, Ui.lp(t = 12))
        card.isClickable = true
        card.tap { selected = i; refresh() }
        return card
    }

    private fun stepper(card: LinearLayout, icon: Icon.Kind, adjustable: Boolean, fast: Boolean = false, bump: (Int) -> Unit): TextView {
        val line = Ui.horizontal(c)
        line.addView(Icon(c, icon, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(22), Ui.u(22)).apply { rightMargin = Ui.u(8) })
        if (adjustable) line.addView(stepButton(Icon.Kind.MINUS, fast) { bump(-1) })
        val value = Ui.text(c, "", 25f, Ui.TEXT, Ui.LIGHT).apply { gravity = Gravity.CENTER }
        line.addView(value, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        if (adjustable) line.addView(stepButton(Icon.Kind.PLUS, fast) { bump(1) })
        card.addView(line, Ui.lp(t = 10))
        return value
    }

    private fun stepButton(icon: Icon.Kind, fast: Boolean, bump: () -> Unit): LinearLayout {
        val b = Ui.button(c, "", Ui.Style.SECONDARY, icon, height = 44) { bump() }
        if (fast) accelerateOnHold(b, bump)
        return b
    }

    private fun start(it: Item) {
        val factory = it.entry.presets.getOrNull(it.presetIndex)?.make ?: it.entry.make
        a.startJob(factory(it.seconds * 1000L, it.celsius))
    }

    private fun refreshStars() {
        val favs = a.prefs.favoritePrograms.toSet()
        for (it in items) {
            ProgramCatalog.paintStar(it.starBox, it.starIcon, it.entry.key in favs, size = 38)
        }
    }

    private fun refresh() {
        refreshEnds()
        for ((i, it) in items.withIndex()) {
            it.presetLabel?.text = it.entry.presets.getOrNull(it.presetIndex)?.label.orEmpty()
            it.duration.text = ProgramCatalog.formatDuration(it.seconds)
            it.temperature?.text = tr("%d °C", it.celsius)
            it.card.background = Ui.round(Ui.SURFACE, 24f, if (i == selected) Ui.ACCENT else Ui.SURFACE, 2.5f)
        }
    }

    private fun refreshEnds() {
        for (it in items) {
            val (txt, col) = ProgramCatalog.finishLine(a, it.entry, it.seconds)
            it.finish.text = txt
            it.finish.setTextColor(col)
        }
    }

    private val clockTick = object : Runnable {
        override fun run() {
            refreshEnds()
            view.postDelayed(this, 15_000)
        }
    }

    override fun onShow() {
        refreshStars()
        refreshEnds()
        a.refreshTitle()
        view.removeCallbacks(clockTick)
        view.postDelayed(clockTick, 15_000)
    }

    override fun onHide() {
        view.removeCallbacks(clockTick)
    }

    override fun onSnapshot(s: Snapshot) {
        for (it in items) Ui.setButtonEnabled(it.start, !s.busy)
        water?.let { it.progress = if (s.hasSample) s.weightG / 500f else 0f }
        waterText?.text = when {
            !s.hasSample -> tr("Eau : balance non connectée")
            s.weightG >= 500 -> tr("Eau : %d g, c'est assez", s.weightG)
            else -> tr("Eau : %d g sur 500 g minimum", maxOf(0, s.weightG))
        }
    }

    override fun onKnob(delta: Int): Boolean {
        val item = items[selected]
        item.seconds = ProgramCatalog.bumpDuration(item.entry, item.seconds, delta)
        refresh()
        return true
    }

    override fun onKnobPress(): Boolean {
        if (!a.snapshot.busy) start(items[selected])
        return true
    }
}
