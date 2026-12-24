package app.toque.core.recipes

import app.toque.core.i18n.tr
import app.toque.core.json.double
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import app.toque.core.machine.Accessory
import app.toque.core.machine.Limits
import app.toque.core.machine.TemperatureTable
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Recettes personnelles écrites pour un Thermomix (fichier data.json, format décrit dans
 * docs/RECETTES.md) converties pour le Monsieur Cuisine Smart. Les recettes restent sur les
 * appareils de l'utilisateur : rien n'est publié ni joint au dépôt.
 *
 * Réglages Thermomix, entre <nobr>…</nobr> dans le texte des étapes, séparés par « / » :
 * « 15-30 sec/vitesse 7 », « 10 min/100°C/⟲/vitesse 1 » (⟲ = U+E003, sens inverse),
 * « vitesse ⌒ » (U+E002, mijotage, 40 tr/min), « 20 min/Varoma/vitesse 1 », « Pétrin ⌁/2 min »
 * (U+E001), « mixage ⌁/1 min » (U+E01E, mode mixage du TM6), « Turbo/0.5 sec/3-5 fois ».
 *
 * Adaptation au Smart (mode d'emploi SKMS 1200 A1 et limites de [Limits]) :
 * - vitesses 1 à 10 de même usage sur les deux robots ; les demi-vitesses (3,5) sont arrondies
 *   au-dessus sans chauffe, et la vitesse mijotage devient vitesse 1 en sens inverse ;
 * - en chauffe, vitesse 3 au plus ; en sens inverse, vitesse 3 au plus ; au-delà de la vitesse 6,
 *   10 min au plus (mode d'emploi du Smart) ;
 * - températures ramenées à la graduation du Smart juste en dessous (98 °C → 95 °C) ;
 * - Varoma → programme Vapeur (120 °C) ; Pétrin → Malaxer, 2 min par fois, deux fois au plus
 *   d'affilée ; mode mixage → programme Mixer ; Turbo → impulsions Turbo ;
 * - fourchette de temps (« 25-30 min ») : la plus courte, l'autre est indiquée dans le texte ;
 * - réglage sans durée : laissé à faire à la main (pas de durée inventée).
 * Toute étape dont le réglage a été modifié est marquée « à vérifier » avant lancement.
 *
 * Une étape (HowToStep) peut aussi donner directement le réglage du Monsieur Cuisine et une
 * pesée, avec les champs du format de l'appli ([RecipeCodec]) : `"machine": {program, seconds,
 * speed, tempC, reverse, accessory, pulses}` et `"weigh": {label, grams}`. Ces étapes ne sont
 * pas converties ; elles ne sont « à vérifier » que si le réglage enfreint une règle de sécurité.
 */
object Cookidoo {
    const val ID_PREFIX = "tm-"

    private const val REVERSE = ''
    private const val SPOON = ''
    private const val DOUGH = ''
    private const val BLEND = ''

    private val REVERSE_WORDS = setOf(
        "sens inverse", "obroty wsteczne", "obr. wsteczne", "wstecz", "linkslauf", "reverse", "giro inverso",
    )
    private val WHISK_WORDS = listOf(
        "fouet", "motylek", "motylka", "motylkiem", "motylku",
        "rühraufsatz", "schmetterling", "butterfly", "whisk", "mariposa",
    )
    private val SPEED_PREFIX = Regex("^(?:vitesse|obroty|obr\\.?|stufe|speed|velocidad|vel\\.?)(?=\\s|:|\\d|$)(.*)$")
    private val PULSES_SUFFIX = Regex("^(.+?)\\s*(?:fois|razy|raz|mal|times|veces)$")
    private val NOBR_UPPER = Regex("<NOBR>(.*?)</NOBR>", RegexOption.DOT_MATCHES_ALL)
    private val NOBR_WEIGH = Regex(
        "^(\\d+(?:[.,]\\d+)?|\\d+\\s*/\\s*\\d+|½|¼|¾)(?:\\s*-\\s*(?:\\d+(?:[.,]\\d+)?))?\\s*(kg|g|gr|ml|cl|dl|l)\\b\\s*(.*)$",
        RegexOption.IGNORE_CASE,
    )
    private val INLINE_SETTING = Regex(
        "\\b(?:\\d+(?:[.,]\\d+)?(?:\\s*-\\s*\\d+(?:[.,]\\d+)?)?\\s*(?:godz\\.?|std\\.?|min\\.?|sec\\.?|sek\\.?|seg\\.?|hr?|s\\.?)\\s*){1,2}" +
            "(?:/\\s*(?:varoma|\\d+(?:[.,]\\d+)?\\s*°\\s*c|sens inverse|obroty wsteczne|obr\\.?\\s*wsteczne|wstecz|linkslauf|reverse|giro inverso|$REVERSE|" +
            "(?:vitesse|obroty|obr\\.?|stufe|speed|velocidad|vel\\.?)\\s*(?:\\d+(?:[.,]\\d+)?(?:\\s*-\\s*\\d+(?:[.,]\\d+)?)?|$SPOON|mijot\\w*|łyżk\\w*|lyzk\\w*|sanft\\w*|soft|spoon|cuchara)))+",
        RegexOption.IGNORE_CASE,
    )

    data class ApiRecipeResult(val recipe: Recipe, val imageUrl: String?)

    fun imageUrlFromAssets(assets: List<Any?>, thumbnail: Boolean = false): String? {
        val transform = if (thumbnail) "t_web_shared_recipe_221x240" else "t_web_rdp_recipe_584x480_1_5x"
        for (item in assets) {
            val m = item as? Map<*, *> ?: continue
            val raw = m.obj().let { it.str("landscape") ?: it.str("square") ?: it.str("portrait") }
            if (!raw.isNullOrBlank()) return raw.replace("{transformation}", transform)
        }
        return null
    }

    fun parseApiRecipe(m: Map<String, Any?>): ApiRecipeResult? {
        val sourceId = m.str("id")?.trim().orEmpty()
        val title = clean(m.str("title").orEmpty())
        if (sourceId.isEmpty() || title.isEmpty()) return null
        val id = ID_PREFIX + sourceId

        val groups = ArrayList<IngredientGroup>()
        val flatIngredients = ArrayList<Ingredient>()
        for (gRaw in m["recipeIngredientGroups"].list()) {
            val g = gRaw.obj()
            val gTitle = clean(g.str("title").orEmpty())
            val items = ArrayList<Ingredient>()
            for (iRaw in g["recipeIngredients"].list()) {
                val i = iRaw.obj()
                val name = clean(i.str("ingredientNotation") ?: i.str("title").orEmpty())
                if (name.isEmpty()) continue
                val qObj = (i["quantity"] as? Map<*, *>)?.obj()
                val qty = when {
                    qObj == null -> ""
                    qObj["value"] != null -> qObj.double("value")?.let { formatQty(it) }.orEmpty()
                    qObj["from"] != null && qObj["to"] != null -> {
                        val f = qObj.double("from")
                        val t = qObj.double("to")
                        if (f != null && t != null) "${formatQty(f)}-${formatQty(t)}" else ""
                    }
                    qObj["from"] != null -> qObj.double("from")?.let { formatQty(it) }.orEmpty()
                    else -> ""
                }
                val unit = clean(i.str("unitNotation").orEmpty())
                val note = clean(i.str("preparation").orEmpty()).trimStart(',', ' ').trim()
                val ing = Ingredient(qty, unit, name, note)
                items += ing
                flatIngredients += ing
            }
            if (items.isNotEmpty()) groups += IngredientGroup(gTitle, items)
        }

        val steps = ArrayList<Step>()
        var thermomix = false
        for (sgRaw in m["recipeStepGroups"].list()) {
            val sg = sgRaw.obj()
            val sgTitle = clean(sg.str("title").orEmpty())
            if (sgTitle.isNotEmpty()) steps += Step("$sgTitle :")
            for (sRaw in sg["recipeSteps"].list()) {
                val sObj = sRaw.obj()
                val html = sObj.str("formattedText") ?: sObj.str("text").orEmpty()
                if (html.isBlank()) continue
                if (SETTING.containsMatchIn(html)) thermomix = true
                steps += apiStepTextToSteps(html, flatIngredients)
            }
        }

        var prepMinutes = 0
        var totalMinutes = 0
        for (tRaw in m["times"].list()) {
            val tObj = tRaw.obj()
            val secs = (tObj["quantity"] as? Map<*, *>)?.obj()?.int("value") ?: 0
            val mins = if (secs > 0) (secs + 30) / 60 else 0
            when (tObj.str("type")) {
                "activeTime", "prepTime" -> prepMinutes = mins
                "totalTime" -> totalMinutes = mins
            }
        }
        val servings = ((m["servingSize"] as? Map<*, *>)?.obj()?.get("quantity") as? Map<*, *>)?.obj()?.int("value") ?: 0
        val category = m["categories"].list().firstOrNull()?.let { clean(it.obj().str("title").orEmpty()) }.orEmpty()
        val tags = (m["tags"].list().mapNotNull { it.obj().str("name")?.trim() } +
            listOf("Cookidoo") + if (thermomix) listOf("Thermomix") else emptyList())
            .filter { it.isNotEmpty() }.distinct()
        val difficulty = when (m.str("difficulty")?.lowercase()) {
            "medium" -> 2
            "advanced", "hard" -> 3
            else -> 1
        }
        val extraInfo = m["additionalInformation"].list()
            .mapNotNull { clean(it.obj().str("content").orEmpty()).takeIf { s -> s.isNotEmpty() } }
        val notes = buildNotes(thermomix, steps, extraInfo)
        val imageUrl = imageUrlFromAssets(m["descriptiveAssets"].list(), thumbnail = false)
        val recipe = Recipe(
            id = id,
            title = title,
            category = category,
            tags = tags,
            servings = servings,
            prepMinutes = prepMinutes,
            totalMinutes = totalMinutes,
            difficulty = difficulty,
            ingredients = groups,
            steps = steps,
            source = RecipeSource.IMPORTED,
            image = imageName(id),
            notes = notes,
        )
        return ApiRecipeResult(recipe, imageUrl)
    }

    fun parseCustomApiRecipe(m: Map<String, Any?>): ApiRecipeResult? {
        val rawId = (m.str("recipeId") ?: m.str("id"))?.trim().orEmpty()
        val content = (m["recipeContent"] as? Map<*, *>)?.obj() ?: return null
        val title = clean(content.str("name").orEmpty())
        if (rawId.isEmpty() || title.isEmpty()) return null
        val id = ID_PREFIX + "c-" + rawId

        val rawIngredients = content["recipeIngredient"].list().mapNotNull { it as? String }
            .ifEmpty {
                content["ingredients"].list().mapNotNull { e ->
                    when (e) {
                        is String -> e
                        is Map<*, *> -> e.obj().str("text")
                        else -> null
                    }
                }
            }
        val ingredients = rawIngredients.map { clean(it) }.filter { it.isNotEmpty() }.map { ingredient(it) }

        val rawSteps = content["recipeInstructions"].list().mapNotNull { e ->
            when (e) {
                is String -> e
                is Map<*, *> -> e.obj().str("text")
                else -> null
            }
        }.ifEmpty {
            content["instructions"].list().mapNotNull { e ->
                when (e) {
                    is String -> e
                    is Map<*, *> -> e.obj().str("text")
                    else -> null
                }
            }
        }
        val steps = ArrayList<Step>()
        var thermomix = false
        for (raw in rawSteps) {
            val wrapped = wrapInlineSettings(raw)
            if (SETTING.containsMatchIn(wrapped)) thermomix = true
            steps += apiStepTextToSteps(wrapped, ingredients)
        }

        val prepMinutes = parseCustomMinutes(content["prepTime"])
        val totalMinutes = parseCustomMinutes(content["totalTime"])
        val yieldVal = (content["recipeYield"] ?: content["yield"])
        val servings = when (yieldVal) {
            is Number -> yieldVal.toInt()
            is String -> servings(yieldVal)
            is Map<*, *> -> yieldVal.obj().int("value") ?: 0
            else -> 0
        }
        val hints = when (val h = content["hints"]) {
            is String -> h.lines().map { clean(it) }.filter { it.isNotEmpty() }
            is List<*> -> h.mapNotNull { (it as? String)?.let { s -> clean(s) }?.takeIf { s -> s.isNotEmpty() } }
            else -> emptyList()
        }
        val imageRaw = content.str("image")
        val imageUrl = imageRaw?.replace("{transformation}", "t_web_rdp_recipe_584x480_1_5x")
        val tags = (listOf("Cookidoo") + if (thermomix) listOf("Thermomix") else emptyList()).distinct()
        val recipe = Recipe(
            id = id,
            title = title,
            category = tr("Mes recettes"),
            tags = tags,
            servings = servings,
            prepMinutes = prepMinutes,
            totalMinutes = totalMinutes,
            ingredients = if (ingredients.isEmpty()) emptyList() else listOf(IngredientGroup("", ingredients)),
            steps = steps,
            source = RecipeSource.IMPORTED,
            image = imageName(id),
            notes = buildNotes(thermomix, steps, hints),
        )
        return ApiRecipeResult(recipe, imageUrl)
    }

    private fun parseCustomMinutes(v: Any?): Int = when (v) {
        is Number -> if (v.toInt() > 0) (v.toInt() + 30) / 60 else 0
        is String -> minutes(v)
        else -> 0
    }

    private fun formatQty(v: Double): String {
        if (v == v.toLong().toDouble()) return v.toLong().toString()
        return String.format(java.util.Locale.US, "%.2f", v).trimEnd('0').trimEnd('.')
    }

    private fun buildNotes(thermomix: Boolean, steps: List<Step>, extra: List<String> = emptyList()): String {
        val review = steps.count { it.needsReview }
        val manual = steps.count { it.text.contains(MANUAL_MARK) }
        return listOfNotNull(
            if (thermomix) tr("Recette Thermomix adaptée automatiquement pour le Monsieur Cuisine Smart.") else null,
            when {
                review > 1 -> tr("%d réglages sont à vérifier.", review)
                review == 1 -> tr("1 réglage est à vérifier.")
                else -> null
            },
            when {
                manual > 1 -> tr("%d étapes sont à régler à la main.", manual)
                manual == 1 -> tr("1 étape est à régler à la main.")
                else -> null
            },
        ).plus(extra).joinToString(" ")
    }

    fun wrapInlineSettings(text: String): String {
        if (SETTING.containsMatchIn(text)) return text
        return INLINE_SETTING.replace(text) { m -> "<nobr>${m.value.trim()}</nobr>" }
    }

    fun extractNobrWeighs(html: String, ingredients: List<Ingredient> = emptyList()): List<Weigh> {
        val out = ArrayList<Weigh>()
        for (tag in NOBR_UPPER.findAll(html)) {
            val inner = clean(tag.groupValues[1])
            if (inner.contains('Ø') || inner.contains("°C", ignoreCase = true) || inner.contains("cm", ignoreCase = true) || inner.contains("mm", ignoreCase = true)) continue
            val m = NOBR_WEIGH.find(inner) ?: continue
            val amount = parseWeighNumber(m.groupValues[1]) ?: continue
            val unit = QtyUnit.of(m.groupValues[2]) ?: continue
            if (amount <= 0.0) continue
            var label = m.groupValues[3].trim().replace(Regex("^(?:de\\s+|d['’]\\s*|du\\s+|des\\s+|of\\s+)"), "").trim()
            if (label.isNotEmpty()) {
                val matchIng = ingredients.firstOrNull { ing ->
                    val n = Ingredients.norm(ing.name)
                    val l = Ingredients.norm(label)
                    n.isNotEmpty() && l.isNotEmpty() && (l.startsWith(n) || n.startsWith(l))
                }
                if (matchIng != null && matchIng.name.length > label.length) label = matchIng.name
            }
            val density = if (unit.volume) Ingredients.lookup(label)?.density ?: 1.0 else 1.0
            val grams = (unit.base(amount) * density).roundToInt()
            if (grams in 1..5000) out += Weigh(label, grams)
        }
        return out
    }

    private fun parseWeighNumber(s: String): Double? {
        val t = s.replace(" ", "")
        return when {
            t == "½" -> 0.5
            t == "¼" -> 0.25
            t == "¾" -> 0.75
            t.contains('/') -> {
                val (a, b) = t.split('/')
                val n = a.toDoubleOrNull()
                val d = b.toDoubleOrNull()
                if (n == null || d == null || d == 0.0) null else n / d
            }
            else -> t.replace(',', '.').toDoubleOrNull()
        }
    }

    fun apiStepTextToSteps(formattedText: String, ingredients: List<Ingredient> = emptyList()): List<Step> {
        val weighs = extractNobrWeighs(formattedText, ingredients)
        val converted = steps(formattedText)
        if (weighs.isEmpty()) return converted
        if (weighs.size == 1 && converted.size == 1 && converted[0].machine == null) {
            return listOf(converted[0].copy(weigh = weighs[0]))
        }
        val out = ArrayList<Step>(weighs.size + converted.size)
        for (w in weighs) {
            val label = if (w.label.isEmpty()) tr("Peser %d g", w.grams) else tr("Peser %d g de %s", w.grams, w.label)
            out += Step(label, weigh = w)
        }
        out += converted
        return out
    }

    /** Fichier « data.json » : liste d'objets avec un identifiant et une recette schema.org (« schema »). */
    fun isExport(root: Any?): Boolean {
        val list = root as? List<*> ?: return false
        val first = list.firstOrNull() as? Map<*, *> ?: return false
        return first["schema"] is Map<*, *> && first["id"] != null
    }

    fun imageName(recipeId: String) = "$recipeId.jpg"

    fun parseAll(root: Any?): Pair<List<Recipe>, Int> {
        val out = ArrayList<Recipe>()
        var bad = 0
        for (e in root as? List<*> ?: emptyList<Any?>()) {
            val r = try {
                parse(e.obj())
            } catch (_: Exception) {
                null
            }
            if (r == null) bad++ else out += r
        }
        return out to bad
    }

    fun parse(m: Map<String, Any?>): Recipe? {
        val schema = m["schema"]?.obj() ?: emptyMap()
        val title = clean(m.str("title") ?: schema.str("name") ?: "")
        val sourceId = m.str("id")?.trim().orEmpty()
        if (title.isEmpty() || sourceId.isEmpty()) return null
        val id = ID_PREFIX + sourceId

        val ingredientLines = m["ingredients"].list().mapNotNull { it as? String }
            .ifEmpty { schema["recipeIngredient"].list().mapNotNull { it as? String } }
        val ingredients = ingredientLines.map { clean(it) }.filter { it.isNotEmpty() }.map { ingredient(it) }

        val steps = ArrayList<Step>()
        var thermomix = false
        fun add(s: Any?) {
            when (s) {
                is String -> {
                    if (SETTING.containsMatchIn(s)) thermomix = true
                    steps += steps(s)
                }
                is Map<*, *> -> {
                    val o = s.obj()
                    val items = o["itemListElement"].list()
                    if (items.isNotEmpty()) {
                        // Section (« La sauce ») : son titre devient une étape sans réglage.
                        val name = clean(o.str("name").orEmpty())
                        if (name.isNotEmpty()) steps += Step("$name :")
                        items.forEach { add(it) }
                    } else {
                        val native = nativeStep(o)
                        if (native != null) steps += native
                        else {
                            val text = o.str("text").orEmpty()
                            if (SETTING.containsMatchIn(text)) thermomix = true
                            steps += steps(text)
                        }
                    }
                }
            }
        }
        schema["recipeInstructions"].list().forEach { add(it) }
        val review = steps.count { it.needsReview }
        val manual = steps.count { it.text.contains(MANUAL_MARK) }

        val notes = listOfNotNull(
            if (thermomix) tr("Recette Thermomix adaptée automatiquement pour le Monsieur Cuisine Smart.") else null,
            when {
                review > 1 -> tr("%d réglages sont à vérifier.", review)
                review == 1 -> tr("1 réglage est à vérifier.")
                else -> null
            },
            when {
                manual > 1 -> tr("%d étapes sont à régler à la main.", manual)
                manual == 1 -> tr("1 étape est à régler à la main.")
                else -> null
            },
        ).joinToString(" ")
        val tags = (m["tags"].list().mapNotNull { (it as? String)?.trim() } + if (thermomix) listOf("Thermomix") else emptyList())
            .filter { it.isNotEmpty() }.distinct()
        return Recipe(
            id = id,
            title = title,
            category = schema["recipeCategory"].list().firstOrNull()?.let { clean(it.toString()) }.orEmpty(),
            tags = tags,
            servings = servings(schema.str("recipeYield")),
            prepMinutes = minutes(schema.str("prepTime")),
            totalMinutes = minutes(schema.str("totalTime")),
            ingredients = if (ingredients.isEmpty()) emptyList() else listOf(IngredientGroup("", ingredients)),
            steps = steps,
            source = if (m["editor"] == true) RecipeSource.USER else RecipeSource.IMPORTED,
            image = imageName(id),
            notes = notes,
            author = m.str("author")?.trim().orEmpty(),
            rating = (m.str("rating_score")?.replace(',', '.')?.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 5.0),
            ratingCount = m.str("rating_count")?.filter { it.isDigit() }?.toIntOrNull() ?: 0,
        )
    }

    // ------------------------------------------------------------------ étapes

    /** Début de la note d'une étape à régler à la main, dans la langue de l'appli. */
    val MANUAL_MARK: String get() = tr("À régler à la main")

    /** Étape au format du Monsieur Cuisine (champs « machine » et « weigh »), null sinon. */
    fun nativeStep(o: Map<String, Any?>): Step? {
        val mc = (o["machine"] as? Map<*, *>)?.let { RecipeCodec.parseMachine(it.obj()) }
        val w = (o["weigh"] as? Map<*, *>)?.let { RecipeCodec.parseWeigh(it.obj()) }
        if (mc == null && w == null) return null
        var text = clean(o.str("text").orEmpty())
        if (text.isEmpty() && w != null) text = if (w.label.isEmpty()) tr("Peser %d g", w.grams) else tr("Peser %d g de %s", w.grams, w.label)
        return Step(text, mc, w, needsReview = mc != null && mc.violations().isNotEmpty())
    }

    /** Un paragraphe Thermomix peut contenir plusieurs réglages : une étape Toque par réglage. */
    fun steps(html: String): List<Step> {
        val out = ArrayList<Step>()
        val sentences = splitSentences(html)
        val text = StringBuilder()
        var conv: Conversion? = null
        fun flush() {
            var t = text.toString().replace(Regex("\\s+([.,;:!?)])"), "$1").replace(Regex("\\s+"), " ").trim()
            // Morceau coupé après un réglage : « et mixer … » devient « Mixer … », et l'étape d'avant finit par un point.
            t = t.replace(Regex("^(?:et|puis|,)\\s+(?:puis\\s+)?"), "").replaceFirstChar { it.uppercase() }
            if (t.isNotEmpty() && t.last().isLetterOrDigit()) t += "."
            val c = conv
            if (t.isEmpty() && c == null) return
            when {
                c == null -> out += Step(t)
                c.machines.isEmpty() -> out += Step(listOf(t, c.note).filter { it.isNotEmpty() }.joinToString("\n"))
                else -> c.machines.forEachIndexed { i, mc ->
                    val body = if (i == 0) t else tr("Encore une fois : %s", mc.summary)
                    out += Step(listOf(body, if (i == 0) c.note else "").filter { it.isNotEmpty() }.joinToString("\n"), mc, needsReview = c.review)
                }
            }
            text.setLength(0)
            conv = null
        }
        for (s in sentences) {
            val settings = SETTING.findAll(s).toList()
            if (settings.isEmpty()) {
                text.append(clean(s)).append(' ')
                continue
            }
            // Une phrase avec réglage : on clôt l'étape en cours si elle a déjà le sien.
            if (conv != null) flush()
            val whisk = WHISK_WORDS.any { s.contains(it, ignoreCase = true) }
            var from = 0
            for ((k, match) in settings.withIndex()) {
                val c = convert(match.groupValues[1], whisk)
                // Deux réglages dans une phrase (« chauffer … et mixer … ») : on coupe juste après le
                // premier ; « et mixer » part avec le second.
                if (k > 0) flush()
                conv = c
                text.append(clean(s.substring(from, match.range.first))).append(' ').append(c.label).append(' ')
                from = match.range.last + 1
            }
            text.append(clean(s.substring(from))).append(' ')
        }
        flush()
        return out
    }

    private val SETTING = Regex("<nobr>(.*?)</nobr>", RegexOption.DOT_MATCHES_ALL)

    private fun splitSentences(html: String): List<String> {
        // Les réglages contiennent des points (« 0.5 sec ») : on les protège avant de couper.
        val out = ArrayList<String>()
        var depth = 0
        val cur = StringBuilder()
        var i = 0
        while (i < html.length) {
            if (html.startsWith("<nobr>", i)) depth++
            if (html.startsWith("</nobr>", i)) depth = maxOf(0, depth - 1)
            val ch = html[i]
            cur.append(ch)
            if (depth == 0 && (ch == '.' || ch == '!' || ch == '?') && (i + 1 == html.length || html[i + 1].isWhitespace())) {
                out += cur.toString()
                cur.setLength(0)
            }
            i++
        }
        if (cur.isNotBlank()) out += cur.toString()
        return out.map { it.trim() }.filter { it.isNotEmpty() }
    }

    // ------------------------------------------------------------------ réglages

    class Conversion(
        /** Réglage(s) pour le Smart ; vide si l'étape est à régler à la main. */
        val machines: List<StepMachine>,
        /** Texte qui remplace le réglage Thermomix dans la phrase. */
        val label: String,
        /** Explication des changements (vide si traduction exacte). */
        val note: String,
        val review: Boolean,
    )

    fun convert(rawSetting: String, whisk: Boolean = false): Conversion {
        val raw = clean(rawSetting)
        val parts = raw.split('/').map { it.trim() }.filter { it.isNotEmpty() }
        val changes = ArrayList<String>()
        var seconds: IntRange? = null
        var tempC = 0
        var varoma = false
        var reverse = false
        var speed: Double? = null
        var spoon = false
        var progressive = false
        var dough = false
        var blend = false
        var turbo = false
        var pulses: IntRange? = null
        for (p0 in parts) {
            val p = p0.lowercase()
            val speedMatch = SPEED_PREFIX.find(p)
            val pulseMatch = PULSES_SUFFIX.find(p)
            when {
                p == REVERSE.toString() || p in REVERSE_WORDS -> reverse = true
                p.contains(DOUGH) || p.startsWith("pétrin") || p.startsWith("petrin") ||
                    p.startsWith("interwał") || p.startsWith("interwal") || p.startsWith("ciasto") ||
                    p.startsWith("teig") || p.startsWith("dough") || p.startsWith("espiga") || p.startsWith("amasado") -> dough = true
                p.contains(BLEND) || p.startsWith("mixage") || p.startsWith("miksowanie") ||
                    p.startsWith("pürieren") || p.startsWith("puerieren") || p.startsWith("blend") || p.startsWith("triturar") -> blend = true
                p == "turbo" -> turbo = true
                p == "varoma" -> varoma = true
                p.endsWith("°c") || p.endsWith("° c") ->
                    tempC = p.replace(Regex("°\\s*c$"), "").trim().replace(',', '.').toDoubleOrNull()?.toInt() ?: 0
                speedMatch != null -> {
                    val v = speedMatch.groupValues[1].trim().trimStart(':').trim()
                    if (v.isEmpty() || v.contains(SPOON) || v.startsWith("mijot") ||
                        v.startsWith("łyżk") || v.startsWith("lyzk") || v.startsWith("sanft") ||
                        v.startsWith("soft") || v.startsWith("spoon") || v.startsWith("cuchara")
                    ) spoon = true
                    else {
                        // « vitesse 5-10 » : monter progressivement ; le Smart démarre doucement tout seul.
                        val r = range(v)
                        speed = r?.endInclusive
                        if (r != null && r.start != r.endInclusive) progressive = true
                    }
                }
                pulseMatch != null -> pulses = range(pulseMatch.groupValues[1])?.let { it.start.toInt()..it.endInclusive.toInt() }
                else -> duration(p)?.let { seconds = it }
            }
        }

        fun result(machines: List<StepMachine>, label: String): Conversion {
            val note = if (changes.isEmpty()) "" else tr("Adapté du Thermomix (%s) : %s.", raw, changes.joinToString(" ; "))
            return Conversion(machines, label, note, changes.isNotEmpty())
        }

        val secs = seconds
        val rangeNote = secs?.takeIf { it.first != it.last }?.let { " " + tr("(jusqu'à %s)", fmt(it.last)) }.orEmpty()

        // Turbo : impulsions.
        if (turbo) {
            val n = pulses?.first ?: 1
            if (pulses != null && pulses.first != pulses.last) changes += tr("%d impulsions (jusqu'à %d)", pulses.first, pulses.last)
            val mc = StepMachine(program = StepProgram.TURBO, pulses = n)
            return result(listOf(mc), "Turbo × $n")
        }
        if (secs == null) {
            return Conversion(emptyList(), raw, MANUAL_MARK + " : " + tr("la recette ne donne pas de durée (%s).", raw), true)
        }
        val chosen = secs.first
        if (secs.first != secs.last) changes += tr("durée la plus courte, %s", fmt(secs.first))

        // Pétrin : Malaxer, 2 min par fois, 2 fois d'affilée au plus.
        if (dough) {
            val max = (Limits.MAX_MS_KNEAD / 1000).toInt()
            if (chosen > 2 * max) {
                changes += tr("le Smart malaxe 2 × 2 min au plus d'affilée")
                return result(listOf(StepMachine(StepProgram.KNEAD, max), StepMachine(StepProgram.KNEAD, max)), tr("Malaxer 2 × 2 min") + rangeNote)
            }
            if (chosen > max) {
                changes += tr("en deux fois (2 min au plus par fois)")
                return result(listOf(StepMachine(StepProgram.KNEAD, max), StepMachine(StepProgram.KNEAD, chosen - max)), tr("Malaxer %s en deux fois", fmt(chosen)) + rangeNote)
            }
            return result(listOf(StepMachine(StepProgram.KNEAD, chosen)), tr("Malaxer %s", fmt(chosen)) + rangeNote)
        }

        // Mode mixage du TM6 : programme Mixer du Smart (5 s à 3 min).
        if (blend) {
            changes += tr("programme Mixer du Smart")
            val s = ((chosen + 4) / 5 * 5).coerceIn(5, 180)
            if (s != chosen) changes += tr("durée %s", fmt(s))
            return result(listOf(StepMachine(StepProgram.PUREE, s)), tr("Mixer %s", fmt(s)) + rangeNote)
        }

        // Varoma : programme Vapeur.
        if (varoma) {
            if (reverse || spoon || (speed ?: 1.0) > 1.0) changes += tr("le programme Vapeur remue lui-même doucement")
            return result(listOf(StepMachine(StepProgram.STEAM, chosen, tempC = 120)), fmt(chosen) + "/" + tr("vapeur") + rangeNote)
        }

        // Cuisson ou mixage manuel.
        var t = 0
        if (tempC >= 37) {
            t = TemperatureTable.current.let { table -> table.celsius(table.levelAtMost(tempC)) }
            if (t != tempC) changes += tr("%d °C (graduation du Smart)", t)
        } else if (tempC > 0) changes += tr("sans chauffe (le Smart chauffe à partir de 37 °C)")
        val heated = t > 0
        var sp: Int
        if (spoon) {
            sp = 1
            if (!reverse) changes += tr("vitesse 1 en sens inverse à la place de la vitesse mijotage")
            reverse = true
        } else {
            val v = speed ?: 0.0
            sp = if (v % 1.0 != 0.0) (if (heated) floor(v) else ceil(v)).toInt() else v.toInt()
            if (v % 1.0 != 0.0) changes += tr("vitesse %d (pas de demi-vitesse)", sp)
        }
        if (progressive) changes += tr("vitesse %d directement (montée progressive au Thermomix)", sp)
        if (sp <= 0) return Conversion(emptyList(), raw, MANUAL_MARK + " : " + tr("vitesse non précisée (%s).", raw), true)
        if (heated && sp > Limits.MAX_SPEED_HEATED) {
            sp = Limits.MAX_SPEED_HEATED
            changes += tr("vitesse %d au plus en chauffe", Limits.MAX_SPEED_HEATED)
        }
        if (reverse && sp > Limits.MAX_SPEED_REVERSE) {
            sp = Limits.MAX_SPEED_REVERSE
            changes += tr("vitesse %d au plus en sens inverse", Limits.MAX_SPEED_REVERSE)
        }
        val accessory = if (whisk) Accessory.WHISK else Accessory.BLADE
        if (whisk && sp > Accessory.WHISK.maxSpeed) {
            sp = Accessory.WHISK.maxSpeed
            changes += tr("vitesse %d au plus avec le fouet", Accessory.WHISK.maxSpeed)
        }
        var dur = chosen
        if (sp > 6 && dur > 600) {
            dur = 600
            changes += tr("10 min au plus au-delà de la vitesse 6")
        }
        if (dur < 1) dur = 1
        val label = buildString {
            append(fmt(dur))
            if (heated) append("/").append(t).append(" °C")
            if (reverse) append("/").append(tr("sens inverse"))
            append("/").append(tr("vitesse %d", sp))
            append(rangeNote)
        }
        return result(listOf(StepMachine(StepProgram.MANUAL, dur, sp, t, reverse, accessory)), label)
    }

    private fun range(s: String): ClosedFloatingPointRange<Double>? {
        val p = s.trim().replace(',', '.').split('-').map { it.trim().toDoubleOrNull() }
        if (p.isEmpty() || p.any { it == null }) return null
        return p.first()!!..p.last()!!
    }

    /** « 15-30 sec », « 1 min 30 sec », « 25-30 min », « 1 h 30 min », « 0.5 sec », « 15 sek. », « 1 godz. 20 min ». */
    fun duration(s: String): IntRange? {
        val t = s.lowercase().replace(',', '.').trim()
        val m = Regex("^(?:(\\d+(?:\\.\\d+)?)\\s*-\\s*)?(\\d+(?:\\.\\d+)?)\\s*(godz\\.?|std\\.?|min\\.?|sec\\.?|sek\\.?|seg\\.?|hr?|s\\.?)(?=\\s|$)(?:\\s*(\\d+)\\s*(min\\.?|sec\\.?|sek\\.?|seg\\.?|s\\.?)(?=\\s|$))?$").find(t) ?: return null
        fun unit(u: String) = when {
            u.startsWith("h") || u.startsWith("godz") || u.startsWith("std") -> 3600.0
            u.startsWith("min") -> 60.0
            else -> 1.0
        }
        val u = unit(m.groupValues[3])
        val extra = m.groupValues[4].toIntOrNull()?.let { it * unit(m.groupValues[5]) } ?: 0.0
        val hi = m.groupValues[2].toDouble() * u + extra
        val lo = m.groupValues[1].toDoubleOrNull()?.let { it * u + extra } ?: hi
        return maxOf(1, Math.round(lo).toInt())..maxOf(1, Math.round(hi).toInt())
    }

    fun fmt(seconds: Int): String = when {
        seconds < 60 -> "$seconds s"
        seconds % 3600 == 0 -> "${seconds / 3600} h"
        seconds >= 3600 -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
        seconds % 60 == 0 -> "${seconds / 60} min"
        else -> "${seconds / 60} min ${seconds % 60} s"
    }

    // ------------------------------------------------------------------ ingrédients et divers

    private val UNITS = listOf(
        "c. à soupe", "c. à café", "c.à.s.", "c.à.c.", "cuil. à soupe", "cuil. à café",
        "łyżeczki", "łyżeczka", "łyżeczek", "łyżki", "łyżka", "łyżek",
        "szczypty", "szczypta", "ząbków", "ząbki", "ząbek", "plastry", "plaster", "opakowania", "opakowanie",
        "el", "tl", "stück", "tbsp", "tsp",
        "kg", "g", "ml", "cl", "dl", "l", "pincées", "pincée", "gousses", "gousse", "brins", "brin",
        "tranches", "tranche", "feuilles", "feuille", "boîtes", "boîte", "sachets", "sachet", "filet", "noix", "botte",
    )

    fun ingredient(line: String): Ingredient {
        val m = Regex("^((?:\\d+(?:[.,]\\d+)?|[½¼¾⅓⅔])(?:\\s*[½¼¾⅓⅔])?(?:\\s*-\\s*(?:\\d+(?:[.,]\\d+)?|[½¼¾]))?)\\s+(.*)$").find(line.trim())
            ?: return Ingredient(name = line.trim())
        val qty = m.groupValues[1].replace(Regex("\\s+"), " ")
        var rest = m.groupValues[2].trim()
        var unit = ""
        for (u in UNITS) {
            if (rest.startsWith("$u ") || rest == u) {
                unit = u
                rest = rest.removePrefix(u).trim()
                // « 1 c. à café rase de sel » : l'adjectif reste avec l'unité.
                val adj = Regex("^(rases?|bombées?)\\b\\s*").find(rest)
                if (adj != null) {
                    unit += " " + adj.groupValues[1]
                    rest = rest.substring(adj.range.last + 1).trim()
                }
                break
            }
        }
        if (unit.isNotEmpty()) {
            rest = when {
                rest.startsWith("de ") -> rest.removePrefix("de ")
                rest.startsWith("d'") || rest.startsWith("d’") -> rest.substring(2)
                else -> rest
            }
        }
        return Ingredient(qty, unit, rest.trim())
    }

    fun servings(yield: String?): Int {
        val m = Regex("^(\\d+)\\s*(?:portions?|parts?|personnes?|pièces?|porcj[aei]|sztuk[ai]?|szt\\.?|Portionen?|servings?|raciones?)", RegexOption.IGNORE_CASE).find(yield.orEmpty().trim()) ?: return 0
        return m.groupValues[1].toIntOrNull() ?: 0
    }

    /** Durée ISO 8601 (« PT1H20M ») en minutes. */
    fun minutes(iso: String?): Int {
        val m = Regex("^P(?:\\d+D)?T?(?:(\\d+)H)?(?:(\\d+)M)?").find(iso.orEmpty().trim()) ?: return 0
        return (m.groupValues[1].toIntOrNull() ?: 0) * 60 + (m.groupValues[2].toIntOrNull() ?: 0)
    }

    private val ENTITIES = mapOf(
        "&nbsp;" to " ", "&amp;" to "&", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&apos;" to "'",
        "&frac12;" to "½", "&frac14;" to "¼", "&frac34;" to "¾", "&deg;" to "°", "&eacute;" to "é", "&egrave;" to "è",
        "&agrave;" to "à", "&ccedil;" to "ç", "&oelig;" to "œ", "&hellip;" to "…", "&rsquo;" to "’", "&laquo;" to "«", "&raquo;" to "»",
    )

    /** Texte sans balises ni entités HTML, espaces simplifiés. */
    fun clean(html: String): String {
        var s = html.replace(Regex("<[^>]+>"), "")
        for ((k, v) in ENTITIES) s = s.replace(k, v)
        s = Regex("&#(\\d+);").replace(s) { it.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: "" }
        // « 1 ½ » sans espace insécable bizarre, et ½ collé : « 1 ½ c. à café ».
        return s.replace(' ', ' ').replace(Regex("\\s+"), " ").trim()
    }
}
