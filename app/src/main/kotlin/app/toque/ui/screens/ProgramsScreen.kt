package app.toque.ui.screens

import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.tr
import app.toque.core.machine.Accessory
import app.toque.core.machine.Snapshot
import app.toque.core.smart.SmartProgram
import app.toque.ui.HoldButton
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.ProgressLine
import app.toque.ui.Screen
import app.toque.ui.Section
import app.toque.ui.Ui
import app.toque.ui.accelerateOnHold
import app.toque.ui.tap

/** Programmes automatiques favoris (3 maximum) + accès à tous les programmes (+ Turbo). */
class ProgramsScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Programmes")
    override val section = Section.PROGRAMS

    private class CardState(val entry: ProgramEntry, val isFavorite: Boolean) {
        var seconds = entry.defaultS
        var celsius = entry.defaultC
        var presetIndex = entry.defaultPreset
        var presetLabel: TextView? = null
        lateinit var value: TextView
        lateinit var finish: TextView
        var temperature: TextView? = null
        lateinit var card: LinearLayout
        lateinit var start: View
    }

    private lateinit var row: LinearLayout
    private lateinit var turbo: HoldButton
    private var water: ProgressLine? = null
    private var waterText: TextView? = null
    private var items: List<CardState> = emptyList()
    private var currentKeys: List<Pair<String, Boolean>> = emptyList()
    private var selected = 0

    override fun build(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(2), Ui.u(22), Ui.u(16))
        row = Ui.horizontal(c, Gravity.TOP)
        root.addView(row, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        val bottom = Ui.horizontal(c)
        if (SmartProgram.available) {
            bottom.addView(Ui.button(c, tr("Tous les programmes"), Ui.Style.SECONDARY, Icon.Kind.CHEVRON, height = 52, textSize = 17f, iconAfter = true) {
                a.push(SmartProgramsScreen(a))
            }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 18))
        }
        bottom.addView(Icon(c, Icon.Kind.BOLT, Ui.WARN), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)).apply { rightMargin = Ui.u(10) })
        bottom.addView(Ui.text(c, tr("Turbo : impulsions à vitesse maximale, sans chauffe, 3 s maximum par appui."), 15f, Ui.TEXT2),
            LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        turbo = HoldButton(c, tr("Maintenir pour Turbo"), onDown = {
            a.machine.turboDown(Accessory.BLADE) { v -> if (!v.ok) a.refusal(v) }
        }, onUp = { a.machine.turboUp() })
        bottom.addView(turbo, Ui.lp(Ui.WRAP, Ui.u(52)))
        root.addView(bottom, Ui.lp(t = 14))

        rebuildCards()
        return root
    }

    private fun rebuildCards() {
        val cards = ProgramCatalog.homeCards(a.prefs)
        currentKeys = cards.map { it.first.key to it.second }
        items = cards.map { CardState(it.first, it.second) }
        selected = if (items.isEmpty()) 0 else selected.coerceIn(0, items.lastIndex)
        water = null
        waterText = null
        row.removeAllViews()

        if (items.isEmpty()) {
            val empty = Ui.vertical(c, Gravity.CENTER)
            empty.background = Ui.round(Ui.SURFACE, 24f)
            empty.setPadding(Ui.u(28), Ui.u(24), Ui.u(28), Ui.u(24))
            Ui.lift(empty)
            empty.addView(Ui.badge(c, Icon.Kind.STAR, Ui.ACCENT, Ui.ACCENT_SOFT, 56))
            empty.addView(
                Ui.text(c, tr("Aucun programme favori.\nTouchez l'étoile dans « Tous les programmes » (3 maximum)."), 18f, Ui.TEXT2).apply {
                    gravity = Gravity.CENTER
                    setLineSpacing(0f, 1.2f)
                },
                Ui.lp(Ui.WRAP, Ui.WRAP, t = 16, b = 18),
            )
            empty.addView(Ui.button(c, tr("Tous les programmes"), Ui.Style.PRIMARY, Icon.Kind.CHEVRON, height = 54, textSize = 18f, iconAfter = true) {
                a.push(SmartProgramsScreen(a))
            })
            row.addView(empty, LinearLayout.LayoutParams(Ui.MATCH, Ui.MATCH))
            onSnapshot(a.snapshot)
            return
        }

        for ((i, item) in items.withIndex()) {
            val e = item.entry
            val card = Ui.vertical(c)
            card.setPadding(Ui.u(20), Ui.u(18), Ui.u(20), Ui.u(18))
            Ui.lift(card)
            item.card = card

            val head = Ui.horizontal(c)
            head.addView(Ui.badge(c, e.icon, Ui.ACCENT, Ui.ACCENT_SOFT, 48))
            if (!item.isFavorite && SmartProgram.available) {
                head.addView(
                    Ui.chip(c, tr("Récent"), null, Ui.TEXT2, Ui.SURFACE2, size = 12.5f),
                    Ui.lp(Ui.WRAP, Ui.WRAP, l = 8),
                )
            }
            head.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(0, 1, 1f))
            if (e.measuringCup) {
                head.addView(
                    ProgramCatalog.cupBadge(a, size = 40),
                    LinearLayout.LayoutParams(Ui.u(40), Ui.u(40)).apply {
                        if (SmartProgram.available) rightMargin = Ui.u(8)
                    },
                )
            }
            if (SmartProgram.available) {
                val (starBox, _) = ProgramCatalog.starButton(c, fav = item.isFavorite, size = 40) {
                    if (ProgramCatalog.toggleFavorite(a, e.key)) rebuildCards()
                }
                head.addView(starBox, LinearLayout.LayoutParams(Ui.u(40), Ui.u(40)))
            }
            card.addView(head)

            card.addView(Ui.ellipsize(Ui.title(c, e.name, 24f)), Ui.lp(t = 12))
            card.addView(
                Ui.ellipsize(
                    Ui.text(c, e.description, 14f, Ui.TEXT2).apply { setLineSpacing(0f, 1.15f) },
                    if (e.presets.isNotEmpty()) 2 else 3,
                ),
                Ui.lp(t = 4),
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
                w.background = Ui.round(Ui.COOL_SOFT, 16f)
                w.setPadding(Ui.u(12), Ui.u(10), Ui.u(12), Ui.u(11))
                val wt = Ui.text(c, "", 13.5f, Ui.COOL, Ui.MEDIUM)
                waterText = wt
                w.addView(wt)
                val wl = ProgressLine(c).apply { color = 0xFF5DA9DD.toInt(); track = Ui.SURFACE }
                water = wl
                w.addView(wl, Ui.lp(Ui.MATCH, Ui.u(8), t = 7))
                card.addView(w, Ui.lp(t = 10))
            }

            card.addView(Ui.spacer(c, weight = 1f), LinearLayout.LayoutParams(1, 0, 1f))

            item.value = stepper(card, Icon.Kind.CLOCK, e.adjustableDuration, fast = true) { d ->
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
            item.start = Ui.button(c, tr("Démarrer"), Ui.Style.PRIMARY, Icon.Kind.PLAY, height = 56, textSize = 19f) {
                selected = i
                ProgramCatalog.start(a, item.entry, item.seconds, item.celsius, item.presetIndex)
            }
            card.addView(item.start, Ui.lp(t = 12))
            card.isClickable = true
            card.tap { selected = i; refresh() }
            row.addView(card, LinearLayout.LayoutParams(0, Ui.MATCH, 1f).apply { if (i < 2) rightMargin = Ui.u(14) })
        }

        val emptySlots = 3 - items.size
        repeat(emptySlots) { k ->
            row.addView(View(c), LinearLayout.LayoutParams(0, 1, 1f).apply { if (k < emptySlots - 1) rightMargin = Ui.u(14) })
        }

        refresh()
        onSnapshot(a.snapshot)
    }

    private fun stepper(card: LinearLayout, icon: Icon.Kind, adjustable: Boolean, fast: Boolean = false, bump: (Int) -> Unit): TextView {
        val line = Ui.horizontal(c)
        line.addView(Icon(c, icon, Ui.TEXT2), LinearLayout.LayoutParams(Ui.u(22), Ui.u(22)).apply { rightMargin = Ui.u(8) })
        if (adjustable) {
            val minus = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.MINUS, height = 44) { bump(-1) }
            if (fast) accelerateOnHold(minus) { bump(-1) }
            line.addView(minus)
        }
        val value = Ui.text(c, "", 25f, Ui.TEXT, Ui.LIGHT).apply { gravity = Gravity.CENTER }
        line.addView(value, LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        if (adjustable) {
            val plus = Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.PLUS, height = 44) { bump(1) }
            if (fast) accelerateOnHold(plus) { bump(1) }
            line.addView(plus)
        }
        card.addView(line, Ui.lp(t = 10))
        return value
    }

    private fun refresh() {
        refreshEnds()
        for ((i, item) in items.withIndex()) {
            item.presetLabel?.text = item.entry.presets.getOrNull(item.presetIndex)?.label.orEmpty()
            item.value.text = ProgramCatalog.formatDuration(item.seconds)
            item.temperature?.text = tr("%d °C", item.celsius)
            item.card.background = Ui.round(Ui.SURFACE, 24f, if (i == selected) Ui.ACCENT else Ui.SURFACE, 2.5f)
        }
    }

    private fun refreshEnds() {
        for (item in items) {
            val (txt, col) = ProgramCatalog.finishLine(a, item.entry, item.seconds)
            item.finish.text = txt
            item.finish.setTextColor(col)
        }
    }

    private val clockTick = object : Runnable {
        override fun run() {
            refreshEnds()
            view.postDelayed(this, 15_000)
        }
    }

    override fun onShow() {
        val latestKeys = ProgramCatalog.homeCards(a.prefs).map { it.first.key to it.second }
        if (latestKeys != currentKeys) rebuildCards() else refreshEnds()
        view.removeCallbacks(clockTick)
        view.postDelayed(clockTick, 15_000)
    }

    override fun onHide() {
        view.removeCallbacks(clockTick)
    }

    override fun onSnapshot(s: Snapshot) {
        for (item in items) Ui.setButtonEnabled(item.start, !s.busy)
        water?.let { it.progress = if (s.hasSample) s.weightG / 500f else 0f }
        waterText?.text = when {
            !s.hasSample -> tr("Eau : balance non connectée")
            s.weightG >= 500 -> tr("Eau : %d g, c'est assez", s.weightG)
            else -> tr("Eau : %d g sur 500 g minimum", maxOf(0, s.weightG))
        }
        turbo.isEnabled = !s.busy || s.turboActive
        turbo.alpha = if (turbo.isEnabled) 1f else 0.35f
    }

    override fun onKnob(delta: Int): Boolean {
        if (items.isEmpty()) return false
        val item = items[selected]
        item.seconds = ProgramCatalog.bumpDuration(item.entry, item.seconds, delta)
        refresh()
        return true
    }

    override fun onKnobPress(): Boolean {
        if (items.isEmpty()) return false
        if (!a.snapshot.busy) {
            val item = items[selected]
            ProgramCatalog.start(a, item.entry, item.seconds, item.celsius, item.presetIndex)
        }
        return true
    }
}
