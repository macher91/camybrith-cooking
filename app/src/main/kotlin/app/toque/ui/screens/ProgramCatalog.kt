package app.toque.ui.screens

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.Prefs
import app.toque.core.i18n.tr
import app.toque.core.machine.JobKind
import app.toque.core.machine.JobSpec
import app.toque.core.machine.Programs
import app.toque.core.smart.SmartProgram
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Ui
import app.toque.ui.tap

internal class ProgramPreset(
    val label: String,
    val detail: String,
    val seconds: Int,
    val celsius: Int = 0,
    /** Remplace la fabrique par défaut du programme quand ce préréglage change le cycle moteur. */
    val make: ((Long, Int) -> JobSpec)? = null,
)

/**
 * Définition unifiée des 3 programmes classiques (pétrir, vapeur, rissoler) et des 9 programmes
 * propres au Smart, pour l'écran principal (3 favoris) et la grille « Tous les programmes ».
 */
internal class ProgramEntry(
    val key: String,
    val icon: Icon.Kind,
    val name: String,
    val description: String,
    val defaultS: Int,
    val minS: Int,
    val maxS: Int,
    val stepS: Int,
    val heated: Boolean = false,
    val defaultC: Int = 0,
    val minC: Int = 0,
    val maxC: Int = 0,
    val stepC: Int = 0,
    /** Préchauffage fixe (vapeur) en secondes, 0 sinon. */
    val preheatSeconds: Int = 0,
    /** Préchauffage avant démarrage du minuteur (sous-vide). */
    val preheatUnknown: Boolean = false,
    /** Jauge d'eau 500 g dans le bol (vapeur). */
    val showWater: Boolean = false,
    /** Gobelet doseur en place dans le couvercle. */
    val measuringCup: Boolean = false,
    val presets: List<ProgramPreset> = emptyList(),
    val defaultPreset: Int = 0,
    val eggGrid: Boolean = false,
    val clampTemp: (Int) -> Int = { it },
    val make: (Long, Int) -> JobSpec,
) {
    val adjustableDuration: Boolean get() = minS < maxS
    val adjustableTemperature: Boolean get() = heated && minC < maxC
}

internal object ProgramCatalog {
    fun all(): List<ProgramEntry> {
        val list = ArrayList<ProgramEntry>(12)
        list += ProgramEntry(
            key = "knead",
            icon = Icon.Kind.KNEAD,
            name = JobKind.KNEAD.label,
            description = tr("Pâtes à pain, pizza, brioche. Alterne sens inverse et normal à vitesse 4."),
            defaultS = 45, minS = 30, maxS = 120, stepS = 5,
            measuringCup = true,
            presets = listOf(
                ProgramPreset(
                    label = tr("Pâte molle"),
                    detail = tr("15 s sens inverse, puis 45 s sens normal (vit. 4)"),
                    seconds = 45,
                    make = { ms, _ -> Programs.knead(ms) },
                ),
                ProgramPreset(
                    label = tr("Pâte ferme"),
                    detail = tr("45 s normal / 15 s pause / 20 s inverse / 10 s pause (vit. 4)"),
                    seconds = 60,
                    make = { ms, _ -> Programs.kneadSolid(ms) },
                ),
                ProgramPreset(
                    label = tr("Pâte liquide"),
                    detail = tr("Rotation continue en sens normal (vit. 4)"),
                    seconds = 60,
                    make = { ms, _ -> Programs.kneadLiquid(ms) },
                ),
            ),
            defaultPreset = 0,
        ) { ms, _ -> Programs.knead(ms) }
        list += ProgramEntry(
            key = "steam",
            icon = Icon.Kind.STEAM,
            name = JobKind.STEAM.label,
            description = if (SmartProgram.available) {
                tr("Mettez au moins 500 g d'eau dans le bol. 120 °C, brassage doux à vitesse 1 comme l'appli du Smart.")
            } else {
                tr("Mettez au moins 500 g d'eau dans le bol. 120 °C, la lame reste immobile.")
            },
            defaultS = 1200, minS = 300, maxS = 3600, stepS = 60,
            preheatSeconds = (Programs.STEAM_PREHEAT_MS / 1000L).toInt(),
            showWater = true,
        ) { ms, _ -> Programs.steam(ms) }
        list += ProgramEntry(
            key = "toast",
            icon = Icon.Kind.FLAME,
            name = JobKind.TOAST.label,
            description = tr("Dorer oignons, lardons, viandes à 130 °C, avec un brassage doux en sens inverse."),
            defaultS = 420, minS = 180, maxS = 840, stepS = 30,
        ) { ms, _ -> Programs.toast(ms) }
        if (SmartProgram.available) {
            for (sp in SmartProgram.values()) {
                val (presets, defPreset, eggGrid) = presetsFor(sp)
                val defS = if (sp == SmartProgram.EGGS) 720 else sp.defaultS
                list += ProgramEntry(
                    key = sp.key,
                    icon = if (sp.heated) Icon.Kind.THERMO else Icon.Kind.BLADE,
                    name = sp.label,
                    description = sp.description,
                    defaultS = defS, minS = sp.minS, maxS = sp.maxS, stepS = sp.stepS,
                    heated = sp.heated, defaultC = sp.defaultC, minC = sp.minC, maxC = sp.maxC, stepC = sp.stepC,
                    preheatUnknown = sp.preheat,
                    measuringCup = sp != SmartProgram.RICE,
                    presets = presets,
                    defaultPreset = defPreset,
                    eggGrid = eggGrid,
                    clampTemp = { sp.clampTemperature(it) },
                ) { ms, c -> sp.job(ms, c) }
            }
        }
        return list
    }

