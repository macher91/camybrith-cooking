package app.toque.ui.screens

import android.content.Context
import android.view.Gravity
import android.widget.FrameLayout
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
                list += ProgramEntry(
                    key = sp.key,
                    icon = if (sp.heated) Icon.Kind.THERMO else Icon.Kind.BLADE,
                    name = sp.label,
                    description = sp.description,
                    defaultS = sp.defaultS, minS = sp.minS, maxS = sp.maxS, stepS = sp.stepS,
                    heated = sp.heated, defaultC = sp.defaultC, minC = sp.minC, maxC = sp.maxC, stepC = sp.stepC,
                    preheatUnknown = sp.preheat,
                    clampTemp = { sp.clampTemperature(it) },
                ) { ms, c -> sp.job(ms, c) }
            }
        }
        return list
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
    fun start(a: MainActivity, entry: ProgramEntry, seconds: Int, celsius: Int) {
        a.startJob(entry.make(seconds * 1000L, celsius)) { v ->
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
}
