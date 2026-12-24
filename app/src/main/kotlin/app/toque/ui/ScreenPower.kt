package app.toque.ui

import android.content.Context
import android.os.PowerManager
import app.toque.core.machine.RootShell
import java.util.concurrent.Executors

/**
 * Extinction et réveil matériels de l'écran (rétroéclairage réellement coupé) via le root.
 * Sur appareil non rooté, l'appel échoue silencieusement et l'écran noir logiciel reste actif.
 */
object ScreenPower {
    /** Journal de l'appli (posé par l'activité). */
    @Volatile var log: (String) -> Unit = {}

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "camybrith-ecran").apply { isDaemon = true }
    }

    fun isInteractive(c: Context): Boolean {
        val pm = c.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return pm.isInteractive
    }

    /** Coupe le rétroéclairage et la dalle (KEYCODE_SLEEP = 223). */
    fun sleep() {
        worker.execute {
            val r = RootShell.run("input keyevent 223", 8_000)
            if (!r.ok) log("veille matérielle impossible : ${r.err.trim()}")
        }
    }

    /** Rallume la dalle et le rétroéclairage (KEYCODE_WAKEUP = 224). */
    fun wake() {
        worker.execute {
            val r = RootShell.run("input keyevent 224", 8_000)
            if (!r.ok) log("réveil matériel impossible : ${r.err.trim()}")
        }
    }
}
