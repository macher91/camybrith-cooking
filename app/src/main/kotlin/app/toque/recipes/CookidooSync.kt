package app.toque.recipes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.toque.Logbook
import app.toque.Prefs
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.CookidooClient
import app.toque.core.recipes.CookidooException
import app.toque.core.recipes.CookidooRegion
import app.toque.core.recipes.CookidooSearchPage
import app.toque.core.recipes.CookidooTokens
import app.toque.core.recipes.Recipe
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Synchronisation du compte Cookidoo (collections, recettes créées, Ma semaine)
 * et recherche/import unitaire avec conversion automatique Thermomix → Monsieur Cuisine Smart.
 */
class CookidooSync(
    private val prefs: Prefs,
    private val repo: RecipeRepo,
    private val log: Logbook,
) {
    private fun region(): CookidooRegion =
        CookidooRegion.of(prefs.cookidooRegion) ?: CookidooRegion.defaultForLanguage(I18n.code)

    private fun storedTokens(): CookidooTokens? {
        if (!prefs.cookidooLoggedIn) return null
        return CookidooTokens(prefs.cookidooAccessToken, prefs.cookidooRefreshToken, prefs.cookidooExpiresAtMs)
    }

    private fun saveTokens(t: CookidooTokens) {
        prefs.cookidooAccessToken = t.accessToken
        prefs.cookidooRefreshToken = t.refreshToken
        prefs.cookidooExpiresAtMs = t.expiresAtMs
    }

    private fun client(r: CookidooRegion = region()): CookidooClient =
        CookidooClient(r, storedTokens()) { updated -> saveTokens(updated) }

    fun login(email: String, password: String, regionCode: String): String {
        val r = CookidooRegion.of(regionCode) ?: CookidooRegion.defaultForLanguage(I18n.code)
        val c = CookidooClient(r) { updated -> saveTokens(updated) }
        c.login(email.trim(), password)
        prefs.cookidooRegion = r.code
        prefs.cookidooEmail = email.trim()
        val user = c.getUserName().orEmpty()
        prefs.cookidooUser = user
        log.write("cookidoo", "connecté (${r.code})")
        return user.ifBlank { email.trim() }
    }

    fun search(query: String, page: Int = 0): CookidooSearchPage =
        client().searchRecipes(query, page = page, pageSize = 20)

    fun importRecipe(id: String, isCustom: Boolean = false): Recipe {
        val c = client()
        val res = if (isCustom) c.getCustomRecipe(id) else c.getRecipeDetails(id)
        savePhoto(c, res.recipe.id, res.imageUrl)
        repo.upsertAll(listOf(res.recipe))
        log.write("cookidoo", "importée : ${res.recipe.title} (${res.recipe.id})")
        return res.recipe
    }

    fun downloadThumbnail(url: String): Bitmap? = try {
        val bytes = client().downloadBytes(url, maxBytes = 2 * 1024 * 1024)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Exception) {
        null
    }

    fun syncAccount(progress: (String) -> Unit = {}): LidlSync.Report {
        if (!running.compareAndSet(false, true)) {
            return LidlSync.Report(false, tr("Synchronisation Cookidoo déjà en cours"))
        }
        try {
            return runSync(progress)
        } catch (e: CookidooException) {
            log.write("cookidoo", "échec : ${e.message}")
            return LidlSync.Report(false, e.message ?: tr("Erreur Cookidoo"))
        } catch (e: Exception) {
            log.crash("cookidoo", e)
            return LidlSync.Report(false, tr("Synchronisation Cookidoo impossible : %s", e.message ?: e.toString()))
        } finally {
            running.set(false)
        }
    }

    private fun runSync(progress: (String) -> Unit): LidlSync.Report {
        val c = client()
        val existingIds = repo.ids()
        val catalogueIds = LinkedHashSet<String>()

        progress(tr("Lecture des collections Cookidoo…"))
        try {
            for (col in c.getManagedCollections()) catalogueIds += col.recipeIds
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "collections gérées : ${e.message}")
        }
        try {
            for (col in c.getCustomCollections()) catalogueIds += col.recipeIds
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "collections perso : ${e.message}")
        }

        progress(tr("Lecture de Ma semaine…"))
        try {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val (weekCat, _) = c.getCalendarWeekIds(today)
            catalogueIds += weekCat
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "calendrier : ${e.message}")
        }

        var imported = 0
        var failed = 0
        val toFetch = catalogueIds.filter { (Cookidoo.ID_PREFIX + it) !in existingIds }
        val batch = ArrayList<Recipe>(10)
        for ((i, id) in toFetch.withIndex()) {
            progress(tr("Cookidoo : %d / %d", i + 1, toFetch.size))
            try {
                val res = c.getRecipeDetails(id)
                savePhoto(c, res.recipe.id, res.imageUrl)
                batch += res.recipe
                imported++
                if (batch.size >= 10) {
                    repo.upsertAll(ArrayList(batch), rebuild = false)
                    batch.clear()
                }
            } catch (e: CookidooException) {
                if (e.authError) throw e
                failed++
                log.write("cookidoo", "recette $id : ${e.message}")
            }
            pause(200)
        }
        if (batch.isNotEmpty()) {
            repo.upsertAll(ArrayList(batch), rebuild = false)
            batch.clear()
        }

        progress(tr("Lecture des recettes créées…"))
        try {
            val custom = c.listCustomRecipes()
            for (res in custom) {
                savePhoto(c, res.recipe.id, res.imageUrl)
                batch += res.recipe
                if (res.recipe.id !in existingIds) imported++
            }
            if (batch.isNotEmpty()) repo.upsertAll(ArrayList(batch), rebuild = false)
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "recettes créées : ${e.message}")
        }

        repo.refresh()
        val msg = when {
            failed > 0 -> tr("%d nouvelles recettes Cookidoo (%d en échec)", imported, failed)
            imported > 0 -> tr("%d nouvelles recettes Cookidoo importées", imported)
            else -> tr("Compte Cookidoo déjà à jour")
        }
        val stamp = SimpleDateFormat(tr("dd/MM à HH:mm"), I18n.locale).format(Date())
        prefs.cookidooLastSync = "$stamp : $msg"
        log.write("cookidoo", msg)
        return LidlSync.Report(true, msg, imported)
    }

    private fun savePhoto(c: CookidooClient, recipeId: String, imageUrl: String?) {
        if (imageUrl.isNullOrBlank()) return
        val name = Cookidoo.imageName(recipeId)
        val target = File(repo.imagesDir, name)
        if (target.isFile && target.length() > 0L) return
        try {
            val bytes = c.downloadBytes(imageUrl, maxBytes = 8 * 1024 * 1024)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0) return
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= MAX_WIDTH) sample *= 2
            var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return
            if (bmp.width > MAX_WIDTH) {
                val scaled = Bitmap.createScaledBitmap(bmp, MAX_WIDTH, bmp.height * MAX_WIDTH / bmp.width, true)
                if (scaled !== bmp) bmp.recycle()
                bmp = scaled
            }
            val tmp = File(repo.imagesDir, "$name.part")
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bmp.recycle()
            if (!tmp.renameTo(target)) tmp.delete()
        } catch (e: Exception) {
            log.write("cookidoo", "photo $recipeId : ${e.message}")
        }
    }

    private fun pause(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    companion object {
        private const val MAX_WIDTH = 800
        private val running = AtomicBoolean(false)
        val isRunning: Boolean get() = running.get()
    }
}