    private fun presetsFor(sp: SmartProgram): Triple<List<ProgramPreset>, Int, Boolean> = when (sp) {
        SmartProgram.EGGS -> {
            val soft = tr("À la coque")
            val med = tr("Mollet")
            val hard = tr("Dur")
            Triple(
                listOf(
                    ProgramPreset("S · $soft", formatDuration(480), 480, 130),
                    ProgramPreset("S · $med", formatDuration(540), 540, 130),
                    ProgramPreset("S · $hard", formatDuration(900), 900, 130),
                    ProgramPreset("M · $soft", formatDuration(600), 600, 130),
                    ProgramPreset("M · $med", formatDuration(720), 720, 130),
                    ProgramPreset("M · $hard", formatDuration(1080), 1080, 130),
                    ProgramPreset("L · $soft", formatDuration(660), 660, 130),
                    ProgramPreset("L · $med", formatDuration(780), 780, 130),
                    ProgramPreset("L · $hard", formatDuration(1080), 1080, 130),
                ),
                4,
                true,
            )
        }
        SmartProgram.KETTLE -> Triple(
            listOf(
                ProgramPreset(tr("Biberon (40 °C)"), "${formatDuration(600)} · 40 °C", 600, 40),
                ProgramPreset(tr("Thé blanc (70 °C)"), "${formatDuration(720)} · 70 °C", 720, 70),
                ProgramPreset(tr("Thé vert (80 °C)"), "${formatDuration(720)} · 80 °C", 720, 80),
                ProgramPreset(tr("Café (90 °C)"), "${formatDuration(900)} · 90 °C", 900, 90),
                ProgramPreset(tr("Ébullition (100 °C)"), "${formatDuration(900)} · 100 °C", 900, 100),
            ),
            4,
            false,
        )
        SmartProgram.CLEANING -> Triple(
            listOf(
                ProgramPreset(
                    label = tr("Rapide (1 min 30)"),
                    detail = tr("37 °C : 30 s vit. 10, 30 s vit. 4 inverse, 30 s vit. 10"),
                    seconds = 90,
                    celsius = 37,
                    make = { ms, c -> sp.job(ms, c) },
                ),
                ProgramPreset(
                    label = tr("Intensif (6 min)"),
                    detail = tr("Trempage 5 min à 40 °C puis rinçage rapide (vit. 10)"),
                    seconds = 360,
                    celsius = 40,
                    make = { _, _ -> Programs.intensiveClean() },
                ),
            ),
            0,
            false,
        )
        SmartProgram.RICE -> Triple(
            listOf(
                ProgramPreset(tr("Riz basmati / blanc"), "${formatDuration(1200)} · 100 °C", 1200, 100),
                ProgramPreset(tr("Riz étuvé"), "${formatDuration(1500)} · 100 °C", 1500, 100),
                ProgramPreset(tr("Riz long (standard)"), "${formatDuration(2400)} · 100 °C", 2400, 100),
                ProgramPreset(tr("Riz complet"), "${formatDuration(2700)} · 100 °C", 2700, 100),
            ),
            2,
            false,
        )
        SmartProgram.FERMENT -> Triple(
            listOf(
                ProgramPreset(tr("Pâte levée"), "${formatDuration(3600)} · 38 °C", 3600, 38),
                ProgramPreset(tr("Yaourt nature"), "${formatDuration(28800)} · 40 °C", 28800, 40),
                ProgramPreset(tr("Yaourt ferme"), "${formatDuration(36000)} · 42 °C", 36000, 42),
            ),
            1,
            false,
        )
        else -> Triple(emptyList(), 0, false)
    }

