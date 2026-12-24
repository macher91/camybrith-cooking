package app.toque.recipes

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.toque.Logbook
import app.toque.Prefs
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.CookidooClient
import app.toque.core.recipes.CookidooCollection
import app.toque.core.recipes.CookidooCollectionPage
import app.toque.core.recipes.CookidooException
import app.toque.core.recipes.CookidooHit
import app.toque.core.recipes.CookidooRegion
import app.toque.core.recipes.CookidooSearchFilter
import app.toque.core.recipes.CookidooSearchPage
import app.toque.core.recipes.CookidooSort
import app.toque.core.recipes.CookidooTokens
import app.toque.core.recipes.Recipe
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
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

    data class CollectionsBundle(
        val managed: List<CookidooCollection>,
        val custom: List<CookidooCollection>,
        val created: List<Cookidoo.ApiRecipeResult>,
    )

    data class RecommendedBundle(
        val planned: List<CookidooHit>,
        val featured: CookidooSearchPage,
        val startPage: Int,
    )

    fun regionLabel(): String = region().baseUrl.removePrefix("https://")

    fun search(filter: CookidooSearchFilter): CookidooSearchPage =
        client().searchRecipes(filter)

    fun search(query: String, page: Int = 0): CookidooSearchPage =
        search(CookidooSearchFilter(query = query, page = page, pageSize = 40))

    fun searchCollections(
        query: String = "",
        languageOnly: Boolean = true,
        sortBy: CookidooSort = CookidooSort.RELEVANCE,
        page: Int = 0,
        limit: Int = 40,
    ): CookidooCollectionPage =
        client().searchCollections(query, languageOnly, sortBy, page, limit)

    fun suggestIngredients(query: String, limit: Int = 8): List<String> = try {
        client().suggestIngredients(query, limit)
    } catch (_: Exception) {
        emptyList()
    }

    fun loadCollectionDetails(collectionId: String): CookidooCollection =
        client().getCollectionDetails(collectionId)

    fun loadPlannedWeek(weekOffset: Int = 0): List<CookidooHit> {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, weekOffset * 7)
        val isoDate = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
        return client().getCalendarWeekHits(isoDate)
    }

    fun loadPlannedTwoWeeks(): Pair<List<CookidooHit>, List<CookidooHit>> {
        val thisWeek = try {
            loadPlannedWeek(0)
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "calendrier : ${e.message}")
            emptyList()
        } catch (e: Exception) {
            log.write("cookidoo", "calendrier : ${e.message}")
            emptyList()
        }
        val nextWeek = try {
            loadPlannedWeek(1)
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "calendrier +1 : ${e.message}")
            emptyList()
        } catch (e: Exception) {
            log.write("cookidoo", "calendrier +1 : ${e.message}")
            emptyList()
        }
        return thisWeek to nextWeek
    }

    fun loadRecommendedToday(
        difficulty: String? = null,
        maxTotalMinutes: Int? = null,
        maxPrepMinutes: Int? = null,
        languageOnly: Boolean = true,
    ): RecommendedBundle {
        val c = client()
        val daySeed = if (difficulty == null && maxTotalMinutes == null && maxPrepMinutes == null) {
            Calendar.getInstance().get(Calendar.DAY_OF_YEAR) % 5
        } else 0
        val filter = CookidooSearchFilter(
            difficulty = difficulty,
            maxTotalMinutes = maxTotalMinutes,
            maxPrepMinutes = maxPrepMinutes,
            topRated = true,
            languageOnly = languageOnly,
            page = daySeed,
            pageSize = 40,
        )
        var res = c.searchRecipes(filter)
        var actualPage = daySeed
        if (daySeed > 0 && res.hits.isEmpty()) {
            actualPage = 0
            res = c.searchRecipes(filter.copy(page = 0))
        }
        return RecommendedBundle(emptyList(), res, actualPage)
    }

    fun loadCollections(): CollectionsBundle {
        val c = client()
        val managed = try {
            c.getManagedCollections()
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "collections gérées : ${e.message}")
            emptyList()
        }
        val custom = try {
            c.getCustomCollections()
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "collections perso : ${e.message}")
            emptyList()
        }
        val created = try {
            c.listCustomRecipes()
        } catch (e: CookidooException) {
            if (e.authError) throw e
            log.write("cookidoo", "recettes créées : ${e.message}")
            emptyList()
        }
        return CollectionsBundle(managed, custom, created)
    }

    fun importBatch(
        ids: List<String>,
        progress: (done: Int, total: Int, title: String) -> Unit = { _, _, _ -> },
    ): Pair<Int, Int> {
        val c = client()
        val existingIds = repo.ids()
        val toFetch = ids.distinct().filter { (Cookidoo.ID_PREFIX + it) !in existingIds }
        if (toFetch.isEmpty()) return 0 to 0
        var imported = 0
        var failed = 0
        val batch = ArrayList<Recipe>(5)
        for ((i, id) in toFetch.withIndex()) {
            try {
                val res = c.getRecipeDetails(id)
                progress(i + 1, toFetch.size, res.recipe.title)
                savePhoto(c, res.recipe.id, res.imageUrl)
                batch += res.recipe
                imported++
                if (batch.size >= 5) {
                    repo.upsertAll(ArrayList(batch), rebuild = false)
                    batch.clear()
                }
            } catch (e: CookidooException) {
                if (e.authError) {
                    if (batch.isNotEmpty()) repo.upsertAll(ArrayList(batch), rebuild = true)
                    throw e
                }
                failed++
                log.write("cookidoo", "import lot $id : ${e.message}")
            }
            if (i + 1 < toFetch.size) pause(150)
        }
        if (batch.isNotEmpty()) {
            repo.upsertAll(ArrayList(batch), rebuild = false)
        }
        repo.refresh()
        return imported to failed
    }

    fun importCreatedRecipe(res: Cookidoo.ApiRecipeResult): Recipe {
        savePhoto(client(), res.recipe.id, res.imageUrl)
        repo.upsertAll(listOf(res.recipe))
        log.write("cookidoo", "importée (créée) : ${res.recipe.title} (${res.recipe.id})")
        return res.recipe
    }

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
