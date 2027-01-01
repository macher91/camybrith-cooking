package app.toque

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Process
import app.toque.core.i18n.I18n
import app.toque.core.machine.TemperatureTable
import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.GuidedSession
import app.toque.core.recipes.Recipe
import app.toque.machine.MachineClient
import app.toque.recipes.Fridge
import app.toque.recipes.RecipeRepo
import app.toque.recipes.WebEditor
import app.toque.ui.MainActivity
import app.toque.ui.Section
import java.util.Locale

class ToqueApp : Application() {
    lateinit var prefs: Prefs
        private set
    lateinit var log: Logbook
        private set
    val machine: MachineClient by lazy { MachineClient(this) }
    val recipes: RecipeRepo by lazy { RecipeRepo(this) }
    val fridge: Fridge by lazy { Fridge(this) }
    val homeAssistant: HomeAssistant by lazy { HomeAssistant(this) }
    val kneadGuard: app.toque.core.machine.KneadGuard by lazy {
        app.toque.core.machine.KneadGuard(prefs.kneadUsedMs, prefs.kneadUpdatedMs) { used, at ->
            prefs.kneadUsedMs = used
            prefs.kneadUpdatedMs = at
        }
    }

    /** Session de cuisine guidée en cours (survit aux changements d'onglet et reconstructions d'Activity). */
    var guidedSession: GuidedSession? = null
        private set
    /** Onglet d'où provient la session guidée en cours. */
    var guidedSection: Section = Section.RECIPES
    /** Vrai quand la personne a volontairement quitté l'écran de recette (Retour ou clic sur l'onglet actif). */
    var guidedMinimized: Boolean = false
    /** Recette guidée affichée et son étape (pour MQTT) ; null hors de l'écran de recette. */
    @Volatile var cooking: Pair<Recipe, Int>? = null

    fun startGuided(recipe: Recipe, section: Section): GuidedSession {
        val existing = guidedSession
        if (existing?.recipe?.id == recipe.id) {
            guidedSection = section
            guidedMinimized = false
            saveGuided()
            return existing
        }
        val sameSaved = prefs.guidedRecipe == recipe.id
        val created = GuidedSession(
            recipe = recipe,
            startStep = if (sameSaved) prefs.guidedStep else 0,
            doneSteps = if (sameSaved) prefs.guidedDone else emptySet(),
            reviewedSteps = if (sameSaved) prefs.guidedReviewed else emptySet(),
        )
        guidedSession = created
        guidedSection = section
        guidedMinimized = false
        saveGuided()
        return created
    }

    fun restoreGuided(id: String): GuidedSession? {
        val existing = guidedSession
        if (existing?.recipe?.id == id) {
            guidedMinimized = false
            return existing
        }
        val r = recipes.get(id) ?: return null
        val sec = if (r.id.startsWith(Cookidoo.ID_PREFIX)) Section.THERMOMIX else Section.RECIPES
        return startGuided(r, sec)
    }

    fun saveGuided() {
        val s = guidedSession ?: return
        prefs.guidedRecipe = s.recipe.id
        prefs.guidedStep = s.index
        prefs.guidedDone = s.done
        prefs.guidedReviewed = s.reviewed
        cooking = s.recipe to s.index
    }

    fun clearGuided() {
        guidedSession = null
        guidedMinimized = false
        cooking = null
        prefs.guidedRecipe = ""
        prefs.guidedStep = 0
        prefs.guidedDone = emptySet()
        prefs.guidedReviewed = emptySet()
    }
    /** Dernière anomalie du compilateur repérée (vide si aucune) : affichée par l'interface. */
    @Volatile var compilerProblem = ""
    val compilerWatch: CompilerWatch by lazy { CompilerWatch(log) { what -> compilerProblem = what; compilerListener?.invoke(what) } }
    var compilerListener: ((String) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        log = Logbook(this)
        TemperatureTable.current = prefs.activeRobot.temperatures
        LanguageFiles.install(this, log)
        I18n.select(I18n.resolve(prefs.language, Locale.getDefault().language).code)
        if (!isMainProcess()) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                log.crash("interface", error)
                val now = System.currentTimeMillis()
                val recent = now - prefs.lastCrashMs < 10_000
                prefs.lastCrashMs = now
                if (recent) throw error // évite une boucle de relances
                // Relance discrète de l'interface ; le processus machine, lui, continue.
                val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val pi = PendingIntent.getActivity(this, 1, intent, PendingIntent.FLAG_ONE_SHOT)
                (getSystemService(Context.ALARM_SERVICE) as AlarmManager).set(AlarmManager.RTC, System.currentTimeMillis() + 800, pi)
                Process.killProcess(Process.myPid())
                System.exit(10)
            } catch (_: Throwable) {
                previous?.uncaughtException(thread, error)
            }
        }
        log.write("interface", "démarrage")
        CompileGuard.check(this, log)
        TimeSync.start(this, prefs, log)
        if (prefs.editorEnabled) WebEditor.apply(this)
        homeAssistant.restart()
        // Version prudente (tout interprété) : rien à surveiller.
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_VM_SAFE_MODE == 0 && !CompileGuard.compiling) compilerWatch.start()
    }

    /**
     * Pendant la compilation lancée par [CompileGuard] : écran d'attente tout simple, sans le reste
     * de l'interface (son code pourrait être mal compilé d'ici là). Vrai si l'écran d'attente est affiché.
     */
    fun prepare(activity: android.app.Activity): Boolean {
        if (!CompileGuard.compiling) return false
        activity.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val text = android.widget.TextView(activity).apply {
            text = app.toque.core.i18n.tr("Préparation de l'appli après la mise à jour (une à deux minutes)…")
            textSize = 26f
            setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
            setBackgroundColor(android.graphics.Color.BLACK)
            setPadding(64, 64, 64, 64)
        }
        activity.setContentView(text)
        return true
    }

    private fun isMainProcess(): Boolean {
        val pid = Process.myPid()
        val am = getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val name = am.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName ?: return true
        return name == packageName
    }

    companion object {
        fun of(c: Context): ToqueApp = c.applicationContext as ToqueApp
    }
}