    /**
     * Cartes affichées sur l'écran principal Programmes (3 maximum) :
     * d'abord les favoris épinglés, puis les derniers programmes utilisés dans les places restantes.
     * Chaque paire associe le programme et vrai s'il est épinglé en favori.
     */
    fun homeCards(prefs: Prefs): List<Pair<ProgramEntry, Boolean>> {
        val catalog = all()
        val byKey = catalog.associateBy { it.key }
        val result = ArrayList<Pair<ProgramEntry, Boolean>>(Prefs.MAX_FAVORITE_PROGRAMS)
        val seen = HashSet<String>()
        for (k in prefs.favoritePrograms) {
            val e = byKey[k] ?: continue
            if (seen.add(e.key)) result += e to true
            if (result.size >= Prefs.MAX_FAVORITE_PROGRAMS) return result
        }
        for (k in prefs.recentPrograms) {
            val e = byKey[k] ?: continue
            if (seen.add(e.key)) result += e to false
            if (result.size >= Prefs.MAX_FAVORITE_PROGRAMS) return result
        }
        if (!SmartProgram.available && result.isEmpty()) {
            return catalog.take(Prefs.MAX_FAVORITE_PROGRAMS).map { it to false }
        }
        return result
    }

    /** Lance le programme choisi et le note dans l'historique récent si la machine l'accepte. */
    fun start(a: MainActivity, entry: ProgramEntry, seconds: Int, celsius: Int, presetIndex: Int) {
        val factory = entry.presets.getOrNull(presetIndex)?.make ?: entry.make
        a.startJob(factory(seconds * 1000L, celsius)) { v ->
            if (v.ok) a.prefs.recordRecentProgram(entry.key)
        }
    }

    /** Ajoute ou retire [key] des favoris (max 3). Renvoie true si la liste a changé. */
    fun toggleFavorite(a: MainActivity, key: String): Boolean {
        val cur = a.prefs.favoritePrograms.toMutableList()
        if (key in cur) {
            cur.remove(key)
            a.prefs.favoritePrograms = cur
            return true
        }
        if (cur.size >= Prefs.MAX_FAVORITE_PROGRAMS) {
            a.toast(tr("3 programmes favoris maximum"), Ui.WARN)
            return false
        }
        cur += key
        a.prefs.favoritePrograms = cur
        return true
    }

    fun formatDuration(s: Int): String = when {
        s < 60 -> "$s s"
        s < 3600 -> if (s % 60 == 0) "${s / 60} min" else "${s / 60} min ${s % 60} s"
        s % 3600 == 0 -> "${s / 3600} h"
        else -> "${s / 3600} h ${(s % 3600) / 60}"
    }

    fun bumpDuration(entry: ProgramEntry, currentS: Int, dir: Int): Int {
        if (!entry.adjustableDuration) return currentS
        val step = if (entry.stepS >= 300 && currentS + dir * 60 < 600) 60 else entry.stepS.coerceAtLeast(1)
        return (currentS + dir * step).coerceIn(entry.minS, entry.maxS)
    }

    fun finishText(entry: ProgramEntry, seconds: Int): String = when {
        entry.preheatSeconds > 0 -> tr(
            "Fin vers %s · %s avec préchauffage",
            Ui.endClock(seconds),
            Ui.endClock(seconds + entry.preheatSeconds),
        )
        entry.preheatUnknown -> tr("Fin vers %s après préchauffage", Ui.endClock(seconds))
        else -> tr("Fin vers %s", Ui.endClock(seconds))
    }

