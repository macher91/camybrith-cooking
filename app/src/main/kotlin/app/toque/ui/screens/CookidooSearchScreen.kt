package app.toque.ui.screens

import android.graphics.Bitmap
import android.text.InputType
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.toque.core.i18n.I18n
import app.toque.core.i18n.tr
import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.CookidooHit
import app.toque.recipes.CookidooSync
import app.toque.ui.Icon
import app.toque.ui.MainActivity
import app.toque.ui.Screen
import app.toque.ui.Section
import app.toque.ui.Ui
import app.toque.ui.tap
import java.util.concurrent.Executors

/** Recherche en ligne dans Cookidoo et import en un appui (conversion Thermomix → Smart). */
class CookidooSearchScreen(a: MainActivity) : Screen(a) {
    override val title = tr("Recherche Cookidoo")
    override val section = Section.THERMOMIX

    private val sync = CookidooSync(a.prefs, a.app.recipes, a.app.log)
    private var hits: List<CookidooHit> = emptyList()
    private var existingIds: Set<String> = emptySet()
    private var total = 0
    private var page = 0
    private var lastQuery = ""
    private var busy = false
    private lateinit var input: EditText
    private lateinit var status: TextView
    private lateinit var nextBtn: View
    private lateinit var grid: GridView
    private val adapter = Adapter()

