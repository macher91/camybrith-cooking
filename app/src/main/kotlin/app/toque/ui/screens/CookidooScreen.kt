package app.toque.ui.screens

import android.graphics.Bitmap
import android.graphics.drawable.ColorDrawable
import android.text.InputType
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
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.CookidooCollection
import app.toque.core.recipes.CookidooHit
import app.toque.core.recipes.CookidooSearchFilter
import app.toque.recipes.CookidooSync
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Section
import app.toque.ui.Ui
import app.toque.ui.tap
import java.util.concurrent.Executors

/**
 * Espace dédié Cookidoo :
 *  - Recommandées (Ma semaine + recettes les mieux notées du jour, filtres rapides, pagination infinie)
 *  - Recettes (recherche avec ou sans mot-clé, filtres complets, > 20 résultats via limit=40 + pagination infinie)
 *  - Collections (catalogue public Cookidoo, collections enregistrées, listes perso, recettes créées et import complet d'une collection)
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
    private lateinit var recPlannedBox: LinearLayout
    private lateinit var recPlannedRow: LinearLayout
    private lateinit var recStatus: TextView
    private lateinit var recMoreBtn: View
    private lateinit var recGrid: GridView
    private val recAdapter = HitAdapter({ recHits })
    private var recPlanned: List<CookidooHit> = emptyList()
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

    // --- Tab 1: Recipes search & filters
    private lateinit var searchView: LinearLayout
    private lateinit var searchInput: EditText
    private lateinit var searchChips: LinearLayout
    private lateinit var searchStatus: TextView
    private lateinit var searchMoreBtn: View
    private lateinit var searchGrid: GridView
    private val searchAdapter = HitAdapter({ searchHits })
    private var searchHits: List<CookidooHit> = emptyList()
    private var searchTotal = 0
    private var searchNextPage = 0
    private var searchHasMore = false
    private var searchLoading = false
    private var searchLoadedOnce = false
    private var searchGen = 0
    private var filterDifficulty: String? = null
    private var filterMaxTotal: Int? = null
    private var filterMaxPrep: Int? = null
    private var filterTopRated = false
    private var filterLangOnly = true

    // --- Tab 2: Collections (public catalog + personal lists + created recipes)
    private lateinit var colView: FrameLayout
    private lateinit var colListView: LinearLayout
    private lateinit var colDetailView: LinearLayout
    private lateinit var colSearchBar: LinearLayout
    private lateinit var colSearchInput: EditText
    private lateinit var colChips: LinearLayout
    private lateinit var colStatus: TextView
    private lateinit var colMoreBtn: View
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
        card.addView(Ui.badge(c, Icon.Kind.CLOUD, Ui.ACCENT, Ui.ACCENT_SOFT, size = 68), Ui.lp(Ui.u(68), Ui.u(68), b = 16))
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
                Icon.Kind.SEARCH to tr("Recettes"),
                Icon.Kind.GRID to tr("Collections"),
            ),
            selected = activeTab,
            height = 46,
        ) { pick -> switchTab(pick, loadIfNeeded = true) }
        header.addView(seg, Ui.lp(Ui.WRAP, Ui.WRAP))
        header.addView(Ui.spacer(c, weight = 1f))
        regionChip = Ui.chip(c, sync.regionLabel(), Icon.Kind.CLOUD, Ui.TEXT2, Ui.SURFACE2, size = 14f)
        header.addView(regionChip, Ui.lp(Ui.WRAP, Ui.WRAP, r = 10))
        header.addView(Ui.button(c, "", Ui.Style.SECONDARY, Icon.Kind.SYNC, height = 46, textSize = 18f) {
            refreshActiveTab()
        })
        root.addView(header, Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))

        contentHost = FrameLayout(c)
        recView = buildRecommendedTab()
        searchView = buildSearchTab()
        colView = buildCollectionsTab()
        contentHost.addView(recView, Ui.flp())
        contentHost.addView(searchView, Ui.flp())
        contentHost.addView(colView, Ui.flp())
        root.addView(contentHost, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))
        return root
    }

    private fun switchTab(tab: Int, loadIfNeeded: Boolean) {
        activeTab = tab
        recView.visibility = if (tab == TAB_RECOMMENDED) View.VISIBLE else View.GONE
        searchView.visibility = if (tab == TAB_RECIPES) View.VISIBLE else View.GONE
        colView.visibility = if (tab == TAB_COLLECTIONS) View.VISIBLE else View.GONE
        if (loadIfNeeded) ensureTabLoaded(tab)
    }

    private fun ensureTabLoaded(tab: Int) {
        when (tab) {
            TAB_RECOMMENDED -> if (!recLoadedOnce && !recLoading) loadRecommended(reset = true)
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

        recPlannedBox = Ui.vertical(c).apply { visibility = View.GONE }
        recPlannedBox.addView(Ui.label(c, "", Ui.ACCENT, 12.5f), Ui.lp(Ui.MATCH, Ui.WRAP, b = 6))
        val plannedScroll = HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; overScrollMode = View.OVER_SCROLL_NEVER }
        recPlannedRow = Ui.horizontal(c)
        plannedScroll.addView(recPlannedRow)
        recPlannedBox.addView(plannedScroll, Ui.lp(Ui.MATCH, Ui.WRAP, b = 10))
        root.addView(recPlannedBox)

        recStatus = Ui.text(c, tr("Chargement des recommandations…"), 15f, Ui.TEXT2)
        root.addView(recStatus, Ui.lp(Ui.MATCH, Ui.WRAP, b = 8))

        recGrid = makeHitGrid(recAdapter, { recHits }) {
            if (recHasMore && !recLoading) loadRecommended(reset = false)
        }
        root.addView(recGrid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        recMoreBtn = Ui.button(c, tr("Charger plus"), Ui.Style.SECONDARY, Icon.Kind.CHEVRON_DOWN, height = 46, textSize = 15f) {
            if (recHasMore && !recLoading) loadRecommended(reset = false)
        }.apply { visibility = View.GONE }
        root.addView(recMoreBtn, Ui.lp(Ui.WRAP, Ui.WRAP, t = 6).apply { gravity = Gravity.CENTER_HORIZONTAL })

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

    private fun renderPlannedRow() {
        if (recPlanned.isEmpty()) {
            recPlannedBox.visibility = View.GONE
            return
        }
        recPlannedBox.visibility = View.VISIBLE
        (recPlannedBox.getChildAt(0) as? TextView)?.text = tr("Prévu cette semaine (%d)", recPlanned.size).uppercase()
        recPlannedRow.removeAllViews()
        for (h in recPlanned) {
            val card = HitCard(compact = true)
            card.bind(h, (Cookidoo.ID_PREFIX + h.id) in existingIds)
            card.tap { openOrImport(h) }
            recPlannedRow.addView(card, Ui.lp(Ui.u(200), Ui.WRAP, r = 10))
        }
    }

    private fun loadRecommended(reset: Boolean) {
        if (reset) {
            recGen++
            recLoading = true
            recMoreBtn.visibility = View.GONE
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
                        recPlanned = bundle.planned
                        renderPlannedRow()
                        recHits = bundle.featured.hits.distinctBy { it.id }
                        recTotal = bundle.featured.total
                        recHasMore = bundle.featured.hasMore
                        recNextPage = bundle.startPage + 1
                        recAdapter.notifyDataSetChanged()
                        updateHitsStatus(recStatus, recHits.size, recTotal)
                        recMoreBtn.visibility = if (recHasMore) View.VISIBLE else View.GONE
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
                        recMoreBtn.visibility = if (recHasMore) View.VISIBLE else View.GONE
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

    // ------------------------------------------------------------------ Tab 1: Recipes search & filters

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

        searchMoreBtn = Ui.button(c, tr("Charger plus"), Ui.Style.SECONDARY, Icon.Kind.CHEVRON_DOWN, height = 46, textSize = 15f) {
            if (searchHasMore && !searchLoading) runSearch(reset = false)
        }.apply { visibility = View.GONE }
        root.addView(searchMoreBtn, Ui.lp(Ui.WRAP, Ui.WRAP, t = 6).apply { gravity = Gravity.CENTER_HORIZONTAL })

        return root
    }

    private fun renderSearchChips() {
        searchChips.removeAllViews()
        fun add(label: String, selected: Boolean, icon: Icon.Kind? = null, onClick: () -> Unit) {
            searchChips.addView(Ui.toggleChip(c, label, selected, icon) { onClick() }, Ui.lp(Ui.WRAP, Ui.WRAP, r = 8))
        }
        add(tr("Facile"), filterDifficulty == "easy") {
            filterDifficulty = if (filterDifficulty == "easy") null else "easy"
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("Moyen"), filterDifficulty == "medium") {
            filterDifficulty = if (filterDifficulty == "medium") null else "medium"
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("Difficile"), filterDifficulty == "advanced") {
            filterDifficulty = if (filterDifficulty == "advanced") null else "advanced"
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("≤ 30 min"), filterMaxTotal == 30, Icon.Kind.CLOCK) {
            filterMaxTotal = if (filterMaxTotal == 30) null else 30
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("≤ 60 min"), filterMaxTotal == 60, Icon.Kind.CLOCK) {
            filterMaxTotal = if (filterMaxTotal == 60) null else 60
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("Prép. ≤ 15 min"), filterMaxPrep == 15, Icon.Kind.TIMER) {
            filterMaxPrep = if (filterMaxPrep == 15) null else 15
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("4★+"), filterTopRated, Icon.Kind.STAR_FILLED) {
            filterTopRated = !filterTopRated
            renderSearchChips(); runSearch(reset = true)
        }
        add(tr("Ma langue"), filterLangOnly) {
            filterLangOnly = !filterLangOnly
            renderSearchChips(); runSearch(reset = true)
        }
        val modified = filterDifficulty != null || filterMaxTotal != null || filterMaxPrep != null || filterTopRated || !filterLangOnly
        if (modified) {
            add(tr("Réinitialiser"), false, Icon.Kind.CLOSE) {
                filterDifficulty = null
                filterMaxTotal = null
                filterMaxPrep = null
                filterTopRated = false
                filterLangOnly = true
                renderSearchChips()
                runSearch(reset = true)
            }
        }
    }

    private fun runSearch(reset: Boolean) {
        if (reset) {
            a.hideKeyboard()
            searchGen++
            searchLoading = true
            searchNextPage = 0
            searchMoreBtn.visibility = View.GONE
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
            difficulty = filterDifficulty,
            maxTotalMinutes = filterMaxTotal,
            maxPrepMinutes = filterMaxPrep,
            topRated = filterTopRated,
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
                    searchMoreBtn.visibility = if (searchHasMore) View.VISIBLE else View.GONE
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

        colMoreBtn = Ui.button(c, tr("Charger plus"), Ui.Style.SECONDARY, Icon.Kind.CHEVRON_DOWN, height = 46, textSize = 15f) {
            if (colFilter == COL_CATALOG && catalogHasMore && !catalogLoading) loadCatalogCollections(reset = false)
        }.apply { visibility = View.GONE }
        colListView.addView(colMoreBtn, Ui.lp(Ui.WRAP, Ui.WRAP, t = 6).apply { gravity = Gravity.CENTER_HORIZONTAL })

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
                    colMoreBtn.visibility = View.GONE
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
            colChips.addView(Ui.toggleChip(c, tr("Ma langue"), catalogLangOnly) {
                catalogLangOnly = !catalogLangOnly
                renderColChips()
                loadCatalogCollections(reset = true)
            }, Ui.lp(Ui.WRAP, Ui.WRAP, l = 4, r = 8))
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
        colMoreBtn.visibility = if (colFilter == COL_CATALOG && catalogHasMore && !catalogLoading) View.VISIBLE else View.GONE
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
            colMoreBtn.visibility = View.GONE
            colStatus.text = tr("Chargement des collections…")
        } else {
            if (catalogLoading || !catalogHasMore) return
            catalogLoading = true
            colStatus.text = tr("Chargement de la suite…")
        }
        val gen = catalogGen
        val query = colSearchInput.text.toString().trim()
        val langOnly = catalogLangOnly
        val targetPage = catalogNextPage
        Thread {
            try {
                val res = sync.searchCollections(query = query, languageOnly = langOnly, page = targetPage, limit = PAGE_SIZE)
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
        searchAdapter.notifyDataSetChanged()
        colListAdapter.notifyDataSetChanged()
        colDetailAdapter.notifyDataSetChanged()
        renderPlannedRow()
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
            meta.text = if (h.totalSeconds > 0) Ui.minutes((h.totalSeconds + 30) / 60) else ""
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
        private const val TAB_RECIPES = 1
        private const val TAB_COLLECTIONS = 2
        private const val COL_CATALOG = 0
        private const val COL_MANAGED = 1
        private const val COL_CUSTOM = 2
        private const val COL_CREATED = 3
        private const val PAGE_SIZE = 40

        private val thumbs = LruCache<String, Bitmap>(96)
        private val imgExec = Executors.newFixedThreadPool(4)
    }
}