    fun finishLine(a: MainActivity, entry: ProgramEntry, seconds: Int): Pair<String, Int> {
        val base = finishText(entry, seconds)
        if (entry.key != "knead") return base to Ui.TEXT2
        val res = a.app.kneadGuard.checkStart(seconds * 1000L, System.currentTimeMillis())
        return when {
            !res.allowed -> tr("Refroidissement : %s", app.toque.core.machine.SafetyPolicy.formatDuration(res.waitMs)) to Ui.WARN
            res.usedMs >= 15_000L -> (base + " · " + tr(
                "moteur %s / %s",
                app.toque.core.machine.SafetyPolicy.formatDuration(res.usedMs),
                app.toque.core.machine.SafetyPolicy.formatDuration(app.toque.core.machine.KneadGuard.MAX_KNEAD_MS),
            )) to Ui.TEXT2
            else -> base to Ui.TEXT2
        }
    }

    fun starButton(c: Context, fav: Boolean, size: Int = 40, onClick: () -> Unit): Pair<FrameLayout, Icon> {
        val box = FrameLayout(c)
        val icon = Icon(c, if (fav) Icon.Kind.STAR_FILLED else Icon.Kind.STAR, if (fav) Ui.ACCENT else Ui.TEXT3)
        box.addView(icon, Ui.flp(Ui.u(20), Ui.u(20), Gravity.CENTER))
        paintStar(box, icon, fav, size)
        box.isClickable = true
        box.tap { onClick() }
        return box to icon
    }

    fun paintStar(box: FrameLayout, icon: Icon, fav: Boolean, size: Int = 40) {
        val r = size / 2f
        box.background = Ui.pressable(Ui.round(if (fav) Ui.ACCENT_SOFT else Ui.SURFACE2, r), r)
        icon.set(if (fav) Icon.Kind.STAR_FILLED else Icon.Kind.STAR)
        icon.color = if (fav) Ui.ACCENT else Ui.TEXT3
        box.contentDescription = if (fav) tr("Retirer des favoris") else tr("Ajouter aux favoris")
    }

    fun cupBadge(a: MainActivity, size: Int = 36): FrameLayout {
        val r = size / 2f
        val box = FrameLayout(a)
        box.background = Ui.pressable(Ui.round(Ui.COOL_SOFT, r), r)
        val iconSize = (size * 0.52f).toInt()
        box.addView(Icon(a, Icon.Kind.CUP, Ui.COOL), Ui.flp(Ui.u(iconSize), Ui.u(iconSize), Gravity.CENTER))
        val tip = tr("Gobelet doseur en place")
        box.contentDescription = tip
        box.isClickable = true
        box.tap { a.toast(tip, Ui.COOL) }
        return box
    }