    override fun build(): View {
        val root = Ui.vertical(c)
        root.setPadding(Ui.u(24), Ui.u(2), Ui.u(22), Ui.u(12))

        val bar = Ui.horizontal(c)
        val field = Ui.horizontal(c)
        field.setPadding(Ui.u(20), 0, Ui.u(8), 0)
        field.background = Ui.round(Ui.SURFACE, 29f)
        Ui.lift(field, 2f)
        field.addView(Icon(c, Icon.Kind.SEARCH, Ui.TEXT2).apply { strokeWidth = 2.1f }, LinearLayout.LayoutParams(Ui.u(23), Ui.u(23)).apply { rightMargin = Ui.u(12) })
        input = EditText(c).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, Ui.uf(18.5f))
            setTextColor(Ui.TEXT)
            setHintTextColor(Ui.TEXT3)
            hint = tr("Rechercher sur Cookidoo…")
            background = null
            setPadding(0, 0, 0, 0)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setOnEditorActionListener { _, _, _ -> startSearch(0); true }
        }
        field.addView(input, LinearLayout.LayoutParams(0, Ui.MATCH, 1f))
        val clear = FrameLayout(c)
        clear.background = Ui.pressable(Ui.round(Ui.SURFACE2, 20f), 20f)
        clear.addView(Icon(c, Icon.Kind.CLOSE, Ui.TEXT2).apply { strokeWidth = 2.3f }, Ui.flp(Ui.u(17), Ui.u(17), Gravity.CENTER))
        clear.isClickable = true
        clear.contentDescription = tr("Effacer")
        clear.tap { input.setText("") }
        field.addView(clear, LinearLayout.LayoutParams(Ui.u(40), Ui.u(40)))
        bar.addView(field, LinearLayout.LayoutParams(0, Ui.u(58), 1f).apply { rightMargin = Ui.u(12) })
        bar.addView(Ui.button(c, tr("Rechercher"), Ui.Style.PRIMARY, Icon.Kind.SEARCH, height = 58) { startSearch(0) })
        root.addView(bar)

        status = Ui.text(c, tr("Saisissez un mot-clé pour rechercher sur Cookidoo."), 15.5f, Ui.TEXT2)
        root.addView(status, Ui.lp(Ui.MATCH, Ui.WRAP, t = 10, b = 10))

        grid = GridView(c).apply {
            numColumns = 4
            horizontalSpacing = Ui.u(14)
            verticalSpacing = Ui.u(14)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            selector = android.graphics.drawable.ColorDrawable(0)
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(Ui.u(2), Ui.u(2), Ui.u(2), Ui.u(12))
            clipToPadding = false
            adapter = this@CookidooSearchScreen.adapter
            setOnItemClickListener { _, _, pos, _ ->
                val hit = hits.getOrNull(pos) ?: return@setOnItemClickListener
                openOrImport(hit)
            }
        }
        root.addView(grid, LinearLayout.LayoutParams(Ui.MATCH, 0, 1f))

        nextBtn = Ui.button(c, tr("Page suivante"), Ui.Style.SECONDARY, Icon.Kind.CHEVRON, height = 50, iconAfter = true) {
            startSearch(page + 1)
        }.apply { visibility = View.GONE }
        root.addView(nextBtn, Ui.lp(Ui.WRAP, Ui.WRAP, t = 8))

        return root
    }

    override fun onShow() {
        existingIds = a.app.recipes.ids()
        adapter.notifyDataSetChanged()
    }

    private fun startSearch(targetPage: Int) {
        val q = input.text.toString().trim()
        if (q.isEmpty() || busy) return
        a.hideKeyboard()
        busy = true
        lastQuery = q
        page = targetPage
        status.text = tr("Recherche des recettes…")
        nextBtn.visibility = View.GONE
        Thread {
            try {
                existingIds = a.app.recipes.ids()
                val res = sync.search(q, targetPage)
                view.post {
                    busy = false
                    hits = if (targetPage == 0) res.hits else hits + res.hits
                    total = res.total
                    adapter.notifyDataSetChanged()
                    status.text = if (hits.isEmpty()) tr("Aucune recette trouvée.") else tr("%s recettes", String.format(I18n.locale, "%,d", total))
                    nextBtn.visibility = if ((page + 1) * 20 < total) View.VISIBLE else View.GONE
                }
            } catch (e: Exception) {
                view.post {
                    busy = false
                    status.text = e.message ?: tr("Erreur Cookidoo")
                    a.toast(status.text.toString(), Ui.WARN)
                }
            }
        }.start()
    }

    private fun openOrImport(hit: CookidooHit) {
        if (busy) return
        val localId = Cookidoo.ID_PREFIX + hit.id
        val existing = a.app.recipes.get(localId)
        if (existing != null) {
            a.push(RecipeScreen(a, existing))
            return
        }
        busy = true
        a.toast(tr("Import de « %s »…", hit.title))
        Thread {
            try {
                val recipe = sync.importRecipe(hit.id, isCustom = false)
                view.post {
                    busy = false
                    existingIds = existingIds + recipe.id
                    adapter.notifyDataSetChanged()
                    a.push(RecipeScreen(a, recipe))
                }
            } catch (e: Exception) {
                view.post {
                    busy = false
                    a.toast(e.message ?: tr("Erreur Cookidoo"), Ui.WARN)
                }
            }
        }.start()
    }

    private inner class Adapter : BaseAdapter() {
        override fun getCount() = hits.size
        override fun getItem(pos: Int) = hits[pos]
        override fun getItemId(pos: Int) = pos.toLong()
        override fun getView(pos: Int, convertView: View?, parent: ViewGroup?): View {
            val h = hits[pos]
            val card = (convertView as? HitCard) ?: HitCard()
            card.bind(h, (Cookidoo.ID_PREFIX + h.id) in existingIds)
            return card
        }
    }

    private inner class HitCard : LinearLayout(c) {
        private val img = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(Ui.SURFACE2) }
        private val badge = Ui.chip(c, tr("Importée"), Icon.Kind.CHECK, Ui.OK, Ui.SURFACE, size = 12f)
        private val title = Ui.ellipsize(Ui.text(c, "", 16f, Ui.TEXT, Ui.MEDIUM).apply { setLineSpacing(0f, 1.08f) }, 2)
        private val meta = Ui.ellipsize(Ui.text(c, "", 13.5f, Ui.TEXT2))
        private var boundUrl = ""

        init {
            orientation = VERTICAL
            background = Ui.round(Ui.SURFACE, 20f)
            clipToOutline = true
            Ui.lift(this, 2f)
            val top = FrameLayout(c)
            top.addView(img, Ui.flp(Ui.MATCH, Ui.u(140)))
            top.addView(badge, Ui.flp(Ui.WRAP, Ui.WRAP, Gravity.TOP or Gravity.END).apply { val m = Ui.u(8); setMargins(m, m, m, m) })
            addView(top, Ui.lp(Ui.MATCH, Ui.u(140)))
            val body = Ui.vertical(c)
            body.setPadding(Ui.u(12), Ui.u(10), Ui.u(12), Ui.u(12))
            body.addView(title, Ui.lp(Ui.MATCH, Ui.u(38)))
            body.addView(meta, Ui.lp(Ui.MATCH, Ui.WRAP, t = 4))
            addView(body)
        }

        fun bind(h: CookidooHit, imported: Boolean) {
            title.text = h.title
            badge.visibility = if (imported) VISIBLE else GONE
            meta.text = if (h.totalSeconds > 0) Ui.minutes((h.totalSeconds + 30) / 60) else ""
            val url = h.thumbnailUrl.orEmpty()
            if (url == boundUrl) return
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
        private val thumbs = LruCache<String, Bitmap>(64)
        private val imgExec = Executors.newFixedThreadPool(3)
    }
}
