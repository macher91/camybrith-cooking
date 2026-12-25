package app.toque.ui.screens

import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.CookidooCategory
import app.toque.core.recipes.CookidooCollection
import app.toque.core.recipes.CookidooHit
import app.toque.core.recipes.CookidooSearchFilter
import app.toque.core.recipes.CookidooSort
import app.toque.recipes.CookidooSync
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Section
import app.toque.ui.Ui
import app.toque.ui.tap
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Espace dédié Cookidoo :
 *  - Recommandées (Ma semaine + recettes les mieux notées du jour, filtres rapides, pagination infinie)
 *  - Recettes (recherche avec ou sans mot-clé, tri complet, catégories, temps, portions, ingrédients/exclus, tags, notes, difficulté, langue)
 *  - Collections (catalogue public Cookidoo avec tri, collections enregistrées, listes perso, recettes créées et import complet d'une collection)
 */
class CookidooScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Cookidoo")
    override val section = Section.COOKIDOO

    private val sync = CookidooSync(a.prefs, a.app.recipes, a.app.log)
    private var existingIds: Set<String> = emptySet()
    private var activeTab = TAB_RECOMMENDED
    private var loggedInRendered = false

    private lateinit var rootFrame: FrameLayout
    private lateinit var loggedOutView: View
    private lateinit var loggedInView: LinearLayout
    private lateinit var contentHost: FrameLayout
    private lateinit var regionChip: LinearLayout

    // --- Tab 0: Recommended today
    private lateinit var recView: LinearLayout
    private lateinit var recChips: LinearLayout
    private lateinit var recStatus: TextView
    private lateinit var recGrid: GridView
    private val recAdapter = HitAdapter({ recHits })
    private var recHits: List<CookidooHit> = emptyList()
    private var recTotal = 0
    private var recNextPage = 0
    private var recHasMore = false
    private var recLoading = false
    private var recLoadedOnce = false
    private var recGen = 0
    private var recDifficulty: String? = null
    private var recMaxTotal: Int? = null
    private var recMaxPrep: Int? = null
    private var recLangOnly = true

    // --- Tab 1: My week (this week + next week)
    private lateinit var planView: LinearLayout
    private lateinit var planChips: LinearLayout
    private lateinit var planStatus: TextView
    private lateinit var planGrid: GridView
    private val planAdapter = HitAdapter({ planShown })
    private var planThisWeek: List<CookidooHit> = emptyList()
    private var planNextWeek: List<CookidooHit> = emptyList()
    private var planShown: List<CookidooHit> = emptyList()
    private var planFilter = PLAN_ALL
    private var planLoading = false
    private var planLoadedOnce = false
    private var planGen = 0

    // --- Tab 2: Recipes search, sort & full filters
    private lateinit var searchView: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchChips: LinearLayout
    private lateinit var searchStatus: TextView
    private lateinit var searchGrid: GridView
    private val searchAdapter = HitAdapter({ searchHits })
    private var searchHits: List<CookidooHit> = emptyList()
    private var searchTotal = 0
    private var searchNextPage = 0
    private var searchHasMore = false
    private var searchLoading = false
    private var searchLoadedOnce = false
    private var searchGen = 0
    private var filterSort: CookidooSort = CookidooSort.RELEVANCE
    private var filterCategories: MutableSet<String> = LinkedHashSet()
    private var filterDifficulty: String? = null
    private var filterMaxTotal: Int? = null
    private var filterMaxPrep: Int? = null
    private var filterPortions: Int? = null
    private var filterRatings: MutableSet<Int> = LinkedHashSet()
    private var filterIngredients: MutableList<String> = ArrayList()
    private var filterExcludeIngredients: MutableList<String> = ArrayList()
    private var filterTags: MutableList<String> = ArrayList()
    private var filterLangOnly = true

    // --- Tab 3: Collections (public catalog + personal lists + created recipes)
    private lateinit var colView: FrameLayout
    private lateinit var colListView: LinearLayout
    private lateinit var colDetailView: LinearLayout
    private lateinit var colSearchBar: LinearLayout
    private lateinit var colSearchInput: EditText
    private lateinit var colChips: LinearLayout
    private lateinit var colStatus: TextView
    private lateinit var colGrid: GridView
    private lateinit var colDetailTitle: TextView
    private lateinit var colDetailCount: TextView
    private lateinit var colDetailImportBtn: LinearLayout
    private lateinit var colDetailStatus: TextView
    private lateinit var colDetailGrid: GridView
    private val colListAdapter = CollectionsAdapter()
    private val colDetailAdapter = HitAdapter({ openCollection?.recipes.orEmpty() })
    private var catalogCols: List<CookidooCollection> = emptyList()
    private var catalogNextPage = 0
    private var catalogHasMore = false
    private var catalogLoading = false
    private var catalogLoadedOnce = false
    private var catalogGen = 0
    private var catalogLangOnly = true
    private var catalogSort: CookidooSort = CookidooSort.RELEVANCE
    private var managedCols: List<CookidooCollection> = emptyList()
    private var customCols: List<CookidooCollection> = emptyList()
    private var createdRecipes: List<Cookidoo.ApiRecipeResult> = emptyList()
    private var colItems: List<ColEntry> = emptyList()
    private var colFilter = COL_CATALOG
    private var colPersonalLoading = false
    private var colPersonalLoadedOnce = false
    private var openCollection: CookidooCollection? = null
    private var colDetailGen = 0

    private var importBusy = false

    override fun build(): View {
        rootFrame = FrameLayout(c)
        loggedOutView = buildLoggedOut()
        loggedInView = buildLoggedIn()
        rootFrame.addView(loggedOutView, Ui.flp())
        rootFrame.addView(loggedInView, Ui.flp())
        syncLoginState(loadIfNeeded = false)
        return rootFrame
    }

    override fun onShow() {
        existingIds = a.app.recipes.ids()
        syncLoginState(loadIfNeeded = true)
        if (a.prefs.cookidooLoggedIn) {
            Ui.chipText(regionChip).text = sync.regionLabel()
            refreshAdapters()
            updateCollectionImportButton()
        }
    }

    private fun syncLoginState(loadIfNeeded: Boolean) {
        val loggedIn = a.prefs.cookidooLoggedIn
        loggedOutView.visibility = if (loggedIn) View.GONE else View.VISIBLE
        loggedInView.visibility = if (loggedIn) View.VISIBLE else View.GONE
        if (loggedIn && !loggedInRendered) {
            loggedInRendered = true
            switchTab(activeTab, loadIfNeeded = loadIfNeeded)
        } else if (loggedIn && loadIfNeeded) {
            ensureTabLoaded(activeTab)
        } else if (!loggedIn) {
            loggedInRendered = false
        }
    }

    private fun buildLoggedOut(): View {
        val wrap = FrameLayout(c)
        wrap.setPadding(Ui.u(28), Ui.u(20), Ui.u(28), Ui.u(20))
        val card = Ui.card(c, radius = 26f)
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.setPadding(Ui.u(36), Ui.u(34), Ui.u(36), Ui.u(34))
        card.addView(Ui.badge(c, Icon.Kind.COOKIDOO, Ui.ACCENT, Ui.ACCENT_SOFT, size = 68), Ui.lp(Ui.u(68), Ui.u(68), b = 16))
        card.addView(Ui.title(c, tr("Cookidoo"), 30f).apply { gravity = Gravity.CENTER }, Ui.lp(Ui.WRAP, Ui.WRAP, b = 10))
        card.addView(
            Ui.text(
                c,
                tr("Connectez votre compte Cookidoo pour parcourir les recommandations du jour, filtrer les recettes et ouvrir vos collections."),
                17f,
                Ui.TEXT2,
            ).apply { gravity = Gravity.CENTER; setLineSpacing(0f, 1.2f) },
            Ui.lp(Ui.u(540), Ui.WRAP, b = 22),
        )
        card.addView(Ui.button(c, tr("Connecter dans Réglages"), Ui.Style.PRIMARY, Icon.Kind.SLIDERS, height = 58) {
            a.open(Section.SETTINGS)
        }, Ui.lp(Ui.WRAP, Ui.WRAP))
        wrap.addView(card, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
        return wrap
    }

    private fun buildLoggedIn(): LinearLayout {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(2), Ui.u(22), Ui.u(8))

        val header = Ui.horizontal(c)
        val seg = Ui.segmented(
            c,
            listOf(
                Icon.Kind.STAR to tr("Recommandées"),
                Icon.Kind.CLOCK to tr("Ma semaine"),
                Icon.Kind.SEARCH to tr("Recettes"),
                Icon.Kind.GRID to tr("Collections"),
            ),
            selected = activeTab,
            height = 46,
        ) { pick -> switchTab(pick, loadIfNeeded = true) }
        header.addView(seg, Ui.lp(Ui.WRAP, Ui.WRAP))
        header.addView(Ui.spacer(c, weight = 1f))
        regionChip = Ui.chip(c, sync.regionLabel(), Icon.Kind.COOKIDOO, Ui.TEXT2, Ui.SURFACE2, size = 14f)
        header.addView(regionChip, Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
        header.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.SYNC, height = 46, textSize = 18f) {
            refreshActiveTab()
        })
        root.addView(header, Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))

        contentHost = FrameLayout(c)
        recView = buildRecommendedTab()
        planView = buildPlannedTab()
        searchView = buildSearchTab()
        colView = buildCollectionsTab()
        contentHost.addView(recView, Ui.flp())
        contentHost.addView(planView, Ui.flp())
        contentHost.addView(searchView, Ui.flp())
        contentHost.addView(colView, Ui.flp())
        root.addView(contentHost, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        return root
    }

    private fun switchTab(tab: Int, loadIfNeeded: Boolean) {
        activeTab = tab
        recView.visibility = if (tab == TAB_RECOMMENDED) View.VISIBLE else View.GONE
        planView.visibility = if (tab == TAB_PLANNED) View.VISIBLE else View.GONE
        searchView.visibility = if (tab == TAB_RECIPES) View.VISIBLE else View.GONE
        colView.visibility = if (tab == TAB_COLLECTIONS) View.VISIBLE else View.GONE
        if (loadIfNeeded) ensureTabLoaded(tab)
    }

    private fun ensureTabLoaded(tab: Int) {
        when (tab) {
            TAB_RECOMMENDED -> if (!recLoadedOnce && !recLoading) loadRecommended(reset = true)
            TAB_PLANNED -> if (!planLoadedOnce && !planLoading) loadPlanned()
            TAB_RECIPES -> if (!searchLoadedOnce && !searchLoading) runSearch(reset = true)
            TAB_COLLECTIONS -> {
                if (colFilter == COL_CATALOG && !catalogLoadedOnce && !catalogLoading) loadCatalogCollections(reset = true)
                else if (colFilter != COL_CATALOG && !colPersonalLoadedOnce && !colPersonalLoading) loadPersonalCollections()
            }
        }
    }

    private fun refreshActiveTab() {
        when (activeTab) {
            TAB_RECOMMENDED -> loadRecommended(reset = true)
            TAB_PLANNED -> loadPlanned()
            TAB_RECIPES -> runSearch(reset = true)
            TAB_COLLECTIONS -> {
                if (colFilter == COL_CATALOG) loadCatalogCollections(reset = true)
                else loadPersonalCollections()
            }
        }
    }

    // ------------------------------------------------------------------ Tab 0: Recommended today

    private fun buildRecommendedTab(): LinearLayout {
        val root = Ui.vertical(c)

        val scroller = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        recChips = Ui.horizontal(c)
        recChips.setPadding(0, Ui.u(2), 0, Ui.u(2))
        scroller.addView(recChips)
        root.addView(scroller, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        renderRecChips()

        recStatus = Ui.text(c, tr("Chargement des recommandations…"), 15f, Ui.TEXT2)
        root.addView(recStatus, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        recGrid = makeHitGrid(recAdapter, { recHits }) {
            if (recHasMore && !recLoading) loadRecommended(reset = false)
        }
        root.addView(recGrid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        return root
    }

    private fun renderRecChips() {
        recChips.removeAllViews()
        val allOn = recDifficulty == null && recMaxTotal == null && recMaxPrep == null
        fun add(label: String, selected: Boolean, icon: Icon.Kind? = null, onClick: () -> Unit) {
            recChips.addView(Ui.toggleChip(c, label, selected, icon) { onClick() }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        }
        add(tr("Toutes"), allOn) {
            recDifficulty = null
            recMaxTotal = null
            recMaxPrep = null
            renderRecChips()
            loadRecommended(reset = true)
        }
        add(tr("Facile"), recDifficulty == "easy") {
            recDifficulty = if (recDifficulty == "easy") null else "easy"
            renderRecChips()
            loadRecommended(reset = true)
        }
        add(tr("≤ 30 min"), recMaxTotal == 30, Icon.Kind.CLOCK) {
            recMaxTotal = if (recMaxTotal == 30) null else 30
            renderRecChips()
            loadRecommended(reset = true)
        }
        add(tr("Prép. ≤ 15 min"), recMaxPrep == 15, Icon.Kind.TIMER) {
            recMaxPrep = if (recMaxPrep == 15) null else 15
            renderRecChips()
            loadRecommended(reset = true)
        }
        add(tr("Ma langue"), recLangOnly) {
            recLangOnly = !recLangOnly
            renderRecChips()
            loadRecommended(reset = true)
        }
    }

    // ------------------------------------------------------------------ Tab 1: My week

    private fun buildPlannedTab(): LinearLayout {
        val root = Ui.vertical(c)

        val scroller = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        planChips = Ui.horizontal(c)
        planChips.setPadding(0, Ui.u(2), 0, Ui.u(2))
        scroller.addView(planChips)
        root.addView(scroller, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        renderPlanChips()

        planStatus = Ui.text(c, tr("Chargement du planning…"), 15f, Ui.TEXT2)
        root.addView(planStatus, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        planGrid = makeHitGrid(planAdapter, { planShown }) {}
        root.addView(planGrid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        return root
    }

    private fun renderPlanChips() {
        planChips.removeAllViews()
        fun add(label: String, mode: Int) {
            planChips.addView(Ui.toggleChip(c, label, planFilter == mode) {
                planFilter = mode
                renderPlanChips()
                rebuildPlannedList()
            }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        }
        add(tr("Toutes"), PLAN_ALL)
        add(tr("Cette semaine"), PLAN_THIS_WEEK)
        add(tr("Semaine prochaine"), PLAN_NEXT_WEEK)
    }

    private fun rebuildPlannedList() {
        planShown = when (planFilter) {
            PLAN_THIS_WEEK -> planThisWeek
            PLAN_NEXT_WEEK -> planNextWeek
            else -> mergeHits(planThisWeek, planNextWeek)
        }
        planAdapter.notifyDataSetChanged()
        if (!planLoading) {
            planStatus.text = if (planShown.isEmpty()) tr("Aucune recette planifiée.")
            else tr("%d recettes affichées", planShown.size)
        }
    }

    private fun loadPlanned() {
        planGen++
        val gen = planGen
        planLoading = true
        planStatus.text = tr("Chargement du planning…")
        Thread {
            try {
                existingIds = a.app.recipes.ids()
                val (thisWeek, nextWeek) = sync.loadPlannedTwoWeeks()
                view.post {
                    if (gen != planGen) return@post
                    planLoading = false
                    planLoadedOnce = true
                    planThisWeek = thisWeek
                    planNextWeek = nextWeek
                    rebuildPlannedList()
                }
            } catch (e: Exception) {
                view.post {
                    if (gen != planGen) return@post
                    planLoading = false
                    planStatus.text = e.message ?: tr("Erreur Cookidoo")
                    a.toast(planStatus.text.toString(), Ui.WARN)
                }
            }
        }.start()
    }

    private fun loadRecommended(reset: Boolean) {
        if (reset) {
            recGen++
            recLoading = true
            recStatus.text = tr("Chargement des recommandations…")
        } else {
            if (recLoading || !recHasMore) return
            recLoading = true
            recStatus.text = tr("Chargement de la suite…")
        }
        val gen = recGen
        val diff = recDifficulty
        val maxTot = recMaxTotal
        val maxPrep = recMaxPrep
        val langOnly = recLangOnly
        val targetPage = recNextPage
        Thread {
            try {
                existingIds = a.app.recipes.ids()
                if (reset) {
                    val bundle = sync.loadRecommendedToday(
                        difficulty = diff,
                        maxTotalMinutes = maxTot,
                        maxPrepMinutes = maxPrep,
                        languageOnly = langOnly,
                    )
                    view.post {
                        if (gen != recGen) return@post
                        recLoading = false
                        recLoadedOnce = true
                        recHits = bundle.featured.hits.distinctBy { it.id }
                        recTotal = bundle.featured.total
                        recHasMore = bundle.featured.hasMore
                        recNextPage = bundle.startPage + 1
                        recAdapter.notifyDataSetChanged()
                        updateHitsStatus(recStatus, recHits.size, recTotal)
                    }
                } else {
                    val res = sync.search(CookidooSearchFilter(
                        difficulty = diff,
                        maxTotalMinutes = maxTot,
                        maxPrepMinutes = maxPrep,
                        topRated = true,
                        languageOnly = langOnly,
                        page = targetPage,
                        pageSize = PAGE_SIZE,
                    ))
                    view.post {
                        if (gen != recGen) return@post
                        recLoading = false
                        val merged = mergeHits(recHits, res.hits)
                        val added = merged.size - recHits.size
                        recHits = merged
                        if (res.total > recTotal) recTotal = res.total
                        recHasMore = res.hasMore && added > 0
                        recNextPage = targetPage + 1
                        recAdapter.notifyDataSetChanged()
                        updateHitsStatus(recStatus, recHits.size, recTotal)
                    }
                }
            } catch (e: Exception) {
                view.post {
                    if (gen != recGen) return@post
                    recLoading = false
                    recStatus.text = e.message ?: tr("Erreur Cookidoo")
                    a.toast(recStatus.text.toString(), Ui.WARN)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ Tab 1: Recipes search, sort & filters

    private fun buildSearchTab(): LinearLayout {
        val root = Ui.vertical(c)

        val bar = Ui.horizontal(c)
        val field = Ui.horizontal(c)
        field.setPadding(Ui.u(18), 0, Ui.u(6), 0)
        field.background = Ui.round(Ui.SURFACE, 26f)
        Ui.lift(field, 2f)
        field.addView(Icon(c, Icon.Kind.SEARCH, Ui.TEXT2).apply { strokeWidth = 2.1f }, LinearLayout.LayoutParams(Ui.u(21), Ui.u(21)).apply { rightMargin = Ui.u(10) })
        searchInput = EditText(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(17.5f))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            hint = tr("Rechercher sur Cookidoo…")
            background = null
            setPadding(0, 0, 0, 0)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, _, _ -> runSearch(reset = true); true }
        }
        field.addView(searchInput, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        val clear = FrameLayout(c)
        clear.background = Ui.pressable(Ui.round(Ui.SURFACE2, 19f), 19f)
        clear.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2).apply { strokeWidth = 2.3f }, Ui.flp(Ui.u(16), Ui.u(16), Gravity.CENTER))
        clear.isClickable = true
        clear.contentDescription = tr("Effacer")
        clear.tap { searchInput.setText(""); runSearch(reset = true) }
        field.addView(clear, LinearLayout.LayoutParams(Ui.u(38), Ui.u(38)))
        bar.addView(field, LinearLayout.LayoutParams(0, Ui.u(52), 1f).apply { rightMargin = Ui.u(10) })
        bar.addView(Ui.button(c, tr("Rechercher"), Ui.Style.PRIMARY, Icon.Kind.SEARCH, height = 52, textSize = 16f) {
            runSearch(reset = true)
        })
        root.addView(bar, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        val scroller = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        searchChips = Ui.horizontal(c)
        searchChips.setPadding(0, Ui.u(2), 0, Ui.u(2))
        scroller.addView(searchChips)
        root.addView(scroller, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        renderSearchChips()

        searchStatus = Ui.text(c, "", 15f, Ui.TEXT2)
        root.addView(searchStatus, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        searchGrid = makeHitGrid(searchAdapter, { searchHits }) {
            if (searchHasMore && !searchLoading) runSearch(reset = false)
        }
        root.addView(searchGrid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        return root
    }

    private fun extraFilterCount(): Int {
        var n = filterIngredients.size + filterExcludeIngredients.size + filterTags.size
        if (filterRatings.isNotEmpty()) n++
        if (filterDifficulty != null) n++
        return n
    }

    private fun renderSearchChips() {
        searchChips.removeAllViews()
        fun add(label: String, selected: Boolean, icon: Icon.Kind? = null, onClick: () -> Unit) {
            searchChips.addView(Ui.toggleChip(c, label, selected, icon) { onClick() }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        }
        val sortLabel = if (filterSort == CookidooSort.RELEVANCE) tr("Trier") else tr(filterSort.labelKey)
        add(sortLabel, filterSort != CookidooSort.RELEVANCE, Icon.Kind.SLIDERS) {
            showSortModal(CookidooSort.values().toList(), filterSort) { picked ->
                filterSort = picked
                renderSearchChips()
                runSearch(reset = true)
            }
        }
        val catLabel = if (filterCategories.isEmpty()) tr("Catégorie") else tr("Catégorie (%d)", filterCategories.size)
        add(catLabel, filterCategories.isNotEmpty(), Icon.Kind.GRID) {
            showCategoriesModal()
        }
        val timeActive = filterMaxPrep != null || filterMaxTotal != null
        val timeLabel = when {
            filterMaxPrep != null && filterMaxTotal != null -> "≤ $filterMaxPrep / ≤ $filterMaxTotal min"
            filterMaxTotal != null -> "≤ $filterMaxTotal min"
            filterMaxPrep != null -> tr("Prép. ≤ %d min", filterMaxPrep)
            else -> tr("Temps")
        }
        add(timeLabel, timeActive, Icon.Kind.CLOCK) {
            showTimeModal()
        }
        val portionsLabel = if (filterPortions == null) tr("Portions") else {
            val pText = if (filterPortions == 8) "8+" else filterPortions.toString()
            tr("Portions : %s", pText)
        }
        add(portionsLabel, filterPortions != null, Icon.Kind.PLATE) {
            showPortionsModal()
        }
        val extraCount = extraFilterCount()
        val filtersLabel = if (extraCount == 0) tr("Filtres") else tr("Filtres (%d)", extraCount)
        add(filtersLabel, extraCount > 0, Icon.Kind.SLIDERS) {
            showFiltersModal()
        }
        add(tr("Ma langue"), filterLangOnly) {
            filterLangOnly = !filterLangOnly
            renderSearchChips()
            runSearch(reset = true)
        }
        val modified = filterSort != CookidooSort.RELEVANCE ||
            filterCategories.isNotEmpty() ||
            timeActive ||
            filterPortions != null ||
            extraCount > 0 ||
            !filterLangOnly
        if (modified) {
            add(tr("Réinitialiser"), false, Icon.Kind.CLOSE) {
                filterSort = CookidooSort.RELEVANCE
                filterCategories.clear()
                filterDifficulty = null
                filterMaxTotal = null
                filterMaxPrep = null
                filterPortions = null
                filterRatings.clear()
                filterIngredients.clear()
                filterExcludeIngredients.clear()
                filterTags.clear()
                filterLangOnly = true
                renderSearchChips()
                runSearch(reset = true)
            }
        }
    }

    // ------------------------------------------------------------------ Modals

    private fun modalCard(title: String): LinearLayout {
        val card = Ui.vertical(c)
        card.background = Ui.round(Ui.SURFACE, 26f)
        card.setPadding(Ui.u(24), Ui.u(20), Ui.u(24), Ui.u(18))
        val head = Ui.horizontal(c)
        head.addView(Ui.title(c, title, 24f), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
        val close = FrameLayout(c)
        close.background = Ui.pressable(Ui.round(Ui.SURFACE2, 20f), 20f)
        close.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2).apply { strokeWidth = 2.2f }, Ui.flp(Ui.u(18), Ui.u(18), Gravity.CENTER))
        close.isClickable = true
        close.contentDescription = tr("Fermer")
        close.tap { a.closeOverlay() }
        head.addView(close, LinearLayout.LayoutParams(Ui.u(40), Ui.u(40)))
        card.addView(head, Ui.lp(Ui.MATCH, Ui.WRAP, b = 12))
        return card
    }

    private fun modalActions(card: LinearLayout, onReset: () -> Unit, onApply: () -> Unit) {
        card.addView(Ui.divider(c), Ui.lp(Ui.MATCH, maxOf(1, Ui.u(1)), t = 12, b = 12))
        val row = Ui.horizontal(c)
        row.addView(Ui.button(c, tr("Réinitialiser"), Ui.Style.GHOST, height = 50, textSize = 15.5f) { onReset() })
        row.addView(Ui.spacer(c, weight = 1f))
        row.addView(Ui.button(c, tr("Appliquer"), Ui.Style.PRIMARY, Icon.Kind.CHECK, height = 50, textSize = 16f) {
            a.closeOverlay()
            onApply()
        })
        card.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP))
    }

    private fun showSortModal(options: List<CookidooSort>, selected: CookidooSort, onPick: (CookidooSort) -> Unit) {
        val card = modalCard(tr("Trier par"))
        for (opt in options) {
            val active = opt == selected
            val row = Ui.horizontal(c)
            row.setPadding(Ui.u(16), Ui.u(13), Ui.u(16), Ui.u(13))
            row.background = Ui.pressable(if (active) Ui.round(Ui.ACCENT_SOFT, 16f) else Ui.round(Ui.SURFACE2, 16f), 16f)
            row.addView(Ui.text(c, tr(opt.labelKey), 17f, if (active) Ui.ACCENT else Ui.TEXT, if (active) Ui.MEDIUM else Ui.REGULAR),
                LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            if (active) row.addView(Icon(c, Icon.Kind.CHECK, Ui.ACCENT).apply { strokeWidth = 2.4f }, LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)))
            row.isClickable = true
            row.tap {
                a.closeOverlay()
                onPick(opt)
            }
            card.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))
        }
        a.showOverlay(card, width = 520)
    }

    private fun showCategoriesModal() {
        val temp = LinkedHashSet(filterCategories)
        val card = modalCard(tr("Catégorie"))
        val list = Ui.vertical(c)
        val checkIcons = HashMap<String, Icon>()
        val rowBgs = HashMap<String, LinearLayout>()

        fun paintRow(id: String) {
            val on = id in temp
            rowBgs[id]?.background = Ui.pressable(if (on) Ui.round(Ui.ACCENT_SOFT, 14f) else Ui.round(Ui.SURFACE2, 14f), 14f)
            checkIcons[id]?.apply {
                set(if (on) Icon.Kind.CHECK else Icon.Kind.PLUS)
                color = if (on) Ui.ACCENT else Ui.TEXT3
                alpha = if (on) 1f else 0.45f
            }
        }

        for (cat in CookidooCategory.values()) {
            val row = Ui.horizontal(c)
            row.setPadding(Ui.u(14), Ui.u(11), Ui.u(14), Ui.u(11))
            val icon = Icon(c, Icon.Kind.CHECK, Ui.ACCENT).apply { strokeWidth = 2.3f }
            row.addView(icon, LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)).apply { rightMargin = Ui.u(12) })
            row.addView(Ui.text(c, tr(cat.labelKey), 16.5f, Ui.TEXT), LinearLayout.LayoutParams(0, Ui.WRAP, 1f))
            row.isClickable = true
            row.tap {
                if (!temp.add(cat.id)) temp.remove(cat.id)
                paintRow(cat.id)
            }
            rowBgs[cat.id] = row
            checkIcons[cat.id] = icon
            paintRow(cat.id)
            list.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, b = 6))
        }
        val scroll = ScrollView(c).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(list)
        }
        card.addView(scroll, Ui.lp(Ui.MATCH, Ui.u(360)))
        modalActions(
            card,
            onReset = {
                temp.clear()
                for (cat in CookidooCategory.values()) paintRow(cat.id)
            },
            onApply = {
                filterCategories.clear()
                filterCategories.addAll(temp)
                renderSearchChips()
                runSearch(reset = true)
            },
        )
        a.showOverlay(card, width = 620)
    }

    private fun showTimeModal() {
        var tempPrep = filterMaxPrep
        var tempTotal = filterMaxTotal
        val card = modalCard(tr("Temps"))
        val prepRow = Ui.horizontal(c)
        val totalRow = Ui.horizontal(c)
        val options = listOf(15, 30, 45)

        fun renderRows() {
            prepRow.removeAllViews()
            for (m in options) {
                val chip = Ui.toggleChip(c, "≤ $m min", tempPrep == m, Icon.Kind.TIMER) {
                    tempPrep = if (tempPrep == m) null else m
                    renderRows()
                }
                prepRow.addView(chip, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = if (m != 45) Ui.u(8) else 0 })
            }
            totalRow.removeAllViews()
            for (m in options) {
                val chip = Ui.toggleChip(c, "≤ $m min", tempTotal == m, Icon.Kind.CLOCK) {
                    tempTotal = if (tempTotal == m) null else m
                    renderRows()
                }
                totalRow.addView(chip, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = if (m != 45) Ui.u(8) else 0 })
            }
        }
        renderRows()

        card.addView(Ui.text(c, tr("Temps de préparation"), 16f, Ui.TEXT2, Ui.MEDIUM), Ui.lp(t = 4, b = 8))
        card.addView(prepRow, Ui.lp(Ui.MATCH, Ui.WRAP, b = 16))
        card.addView(Ui.text(c, tr("Temps total"), 16f, Ui.TEXT2, Ui.MEDIUM), Ui.lp(t = 4, b = 8))
        card.addView(totalRow, Ui.lp(Ui.MATCH, Ui.WRAP, b = 6))

        modalActions(
            card,
            onReset = {
                tempPrep = null
                tempTotal = null
                renderRows()
            },
            onApply = {
                filterMaxPrep = tempPrep
                filterMaxTotal = tempTotal
                renderSearchChips()
                runSearch(reset = true)
            },
        )
        a.showOverlay(card, width = 540)
    }

    private fun showPortionsModal() {
        var tempPortions = filterPortions
        val card = modalCard(tr("Portions"))
        val row = Ui.horizontal(c)
        val options = listOf(1, 2, 4, 6, 8)

        fun renderRow() {
            row.removeAllViews()
            for ((i, p) in options.withIndex()) {
                val label = if (p == 8) "8+" else p.toString()
                val chip = Ui.toggleChip(c, label, tempPortions == p) {
                    tempPortions = if (tempPortions == p) null else p
                    renderRow()
                }
                row.addView(chip, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { if (i < options.size - 1) rightMargin = Ui.u(8) })
            }
        }
        renderRow()
        card.addView(row, Ui.lp(Ui.MATCH, Ui.WRAP, t = 6, b = 8))

        modalActions(
            card,
            onReset = {
                tempPortions = null
                renderRow()
            },
            onApply = {
                filterPortions = tempPortions
                renderSearchChips()
                runSearch(reset = true)
            },
        )
        a.showOverlay(card, width = 520)
    }

    private fun showFiltersModal() {
        val tempInc = ArrayList(filterIngredients)
        val tempExc = ArrayList(filterExcludeIngredients)
        val tempTags = ArrayList(filterTags)
        val tempRatings = LinkedHashSet(filterRatings)
        var tempDiff = filterDifficulty
        var tempLang = filterLangOnly

        val card = modalCard(tr("Filtres"))
        val body = Ui.vertical(c)

        fun buildTokenSection(
            label: String,
            hint: String,
            items: MutableList<String>,
            withSuggestions: Boolean,
        ): Pair<View, () -> Unit> {
            val sec = Ui.vertical(c)
            sec.addView(Ui.text(c, label, 15.5f, Ui.TEXT2, Ui.MEDIUM), Ui.lp(b = 6))
            val selectedScroll = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
            val selectedRow = Ui.horizontal(c)
            selectedScroll.addView(selectedRow)
            sec.addView(selectedScroll, Ui.lp(Ui.MATCH, Ui.WRAP, b = 6))

            val inputRow = Ui.horizontal(c)
            val input = EditText(c).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(16f))
                setTextColor(Ui.TEXT)
                setHintTextColor(Ui.TEXT3)
                this.hint = hint
                background = Ui.round(Ui.SURFACE2, 16f)
                setPadding(Ui.u(14), Ui.u(9), Ui.u(14), Ui.u(9))
                setSingleLine()
                imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            }
            val suggestScroll = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
            val suggestRow = Ui.horizontal(c)
            suggestScroll.addView(suggestRow)

            fun renderSelected() {
                selectedRow.removeAllViews()
                selectedScroll.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
                for (tok in items) {
                    val chip = Ui.toggleChip(c, tok, true, Icon.Kind.CLOSE) {
                        items.remove(tok)
                        renderSelected()
                    }
                    selectedRow.addView(chip, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
                }
            }

            fun addToken(raw: String) {
                val t = raw.trim()
                if (t.isEmpty()) return
                if (items.none { it.equals(t, ignoreCase = true) }) items.add(t)
                input.setText("")
                suggestRow.removeAllViews()
                suggestScroll.visibility = View.GONE
                renderSelected()
            }

            input.setOnEditorActionListener { _, _, _ -> addToken(input.text.toString()); true }
            inputRow.addView(input, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(8) })
            inputRow.addView(Ui.button(c, tr("Ajouter"), Ui.Style.SECONDARY, Icon.Kind.PLUS, height = 44, textSize = 14.5f) {
                addToken(input.text.toString())
            })
            sec.addView(inputRow, Ui.lp(Ui.MATCH, Ui.WRAP, b = 4))
            sec.addView(suggestScroll.apply { visibility = View.GONE }, Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))

            if (withSuggestions) {
                var suggestGen = 0
                val fetchRunnable = Runnable {
                    val q = input.text.toString().trim()
                    if (q.length < 2) {
                        suggestRow.removeAllViews()
                        suggestScroll.visibility = View.GONE
                        return@Runnable
                    }
                    val gen = ++suggestGen
                    Thread {
                        val suggestions = sync.suggestIngredients(q, limit = 8)
                        view.post {
                            if (gen != suggestGen || input.text.toString().trim() != q) return@post
                            suggestRow.removeAllViews()
                            suggestScroll.visibility = if (suggestions.isEmpty()) View.GONE else View.VISIBLE
                            for (s in suggestions) {
                                val chip = Ui.toggleChip(c, s, false) { addToken(s) }
                                suggestRow.addView(chip, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
                            }
                        }
                    }.start()
                }
                input.addTextChangedListener(object : TextWatcher {
                    override fun beforeTextChanged(s: CharSequence?, st: Int, c1: Int, a1: Int) {}
                    override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c1: Int) {}
                    override fun afterTextChanged(s: Editable?) {
                        input.removeCallbacks(fetchRunnable)
                        input.postDelayed(fetchRunnable, 300)
                    }
                })
            }

            renderSelected()
            return sec to { renderSelected() }
        }

        val (incView, refreshInc) = buildTokenSection(tr("Ingrédients"), tr("Ajouter un ingrédient…"), tempInc, withSuggestions = true)
        val (excView, refreshExc) = buildTokenSection(tr("Ingrédients exclus"), tr("Exclure un ingrédient…"), tempExc, withSuggestions = true)
        val (tagView, refreshTag) = buildTokenSection(tr("Tags"), tr("Ajouter un tag…"), tempTags, withSuggestions = false)
        body.addView(incView)
        body.addView(excView)
        body.addView(tagView)

        // Ratings (5..1 multi-select)
        body.addView(Ui.text(c, tr("Note"), 15.5f, Ui.TEXT2, Ui.MEDIUM), Ui.lp(t = 4, b = 6))
        val ratingRow = Ui.horizontal(c)
        fun renderRatings() {
            ratingRow.removeAllViews()
            for (stars in 5 downTo 1) {
                val label = "★".repeat(stars) + "☆".repeat(5 - stars)
                val chip = Ui.toggleChip(c, label, stars in tempRatings) {
                    if (!tempRatings.add(stars)) tempRatings.remove(stars)
                    renderRatings()
                }
                ratingRow.addView(chip, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
            }
        }
        renderRatings()
        val ratingScroll = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER; addView(ratingRow) }
        body.addView(ratingScroll, Ui.lp(Ui.MATCH, Ui.WRAP, b = 12))

        // Difficulty
        body.addView(Ui.text(c, tr("Difficulté"), 15.5f, Ui.TEXT2, Ui.MEDIUM), Ui.lp(t = 2, b = 6))
        val diffRow = Ui.horizontal(c)
        fun renderDiff() {
            diffRow.removeAllViews()
            val diffs = listOf("easy" to tr("Facile"), "medium" to tr("Moyen"), "advanced" to tr("Difficile"))
            for ((code, lbl) in diffs) {
                diffRow.addView(Ui.toggleChip(c, lbl, tempDiff == code) {
                    tempDiff = if (tempDiff == code) null else code
                    renderDiff()
                }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
            }
        }
        renderDiff()
        body.addView(diffRow, Ui.lp(Ui.MATCH, Ui.WRAP, b = 12))

        // Language
        body.addView(Ui.text(c, tr("Langue"), 15.5f, Ui.TEXT2, Ui.MEDIUM), Ui.lp(t = 2, b = 6))
        val langBox = Ui.horizontal(c)
        fun renderLang() {
            langBox.removeAllViews()
            langBox.addView(Ui.toggleChip(c, tr("Ma langue"), tempLang) {
                tempLang = !tempLang
                renderLang()
            })
        }
        renderLang()
        body.addView(langBox, Ui.lp(Ui.MATCH, Ui.WRAP, b = 6))

        val scroll = ScrollView(c).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(body)
        }
        card.addView(scroll, Ui.lp(Ui.MATCH, Ui.u(360)))

        modalActions(
            card,
            onReset = {
                tempInc.clear()
                tempExc.clear()
                tempTags.clear()
                tempRatings.clear()
                tempDiff = null
                tempLang = true
                refreshInc()
                refreshExc()
                refreshTag()
                renderRatings()
                renderDiff()
                renderLang()
            },
            onApply = {
                filterIngredients.clear(); filterIngredients.addAll(tempInc)
                filterExcludeIngredients.clear(); filterExcludeIngredients.addAll(tempExc)
                filterTags.clear(); filterTags.addAll(tempTags)
                filterRatings.clear(); filterRatings.addAll(tempRatings)
                filterDifficulty = tempDiff
                filterLangOnly = tempLang
                renderSearchChips()
                runSearch(reset = true)
            },
        )
        a.showOverlay(card, width = 680)
    }

    private fun runSearch(reset: Boolean) {
        if (reset) {
            a.hideKeyboard()
            searchGen++
            searchLoading = true
            searchNextPage = 0
            searchStatus.text = tr("Recherche des recettes…")
        } else {
            if (searchLoading || !searchHasMore) return
            searchLoading = true
            searchStatus.text = tr("Chargement de la suite…")
        }
        val gen = searchGen
        val targetPage = searchNextPage
        val filter = CookidooSearchFilter(
            query = searchInput.text.toString().trim(),
            sortBy = filterSort,
            categories = LinkedHashSet(filterCategories),
            difficulty = filterDifficulty,
            maxTotalMinutes = filterMaxTotal,
            maxPrepMinutes = filterMaxPrep,
            portions = filterPortions,
            ratings = LinkedHashSet(filterRatings),
            ingredients = ArrayList(filterIngredients),
            excludeIngredients = ArrayList(filterExcludeIngredients),
            tags = ArrayList(filterTags),
            languageOnly = filterLangOnly,
            page = targetPage,
            pageSize = PAGE_SIZE,
        )
        Thread {
            try {
                existingIds = a.app.recipes.ids()
                val res = sync.search(filter)
                view.post {
                    if (gen != searchGen) return@post
                    searchLoading = false
                    searchLoadedOnce = true
                    if (reset) {
                        searchHits = res.hits.distinctBy { it.id }
                        searchTotal = res.total
                        searchHasMore = res.hasMore
                        searchGrid.setSelection(0)
                    } else {
                        val merged = mergeHits(searchHits, res.hits)
                        val added = merged.size - searchHits.size
                        searchHits = merged
                        if (res.total > searchTotal) searchTotal = res.total
                        searchHasMore = res.hasMore && added > 0
                    }
                    searchNextPage = targetPage + 1
                    searchAdapter.notifyDataSetChanged()
                    updateHitsStatus(searchStatus, searchHits.size, searchTotal)
                }
            } catch (e: Exception) {
                view.post {
                    if (gen != searchGen) return@post
                    searchLoading = false
                    searchStatus.text = e.message ?: tr("Erreur Cookidoo")
                    a.toast(searchStatus.text.toString(), Ui.WARN)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ Tab 2: Collections (public catalog + personal)

    private fun buildCollectionsTab(): FrameLayout {
        val host = FrameLayout(c)

        // List view
        colListView = Ui.vertical(c)
        val top = Ui.horizontal(c)
        val scroller = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        colChips = Ui.horizontal(c)
        colChips.setPadding(0, Ui.u(2), 0, Ui.u(2))
        scroller.addView(colChips)
        top.addView(scroller, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(10) })
        top.addView(Ui.button(c, tr("Synchroniser"), Ui.Style.PRIMARY, Icon.Kind.SYNC, height = 44, textSize = 14.5f) {
            syncAllAccount()
        })
        colListView.addView(top, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        // Search bar for public catalog collections
        colSearchBar = Ui.horizontal(c)
        val field = Ui.horizontal(c)
        field.setPadding(Ui.u(18), 0, Ui.u(6), 0)
        field.background = Ui.round(Ui.SURFACE, 25f)
        Ui.lift(field, 2f)
        field.addView(Icon(c, Icon.Kind.SEARCH, Ui.TEXT2).apply { strokeWidth = 2.1f }, LinearLayout.LayoutParams(Ui.u(20), Ui.u(20)).apply { rightMargin = Ui.u(10) })
        colSearchInput = EditText(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(16.5f))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            hint = tr("Rechercher une collection…")
            background = null
            setPadding(0, 0, 0, 0)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, _, _ -> loadCatalogCollections(reset = true); true }
        }
        field.addView(colSearchInput, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        val clear = FrameLayout(c)
        clear.background = Ui.pressable(Ui.round(Ui.SURFACE2, 18f), 18f)
        clear.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2).apply { strokeWidth = 2.3f }, Ui.flp(Ui.u(15), Ui.u(15), Gravity.CENTER))
        clear.isClickable = true
        clear.contentDescription = tr("Effacer")
        clear.tap { colSearchInput.setText(""); loadCatalogCollections(reset = true) }
        field.addView(clear, LinearLayout.LayoutParams(Ui.u(36), Ui.u(36)))
        colSearchBar.addView(field, LinearLayout.LayoutParams(0, Ui.u(48), 1f).apply { rightMargin = Ui.u(10) })
        colSearchBar.addView(Ui.button(c, tr("Rechercher"), Ui.Style.SECONDARY, Icon.Kind.SEARCH, height = 48, textSize = 15f) {
            loadCatalogCollections(reset = true)
        })
        colListView.addView(colSearchBar, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        colStatus = Ui.text(c, "", 15f, Ui.TEXT2)
        colListView.addView(colStatus, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        colGrid = GridView(c).apply {
            numColumns = 3
            horizontalSpacing = Ui.u(14)
            verticalSpacing = Ui.u(14)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = ColorDrawable(0)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(Ui.u(2), Ui.u(2), Ui.u(2), Ui.u(12))
            clipToPadding = false
            adapter = colListAdapter
            setOnItemClickListener { _, _, pos, _ ->
                val item = colItems.getOrNull(pos) ?: return@setOnItemClickListener
                when (item) {
                    is ColEntry.Col -> openCollectionDetail(item.collection)
                    is ColEntry.Created -> openOrImportCreated(item.result)
                }
            }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
                override fun onScroll(view: AbsListView?, firstVisible: Int, visibleCount: Int, totalCount: Int) {
                    if (colFilter == COL_CATALOG && totalCount > 0 && visibleCount > 0 && firstVisible + visibleCount >= totalCount - 3) {
                        if (catalogHasMore && !catalogLoading) loadCatalogCollections(reset = false)
                    }
                }
            })
        }
        colListView.addView(colGrid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        host.addView(colListView, Ui.flp())

        // Collection detail view
        colDetailView = Ui.vertical(c).apply { visibility = View.GONE }
        val bar = Ui.horizontal(c)
        bar.addView(Ui.button(c, tr("Collections"), Ui.Style.SECONDARY, Icon.Kind.BACK, height = 46, textSize = 15f) {
            closeCollectionDetail()
        }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 14))
        val titleCol = Ui.vertical(c)
        colDetailTitle = Ui.ellipsize(Ui.title(c, "", 23f), 1)
        colDetailCount = Ui.text(c, "", 14f, Ui.TEXT2)
        titleCol.addView(colDetailTitle)
        titleCol.addView(colDetailCount, Ui.lp(t = 2))
        bar.addView(titleCol, LinearLayout.LayoutParams(0, Ui.WRAP, 1f).apply { rightMargin = Ui.u(12) })
        colDetailImportBtn = Ui.button(c, tr("Importer la collection"), Ui.Style.PRIMARY, Icon.Kind.SYNC, height = 46, textSize = 15f) {
            val col = openCollection ?: return@button
            batchImportHits(col.recipes, colDetailImportBtn, colDetailStatus)
        }
        bar.addView(colDetailImportBtn, Ui.lp(Ui.WRAP, Ui.WRAP))
        colDetailView.addView(bar, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        colDetailStatus = Ui.text(c, "", 14.5f, Ui.TEXT2)
        colDetailView.addView(colDetailStatus, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        colDetailGrid = makeHitGrid(colDetailAdapter, { openCollection?.recipes.orEmpty() }) {}
        colDetailView.addView(colDetailGrid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        host.addView(colDetailView, Ui.flp())

        renderColChips()
        return host
    }

    private fun renderColChips() {
        colChips.removeAllViews()
        fun add(label: String, mode: Int) {
            colChips.addView(Ui.toggleChip(c, label, colFilter == mode) {
                colFilter = mode
                renderColChips()
                colSearchBar.visibility = if (colFilter == COL_CATALOG) View.VISIBLE else View.GONE
                if (colFilter == COL_CATALOG) {
                    if (!catalogLoadedOnce && !catalogLoading) loadCatalogCollections(reset = true)
                    else rebuildColItems()
                } else {
                    if (!colPersonalLoadedOnce && !colPersonalLoading) loadPersonalCollections()
                    else rebuildColItems()
                }
            }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        }
        add(tr("Catalogue"), COL_CATALOG)
        add(tr("Collections enregistrées"), COL_MANAGED)
        add(tr("Mes listes"), COL_CUSTOM)
        add(tr("Recettes créées"), COL_CREATED)
        if (colFilter == COL_CATALOG) {
            val sortLabel = if (catalogSort == CookidooSort.RELEVANCE) tr("Trier") else tr(catalogSort.labelKey)
            colChips.addView(Ui.toggleChip(c, sortLabel, catalogSort != CookidooSort.RELEVANCE, Icon.Kind.SLIDERS) {
                showSortModal(listOf(CookidooSort.RELEVANCE, CookidooSort.NEWEST, CookidooSort.TITLE), catalogSort) { picked ->
                    catalogSort = picked
                    renderColChips()
                    loadCatalogCollections(reset = true)
                }
            }, Ui.lp(Ui.WRAP, Ui.WRAP, l = 4, r = 8))
            colChips.addView(Ui.toggleChip(c, tr("Ma langue"), catalogLangOnly) {
                catalogLangOnly = !catalogLangOnly
                renderColChips()
                loadCatalogCollections(reset = true)
            }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        }
    }

    private fun rebuildColItems() {
        val out = ArrayList<ColEntry>()
        when (colFilter) {
            COL_CATALOG -> for (col in catalogCols) out += ColEntry.Col(col)
            COL_MANAGED -> for (col in managedCols) out += ColEntry.Col(col)
            COL_CUSTOM -> for (col in customCols) out += ColEntry.Col(col)
            COL_CREATED -> for (res in createdRecipes) out += ColEntry.Created(res)
        }
        colItems = out
        colListAdapter.notifyDataSetChanged()
        val isLoading = if (colFilter == COL_CATALOG) catalogLoading else colPersonalLoading
        if (!isLoading) {
            colStatus.text = if (colItems.isEmpty()) tr("Aucune collection trouvée.") else tr("%d éléments", colItems.size)
        }
    }

    private fun loadCatalogCollections(reset: Boolean) {
        if (reset) {
            a.hideKeyboard()
            catalogGen++
            catalogLoading = true
            catalogNextPage = 0
            colStatus.text = tr("Chargement des collections…")
        } else {
            if (catalogLoading || !catalogHasMore) return
            catalogLoading = true
            colStatus.text = tr("Chargement de la suite…")
        }
        val gen = catalogGen
        val query = colSearchInput.text.toString().trim()
        val langOnly = catalogLangOnly
        val sortBy = catalogSort
        val targetPage = catalogNextPage
        Thread {
            try {
                val res = sync.searchCollections(query = query, languageOnly = langOnly, sortBy = sortBy, page = targetPage, limit = PAGE_SIZE)
                view.post {
                    if (gen != catalogGen) return@post
                    catalogLoading = false
                    catalogLoadedOnce = true
                    if (reset) {
                        catalogCols = res.collections.distinctBy { it.id }
                        catalogHasMore = res.hasMore
                        colGrid.setSelection(0)
                    } else {
                        val map = LinkedHashMap<String, CookidooCollection>(catalogCols.size + res.collections.size)
                        for (col in catalogCols) map[col.id] = col
                        for (col in res.collections) map.putIfAbsent(col.id, col)
                        val added = map.size - catalogCols.size
                        catalogCols = map.values.toList()
                        catalogHasMore = res.hasMore && added > 0
                    }
                    catalogNextPage = targetPage + 1
                    if (colFilter == COL_CATALOG) rebuildColItems()
                }
            } catch (e: Exception) {
                view.post {
                    if (gen != catalogGen) return@post
                    catalogLoading = false
                    colStatus.text = e.message ?: tr("Erreur Cookidoo")
                    a.toast(colStatus.text.toString(), Ui.WARN)
                }
            }
        }.start()
    }

    private fun loadPersonalCollections() {
        if (colPersonalLoading) return
        colPersonalLoading = true
        colStatus.text = tr("Chargement des collections…")
        Thread {
            try {
                existingIds = a.app.recipes.ids()
                val bundle = sync.loadCollections()
                view.post {
                    colPersonalLoading = false
                    colPersonalLoadedOnce = true
                    managedCols = bundle.managed
                    customCols = bundle.custom
                    createdRecipes = bundle.created
                    if (colFilter != COL_CATALOG) rebuildColItems()
                    openCollection?.let { cur ->
                        val updated = (managedCols + customCols).firstOrNull { it.id == cur.id }
                        if (updated != null && updated.recipes.isNotEmpty()) openCollectionDetail(updated)
                    }
                }
            } catch (e: Exception) {
                view.post {
                    colPersonalLoading = false
                    colStatus.text = e.message ?: tr("Erreur Cookidoo")
                    a.toast(colStatus.text.toString(), Ui.WARN)
                }
            }
        }.start()
    }

    private fun syncAllAccount() {
        if (importBusy) return
        importBusy = true
        colStatus.text = tr("Synchronisation Cookidoo…")
        Thread {
            val r = sync.syncAccount { msg -> view.post { colStatus.text = msg } }
            view.post {
                importBusy = false
                existingIds = a.app.recipes.ids()
                refreshAdapters()
                updateCollectionImportButton()
                a.toast(r.message, if (r.ok) Ui.OK else Ui.WARN)
                colStatus.text = r.message
            }
        }.start()
    }

    private fun openCollectionDetail(col: CookidooCollection) {
        colDetailGen++
        val gen = colDetailGen
        openCollection = col
        colDetailTitle.text = col.title.ifBlank { tr("Collection") }
        colDetailStatus.text = col.description
        colDetailStatus.visibility = if (col.description.isNotBlank()) View.VISIBLE else View.GONE
        colListView.visibility = View.GONE
        colDetailView.visibility = View.VISIBLE
        colDetailAdapter.notifyDataSetChanged()
        colDetailGrid.setSelection(0)

        if (col.recipes.isEmpty() && !col.isCustom) {
            colDetailCount.text = tr("Chargement des recettes…")
            colDetailImportBtn.visibility = View.GONE
            Thread {
                try {
                    val loaded = sync.loadCollectionDetails(col.id)
                    view.post {
                        if (gen != colDetailGen) return@post
                        openCollection = loaded
                        colDetailTitle.text = loaded.title.ifBlank { col.title.ifBlank { tr("Collection") } }
                        colDetailCount.text = tr("%d recettes", loaded.recipes.size)
                        if (loaded.description.isNotBlank()) {
                            colDetailStatus.text = loaded.description
                            colDetailStatus.visibility = View.VISIBLE
                        }
                        colDetailAdapter.notifyDataSetChanged()
                        updateCollectionImportButton()
                    }
                } catch (e: Exception) {
                    view.post {
                        if (gen != colDetailGen) return@post
                        val msg = e.message ?: tr("Erreur Cookidoo")
                        colDetailCount.text = msg
                        a.toast(msg, Ui.WARN)
                    }
                }
            }.start()
        } else {
            colDetailCount.text = tr("%d recettes", col.recipes.size)
            updateCollectionImportButton()
        }
    }

    private fun closeCollectionDetail() {
        colDetailGen++
        openCollection = null
        colDetailView.visibility = View.GONE
        colListView.visibility = View.VISIBLE
        colListAdapter.notifyDataSetChanged()
    }

    private fun updateCollectionImportButton() {
        val col = openCollection ?: return
        val unimported = col.recipes.count { (Cookidoo.ID_PREFIX + it.id) !in existingIds }
        colDetailImportBtn.visibility = if (col.recipes.isNotEmpty() && unimported > 0) View.VISIBLE else View.GONE
        Ui.buttonText(colDetailImportBtn)?.text = tr("Importer la collection")
    }

    // ------------------------------------------------------------------ Shared helpers

    private fun makeHitGrid(
        hitAdapter: HitAdapter,
        hitsProvider: () -> List<CookidooHit>,
        onNearEnd: () -> Unit,
    ): GridView = GridView(c).apply {
        numColumns = 4
        horizontalSpacing = Ui.u(14)
        verticalSpacing = Ui.u(14)
        stretchMode = GridView.STRETCH_COLUMN_WIDTH
        selector = ColorDrawable(0)
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        setPadding(Ui.u(2), Ui.u(2), Ui.u(2), Ui.u(12))
        clipToPadding = false
        adapter = hitAdapter
        setOnItemClickListener { _, _, pos, _ ->
            val hit = hitsProvider().getOrNull(pos) ?: return@setOnItemClickListener
            openOrImport(hit)
        }
        setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView?, scrollState: Int) {}
            override fun onScroll(view: AbsListView?, firstVisible: Int, visibleCount: Int, totalCount: Int) {
                if (totalCount > 0 && visibleCount > 0 && firstVisible + visibleCount >= totalCount - 4) {
                    onNearEnd()
                }
            }
        })
    }

    private fun updateHitsStatus(tv: TextView, shown: Int, total: Int) {
        tv.text = when {
            shown == 0 -> tr("Aucune recette trouvée.")
            total > shown -> tr("%d affichées sur %s", shown, String.format(I18n.locale, "%,d", total))
            else -> tr("%d recettes affichées", shown)
        }
    }

    private fun refreshAdapters() {
        recAdapter.notifyDataSetChanged()
        planAdapter.notifyDataSetChanged()
        searchAdapter.notifyDataSetChanged()
        colListAdapter.notifyDataSetChanged()
        colDetailAdapter.notifyDataSetChanged()
    }

    private fun mergeHits(existing: List<CookidooHit>, incoming: List<CookidooHit>): List<CookidooHit> {
        val map = LinkedHashMap<String, CookidooHit>(existing.size + incoming.size)
        for (h in existing) map[h.id] = h
        for (h in incoming) map.putIfAbsent(h.id, h)
        return map.values.toList()
    }

    private fun openOrImport(hit: CookidooHit) {
        if (importBusy) return
        val localId = Cookidoo.ID_PREFIX + hit.id
        val existing = a.app.recipes.get(localId)
        if (existing != null) {
            a.push(RecipeScreen(a, existing))
            return
        }
        importBusy = true
        a.toast(tr("Import de « %s »…", hit.title))
        Thread {
            try {
                val recipe = sync.importRecipe(hit.id, isCustom = false)
                view.post {
                    importBusy = false
                    existingIds = existingIds + recipe.id
                    refreshAdapters()
                    updateCollectionImportButton()
                    a.push(RecipeScreen(a, recipe))
                }
            } catch (e: Exception) {
                view.post {
                    importBusy = false
                    a.toast(e.message ?: tr("Erreur Cookidoo"), Ui.WARN)
                }
            }
        }.start()
    }

    private fun openOrImportCreated(res: Cookidoo.ApiRecipeResult) {
        if (importBusy) return
        val existing = a.app.recipes.get(res.recipe.id)
        if (existing != null) {
            a.push(RecipeScreen(a, existing))
            return
        }
        importBusy = true
        a.toast(tr("Import de « %s »…", res.recipe.title))
        Thread {
            try {
                val recipe = sync.importCreatedRecipe(res)
                view.post {
                    importBusy = false
                    existingIds = existingIds + recipe.id
                    refreshAdapters()
                    updateCollectionImportButton()
                    a.push(RecipeScreen(a, recipe))
                }
            } catch (e: Exception) {
                view.post {
                    importBusy = false
                    a.toast(e.message ?: tr("Erreur Cookidoo"), Ui.WARN)
                }
            }
        }.start()
    }

    private fun batchImportHits(list: List<CookidooHit>, button: View, statusView: TextView) {
        if (importBusy) return
        val ids = list.map { it.id }.distinct().filter { (Cookidoo.ID_PREFIX + it) !in existingIds }
        if (ids.isEmpty()) {
            a.toast(tr("Toutes ces recettes sont déjà importées"), Ui.OK)
            return
        }
        importBusy = true
        Ui.setButtonEnabled(button, false)
        statusView.visibility = View.VISIBLE
        statusView.text = tr("Import en cours… %d / %d", 0, ids.size)
        Thread {
            try {
                val (imported, failed) = sync.importBatch(ids) { done, total, _ ->
                    view.post {
                        statusView.text = tr("Import en cours… %d / %d", done, total)
                    }
                }
                view.post {
                    importBusy = false
                    Ui.setButtonEnabled(button, true)
                    existingIds = a.app.recipes.ids()
                    refreshAdapters()
                    updateCollectionImportButton()
                    val msg = if (failed > 0) tr("%d importées (%d en échec)", imported, failed)
                    else tr("%d nouvelles recettes Cookidoo importées", imported)
                    statusView.text = msg
                    a.toast(msg, if (failed == 0) Ui.OK else Ui.WARN)
                }
            } catch (e: Exception) {
                view.post {
                    importBusy = false
                    Ui.setButtonEnabled(button, true)
                    existingIds = a.app.recipes.ids()
                    refreshAdapters()
                    updateCollectionImportButton()
                    val msg = e.message ?: tr("Erreur Cookidoo")
                    statusView.text = msg
                    a.toast(msg, Ui.WARN)
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------ Adapters & cards

    private sealed class ColEntry {
        class Col(val collection: CookidooCollection) : ColEntry()
        class Created(val result: Cookidoo.ApiRecipeResult) : ColEntry()
    }

    private inner class HitAdapter(private val provider: () -> List<CookidooHit>) : BaseAdapter() {
        override fun getCount() = provider().size
        override fun getItem(pos: Int) = provider()[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val h = provider()[pos]
            val card = (convertView as? HitCard) ?: HitCard(compact = false)
            card.bind(h, (Cookidoo.ID_PREFIX + h.id) in existingIds)
            return card
        }
    }

    private inner class CollectionsAdapter : BaseAdapter() {
        override fun getCount() = colItems.size
        override fun getItem(pos: Int) = colItems[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val card = (convertView as? CollectionCard) ?: CollectionCard()
            when (val entry = colItems[pos]) {
                is ColEntry.Col -> card.bindCollection(entry.collection)
                is ColEntry.Created -> card.bindCreated(entry.result, entry.result.recipe.id in existingIds)
            }
            return card
        }
    }

    private inner class HitCard(compact: Boolean) : LinearLayout(c) {
        private val imgH = if (compact) 98 else 132
        private val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val placeholder = FrameLayout(c)
        private val placeholderText = Ui.title(c, "", if (compact) 22f else 28f, Ui.placeholderInk)
        private val badge = Ui.chip(c, tr("Importée"), Icon.Kind.CHECK, Ui.OK, Ui.SURFACE, size = 11.5f)
        private val title = Ui.ellipsize(Ui.text(c, "", if (compact) 14f else 15.5f, Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.08f) }, 2)
        private val meta = Ui.ellipsize(Ui.text(c, "", if (compact) 12f else 13f, Ui.TEXT2))
        private var boundUrl = ""

        init {
            orientation = VERTICAL
            background = Ui.round(Ui.SURFACE, 18f)
            clipToOutline = true
            Ui.lift(this, 2f)
            val top = FrameLayout(c)
            placeholder.addView(placeholderText, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
            top.addView(placeholder, Ui.flp(Ui.MATCH, Ui.u(imgH)))
            top.addView(img, Ui.flp(Ui.MATCH, Ui.u(imgH)))
            top.addView(badge, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.END).apply {
                val m = Ui.u(7)
                setMargins(m, m, m, m)
            })
            addView(top, Ui.lp(Ui.MATCH, Ui.u(imgH)))
            val body = Ui.vertical(c)
            body.setPadding(Ui.u(10), Ui.u(8), Ui.u(10), Ui.u(10))
            body.addView(title, Ui.lp(Ui.MATCH, Ui.u(if (compact) 34 else 38)))
            body.addView(meta, Ui.lp(Ui.MATCH, Ui.WRAP, t = 3))
            addView(body)
        }

        fun bind(h: CookidooHit, imported: Boolean) {
            title.text = h.title
            badge.visibility = if (imported) VISIBLE else GONE
            val parts = ArrayList<String>(2)
            if (h.rating > 0.0) {
                val rStr = String.format(Locale.US, "%.1f", h.rating)
                parts += if (h.ratingCount > 0) "★ $rStr (${h.ratingCount})" else "★ $rStr"
            }
            if (h.totalSeconds > 0) {
                parts += Ui.minutes((h.totalSeconds + 30) / 60)
            }
            meta.text = parts.joinToString(" · ")
            placeholder.background = Ui.gradient(Ui.placeholderColors(h.id), 0f)
            placeholderText.text = Ui.initials(h.title)
            bindRemoteImage(img, h.thumbnailUrl.orEmpty())
        }

        private fun bindRemoteImage(target: ImageView, url: String) {
            if (url == boundUrl && target.drawable != null) return
            boundUrl = url
            target.setImageBitmap(null)
            if (url.isEmpty()) return
            val cached = thumbs.get(url)
            if (cached != null) {
                target.setImageBitmap(cached)
                return
            }
            imgExec.execute {
                val bmp = sync.downloadThumbnail(url) ?: return@execute
                thumbs.put(url, bmp)
                post {
                    if (boundUrl == url) target.setImageBitmap(bmp)
                }
            }
        }
    }

    private inner class CollectionCard : LinearLayout(c) {
        private val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        private val placeholder = FrameLayout(c)
        private val placeholderText = Ui.title(c, "", 30f, Ui.placeholderInk)
        private val typeBadge = Ui.chip(c, "", null, Ui.TEXT, Ui.SURFACE, size = 11.5f)
        private val countBadge = Ui.chip(c, "", null, Ui.ACCENT, Ui.SURFACE, size = 11.5f)
        private val title = Ui.ellipsize(Ui.text(c, "", 16.5f, Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.08f) }, 2)
        private val desc = Ui.ellipsize(Ui.text(c, "", 13f, Ui.TEXT2), 1)
        private var boundUrl = ""

        init {
            orientation = VERTICAL
            background = Ui.round(Ui.SURFACE, 20f)
            clipToOutline = true
            Ui.lift(this, 2f)
            val top = FrameLayout(c)
            placeholder.addView(placeholderText, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.CENTER))
            top.addView(placeholder, Ui.flp(Ui.MATCH, Ui.u(126)))
            top.addView(img, Ui.flp(Ui.MATCH, Ui.u(126)))
            top.addView(typeBadge, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.START).apply {
                val m = Ui.u(8)
                setMargins(m, m, m, m)
            })
            top.addView(countBadge, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.END).apply {
                val m = Ui.u(8)
                setMargins(m, m, m, m)
            })
            addView(top, Ui.lp(Ui.MATCH, Ui.u(126)))
            val body = Ui.vertical(c)
            body.setPadding(Ui.u(12), Ui.u(10), Ui.u(12), Ui.u(12))
            body.addView(title, Ui.lp(Ui.MATCH, Ui.u(40)))
            body.addView(desc, Ui.lp(Ui.MATCH, Ui.WRAP, t = 3))
            addView(body)
        }

        fun bindCollection(col: CookidooCollection) {
            val label = col.title.ifBlank { tr("Collection") }
            title.text = label
            desc.text = col.description
            desc.visibility = if (col.description.isNotBlank()) VISIBLE else INVISIBLE
            Ui.chipText(typeBadge).text = if (col.isCustom) tr("Mes listes") else tr("Cookidoo")
            Ui.chipText(typeBadge).setTextColor(if (col.isCustom) Ui.COOL else Ui.TEXT)
            if (col.recipes.isNotEmpty() || col.isCustom) {
                countBadge.visibility = VISIBLE
                Ui.chipText(countBadge).text = tr("%d recettes", col.recipes.size)
                Ui.chipText(countBadge).setTextColor(Ui.ACCENT)
            } else {
                countBadge.visibility = GONE
            }
            placeholder.background = Ui.gradient(Ui.placeholderColors(col.id), 0f)
            placeholderText.text = Ui.initials(label)
            loadCover(col.coverUrl.orEmpty())
        }

        fun bindCreated(res: Cookidoo.ApiRecipeResult, imported: Boolean) {
            title.text = res.recipe.title
            desc.text = if (res.recipe.totalMinutes > 0) Ui.minutes(res.recipe.totalMinutes) else ""
            desc.visibility = if (desc.text.isNotEmpty()) VISIBLE else INVISIBLE
            Ui.chipText(typeBadge).text = tr("Créée")
            Ui.chipText(typeBadge).setTextColor(Ui.COOL)
            countBadge.visibility = VISIBLE
            Ui.chipText(countBadge).text = if (imported) tr("Importée") else tr("Importer")
            Ui.chipText(countBadge).setTextColor(if (imported) Ui.OK else Ui.ACCENT)
            placeholder.background = Ui.gradient(Ui.placeholderColors(res.recipe.id), 0f)
            placeholderText.text = Ui.initials(res.recipe.title)
            loadCover(res.imageUrl.orEmpty())
        }

        private fun loadCover(url: String) {
            if (url == boundUrl && img.drawable != null) return
            boundUrl = url
            img.setImageBitmap(null)
            if (url.isEmpty()) return
            val cached = thumbs.get(url)
            if (cached != null) {
                img.setImageBitmap(cached)
                return
            }
            imgExec.execute {
                val bmp = sync.downloadThumbnail(url) ?: return@execute
                thumbs.put(url, bmp)
                post {
                    if (boundUrl == url) img.setImageBitmap(bmp)
                }
            }
        }
    }

    companion object {
        private const val TAB_RECOMMENDED = 0
        private const val TAB_PLANNED = 1
        private const val TAB_RECIPES = 2
        private const val TAB_COLLECTIONS = 3
        private const val PLAN_ALL = 0
        private const val PLAN_THIS_WEEK = 1
        private const val PLAN_NEXT_WEEK = 2
        private const val COL_CATALOG = 0
        private const val COL_MANAGED = 1
        private const val COL_CUSTOM = 2
        private const val COL_CREATED = 3
        private const val PAGE_SIZE = 40

        private val thumbs = LruCache<String, Bitmap>(96)
        private val imgExec = Executors.newFixedThreadPool(4)
    }
}