    fun presetPill(c: Context, onClick: () -> Unit): Pair<LinearLayout, TextView> {
        val pill = Ui.horizontal(c)
        pill.minimumHeight = Ui.u(38)
        pill.setPadding(Ui.u(12), 0, Ui.u(10), 0)
        pill.background = Ui.pressable(Ui.round(Ui.SURFACE2, 14f, Ui.STROKE, 1f), 14f)
        val label = Ui.ellipsize(Ui.text(c, "", 14f, Ui.ACCENT, Ui.MEDIUM))
        pill.addView(label, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(6) })
        pill.addView(Icon(c, Icon.Kind.CHEVRON_DOWN, Ui.ACCENT), LinearLayout.LayoutParams(Ui.u(16), Ui.u(16)))
        pill.isClickable = true
        pill.tap { onClick() }
        return pill to label
    }

    fun showPresetPicker(a: MainActivity, entry: ProgramEntry, selectedIndex: Int, onPick: (Int) -> Unit) {
        val c = a
        val card = Ui.vertical(c)
        card.background = Ui.round(Ui.BG, 28f)
        card.setPadding(Ui.u(26), Ui.u(20), Ui.u(22), Ui.u(20))

        val head = Ui.horizontal(c)
        head.addView(
            Ui.badge(c, entry.icon, Ui.ACCENT, Ui.ACCENT_SOFT, 42),
            LinearLayout.LayoutParams(Ui.u(42), Ui.u(42)).apply { rightMargin = Ui.u(12) },
        )
        head.addView(Ui.title(c, entry.name, 25f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val close = FrameLayout(c)
        close.background = Ui.pressable(Ui.round(Ui.SURFACE2, 21f), 21f)
        close.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT).apply { strokeWidth = 2.2f }, Ui.flp(Ui.u(18), Ui.u(18), Gravity.CENTER))
        close.isClickable = true
        close.contentDescription = tr("Fermer")
        close.tap { a.closeOverlay() }
        head.addView(close, LinearLayout.LayoutParams(Ui.u(42), Ui.u(42)))
        card.addView(head)

        if (entry.eggGrid && entry.presets.size == 9) {
            val cols = listOf(tr("À la coque"), tr("Mollet"), tr("Dur"))
            val sizes = listOf("S", "M", "L")
            val hdr = Ui.horizontal(c)
            hdr.addView(android.view.View(c), LinearLayout.LayoutParams(Ui.u(52), 1))
            for (col in cols) {
                hdr.addView(
                    Ui.text(c, col, 15f, Ui.TEXT2, Ui.MEDIUM).apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(0, Ui.WRAP, 1f),
                )
            }
            card.addView(hdr, Ui.lp(Ui.MATCH, Ui.WRAP, t = 18, b = 8))

            for ((r, sz) in sizes.withIndex()) {
                val row = Ui.horizontal(c)
                row.addView(
                    Ui.title(c, sz, 22f).apply { gravity = Gravity.CENTER },
                    LinearLayout.LayoutParams(Ui.u(52), Ui.u(58)),
                )
                for (colIdx in 0..2) {
                    val idx = r * 3 + colIdx
                    val p = entry.presets[idx]
                    val isSel = idx == selectedIndex
                    val btn = FrameLayout(c)
                    btn.background = Ui.pressable(
                        Ui.round(if (isSel) Ui.ACCENT else Ui.SURFACE, 18f, if (isSel) Ui.ACCENT else Ui.STROKE, 1f),
                        18f,
                    )
                    btn.addView(
                        Ui.text(c, formatDuration(p.seconds), 19f, if (isSel) Ui.ON_ACCENT else Ui.TEXT, Ui.MEDIUM).apply {
                            gravity = Gravity.CENTER
                        },
                        Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER),
                    )
                    btn.isClickable = true
                    btn.tap {
                        a.closeOverlay()
                        onPick(idx)
                    }
                    row.addView(
                        btn,
                        LinearLayout.LayoutParams(0, Ui.u(58), 1f).apply {
                            if (colIdx < 2) rightMargin = Ui.u(10)
                        },
                    )
                }
                card.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
            }
            card.addView(
                Ui.text(c, tr("130 °C · panier vapeur et eau dans le bol"), 14f, Ui.TEXT2).apply {
                    gravity = Gravity.CENTER
                },
                Ui.lp(Ui.MATCH, Ui.WRAP, t = 6),
            )
            a.showOverlay(card, 680)
            return
        }

        val list = Ui.vertical(c)
        for ((idx, p) in entry.presets.withIndex()) {
            val isSel = idx == selectedIndex
            val row = Ui.horizontal(c)
            row.minimumHeight = Ui.u(58)
            row.setPadding(Ui.u(16), Ui.u(10), Ui.u(16), Ui.u(10))
            row.background = Ui.pressable(Ui.round(if (isSel) Ui.ACCENT_SOFT else Ui.SURFACE, 18f), 18f)
            val txt = Ui.vertical(c)
            txt.addView(Ui.text(c, p.label, 17f, if (isSel) Ui.ACCENT else Ui.TEXT, Ui.MEDIUM))
            if (p.detail.isNotEmpty()) {
                txt.addView(Ui.text(c, p.detail, 13.5f, Ui.TEXT2), Ui.lp(t = 2))
            }
            row.addView(txt, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(12) })
            if (isSel) {
                row.addView(Icon(c, Icon.Kind.CHECK, Ui.ACCENT), LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)))
            }
            row.isClickable = true
            row.tap {
                a.closeOverlay()
                onPick(idx)
            }
            list.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        }
        card.addView(list, Ui.lp(Ui.MATCH, Ui.WRAP, t = 16))
        a.showOverlay(card, 640)
    }
}
