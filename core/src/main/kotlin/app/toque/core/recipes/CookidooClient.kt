package app.toque.core.recipes

import app.toque.core.i18n.tr
import app.toque.core.i18n.trKey
import app.toque.core.json.Json
import app.toque.core.json.double
import app.toque.core.json.int
import app.toque.core.json.list
import app.toque.core.json.obj
import app.toque.core.json.str
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

enum class CookidooRegion(
    val code: String,
    val countryCode: String,
    val language: String,
    val baseUrl: String,
    val label: String,
) {
    PL("pl", "pl", "pl", "https://cookidoo.pl", "Polska (cookidoo.pl)"),
    FR("fr", "fr", "fr-FR", "https://cookidoo.fr", "France (cookidoo.fr)"),
    DE("de", "de", "de-DE", "https://cookidoo.de", "Deutschland (cookidoo.de)"),
    ES("es", "es", "es-ES", "https://cookidoo.es", "España (cookidoo.es)"),
    GB("gb", "gb", "en-GB", "https://cookidoo.co.uk", "UK (cookidoo.co.uk)"),
    US("us", "us", "en-US", "https://cookidoo.thermomix.com", "USA (cookidoo.thermomix.com)"),
    CH_DE("ch_de", "ch", "de-CH", "https://cookidoo.ch", "Schweiz DE (cookidoo.ch)"),
    CH_FR("ch_fr", "ch", "fr-CH", "https://cookidoo.ch", "Suisse FR (cookidoo.ch)"),
    AT("at", "at", "de-AT", "https://cookidoo.at", "Österreich (cookidoo.at)"),
    IT("it", "it", "it-IT", "https://cookidoo.it", "Italia (cookidoo.it)");

    val searchLocale: String get() = language.substringBefore('-')

    companion object {
        fun of(code: String?): CookidooRegion? = values().firstOrNull { it.code == code }

        fun defaultForLanguage(langCode: String): CookidooRegion = when (langCode.lowercase().substringBefore('-')) {
            "pl" -> PL
            "fr" -> FR
            "de" -> DE
            "es" -> ES
            else -> GB
        }
    }
}

data class CookidooTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
)

enum class CookidooSort(val apiValue: String?, val labelKey: String) {
    RELEVANCE(null, trKey("Pertinence")),
    NEWEST("publishedAt", trKey("Les plus récentes")),
    TITLE("title", trKey("Nom")),
    TOTAL_TIME("totalTime", trKey("Temps total le plus court")),
    PREP_TIME("preparationTime", trKey("Temps de prép. le plus court")),
    RATING("rating", trKey("Les mieux notées"));
}

enum class CookidooCategory(val id: String, val labelKey: String) {
    STARTERS("VrkNavCategory-RPF-001", trKey("Entrées et salades")),
    SOUPS("VrkNavCategory-RPF-002", trKey("Soupes")),
    PASTA_RICE("VrkNavCategory-RPF-003", trKey("Pâtes et riz")),
    MAIN_MEAT("VrkNavCategory-RPF-004", trKey("Plats principaux – viande")),
    MAIN_FISH("VrkNavCategory-RPF-005", trKey("Plats principaux – poisson")),
    MAIN_VEG("VrkNavCategory-RPF-006", trKey("Plats principaux – végétarien")),
    MAIN_OTHER("VrkNavCategory-RPF-007", trKey("Plats principaux – autres")),
    SIDES("VrkNavCategory-RPF-008", trKey("Accompagnements")),
    SAUCES_SWEET("VrkNavCategory-RPF-009", trKey("Sauces, dips et pâtes à tartiner – sucrés")),
    DESSERTS("VrkNavCategory-RPF-011", trKey("Desserts et douceurs")),
    BAKING_SAVOURY("VrkNavCategory-RPF-012", trKey("Boulangerie salée")),
    BAKING_SWEET("VrkNavCategory-RPF-013", trKey("Pâtisserie")),
    BREADS("VrkNavCategory-RPF-014", trKey("Pains et petits pains")),
    DRINKS("VrkNavCategory-RPF-015", trKey("Boissons")),
    BASICS("VrkNavCategory-RPF-016", trKey("Recettes de base")),
    BABY_FOOD("VrkNavCategory-RPF-017", trKey("Aliments pour bébés")),
    SAUCES_SAVOURY("VrkNavCategory-RPF-018", trKey("Sauces, dips et pâtes à tartiner – salés")),
    BREAKFAST("VrkNavCategory-RPF-019", trKey("Petits-déjeuners")),
    SNACKS("VrkNavCategory-RPF-020", trKey("En-cas")),
    MENUS("VrkNavigationCategory-rpf-000001303095", trKey("Menus et plus"));
}

data class CookidooHit(
    val id: String,
    val title: String,
    val totalSeconds: Int,
    val thumbnailUrl: String?,
    val imageUrl: String?,
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
)

data class CookidooSearchFilter(
    val query: String = "",
    val sortBy: CookidooSort = CookidooSort.RELEVANCE,
    val categories: Set<String> = emptySet(),
    val difficulty: String? = null,                    // "easy", "medium", "advanced"
    val maxTotalMinutes: Int? = null,                  // 15, 30, 45 -> totalTime in seconds
    val maxPrepMinutes: Int? = null,                   // 15, 30, 45 -> preparationTime in seconds
    val portions: Int? = null,                         // 1, 2, 4, 6, 8 (8 means 8+)
    val ratings: Set<Int> = emptySet(),                // subset of 1..5
    val topRated: Boolean = false,                     // convenience shortcut when ratings empty -> "5,4"
    val ingredients: List<String> = emptyList(),
    val excludeIngredients: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val languageOnly: Boolean = true,
    val page: Int = 0,
    val pageSize: Int = 40,
)

data class CookidooSearchPage(
    val hits: List<CookidooHit>,
    val total: Int,
    val hasMore: Boolean = false,
)

data class CookidooCollection(
    val id: String,
    val title: String,
    val recipeIds: List<String>,
    val description: String = "",
    val coverUrl: String? = null,
    val recipes: List<CookidooHit> = emptyList(),
    val isCustom: Boolean = false,
)

data class CookidooCollectionPage(
    val collections: List<CookidooCollection>,
    val total: Int,
    val hasMore: Boolean = false,
)

class CookidooException(message: String, val authError: Boolean = false) : IOException(message)

/**
 * Pure-JVM client for Vorwerk Cookidoo (OAuth2 Authorization Code + PKCE public client,
 * mirroring miaucl/cookidoo-api). Compatible with Android minSdk 23 (no java.util.Base64 / java.time).
 */
class CookidooClient(
    val region: CookidooRegion,
    initialTokens: CookidooTokens? = null,
    private val onTokensUpdated: (CookidooTokens) -> Unit = {},
) {
    @Volatile
    var tokens: CookidooTokens? = initialTokens
        private set

    @Volatile
    private var tokenEndpointCache: String? = null
    @Volatile
    private var authEndpointCache: String? = null

    fun login(email: String, password: String): CookidooTokens {
        val (authEndpoint, tokenEndpoint) = discoverOidc()
        val (verifier, challenge) = pkcePair()
        val state = base64UrlNoPad(randomBytes(12))
        val cookies = LinkedHashMap<String, String>()

        val authUrl = buildString {
            append(authEndpoint)
            append(if (authEndpoint.contains('?')) '&' else '?')
            append(formEncode(linkedMapOf(
                "response_type" to "code",
                "client_id" to OAUTH_CLIENT_ID,
                "redirect_uri" to OAUTH_REDIRECT_URI,
                "market" to region.countryCode,
                "scope" to OAUTH_SCOPE,
                "state" to state,
                "code_challenge" to challenge,
                "code_challenge_method" to "S256",
                "ui_locales" to region.language,
            )))
        }

        // Step 1: GET authorize endpoint, following redirects within CIAM while collecting cookies
        val loginPage = followForHtml(authUrl, cookies)
        val requestId = extractRequestId(loginPage)
            ?: throw CookidooException(tr("Impossible de lire le formulaire de connexion Cookidoo"), authError = true)

        // Step 2: POST credentials to CIAM login-srv and capture authorization code from redirect
        val code = submitCredentials(requestId, email, password, state, cookies)

        // Step 3: Exchange authorization code + PKCE verifier for access/refresh tokens
        val newTokens = exchangeTokens(
            tokenEndpoint,
            linkedMapOf(
                "grant_type" to "authorization_code",
                "code" to code,
                "redirect_uri" to OAUTH_REDIRECT_URI,
                "code_verifier" to verifier,
                "client_id" to OAUTH_CLIENT_ID,
            ),
        )
        applyTokens(newTokens)
        return newTokens
    }

    @Synchronized
    fun refresh(): CookidooTokens {
        val current = tokens ?: throw CookidooException(tr("Non connecté à Cookidoo"), authError = true)
        if (current.refreshToken.isBlank()) throw CookidooException(tr("Session Cookidoo expirée"), authError = true)
        val (_, tokenEndpoint) = discoverOidc()
        val newTokens = exchangeTokens(
            tokenEndpoint,
            linkedMapOf(
                "grant_type" to "refresh_token",
                "refresh_token" to current.refreshToken,
                "client_id" to OAUTH_CLIENT_ID,
            ),
            fallbackRefresh = current.refreshToken,
        )
        applyTokens(newTokens)
        return newTokens
    }

    fun getUserName(): String? = try {
        val json = requestJson("${region.baseUrl}/community/profile/${region.language}")
        val m = json as? Map<*, *> ?: return null
        val o = m.obj()
        o.str("username")?.takeIf { it.isNotBlank() }
            ?: o.str("displayName")?.takeIf { it.isNotBlank() }
            ?: o.str("nickname")?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    fun searchRecipes(filter: CookidooSearchFilter): CookidooSearchPage {
        val params = buildSearchParams(filter, region)
        val q = formEncode(params)
        val url = "${region.baseUrl}/search/${region.searchLocale}?$q"
        val json = requestJson(url) as? Map<*, *> ?: return CookidooSearchPage(emptyList(), 0, false)
        return parseSearchPage(json.obj(), page = filter.page, pageSize = filter.pageSize)
    }

    fun searchRecipes(query: String, page: Int = 0, pageSize: Int = 20): CookidooSearchPage =
        searchRecipes(CookidooSearchFilter(query = query, page = page, pageSize = pageSize))

    fun getRecipeDetails(id: String): Cookidoo.ApiRecipeResult {
        val url = "${region.baseUrl}/recipes/recipe/${region.language}/${encPath(id)}"
        val json = requestJson(url) as? Map<*, *>
            ?: throw CookidooException(tr("Recette Cookidoo introuvable"))
        return Cookidoo.parseApiRecipe(json.obj())
            ?: throw CookidooException(tr("Recette Cookidoo illisible"))
    }

    fun searchCollections(
        query: String = "",
        languageOnly: Boolean = true,
        sortBy: CookidooSort = CookidooSort.RELEVANCE,
        page: Int = 0,
        limit: Int = 40,
    ): CookidooCollectionPage {
        val params = buildCollectionSearchParams(query, languageOnly, page, limit, region, sortBy)
        val q = formEncode(params)
        val url = "${region.baseUrl}/search/${region.searchLocale}?$q"
        val json = requestJson(url) as? Map<*, *> ?: return CookidooCollectionPage(emptyList(), 0, false)
        return parseCollectionSearchPage(json.obj(), page = page, limit = limit)
    }

    fun suggestIngredients(query: String, limit: Int = 8): List<String> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        val qs = formEncode(linkedMapOf(
            "query" to q,
            "language" to region.searchLocale,
            "limit" to limit.coerceIn(1, 20).toString(),
        ))
        val url = "${region.baseUrl}/search/api/ingredients?$qs"
        val json = requestJson(url) as? Map<*, *> ?: return emptyList()
        return parseIngredientSuggestions(json.obj())
    }

    fun getCollectionDetails(collectionId: String): CookidooCollection {
        val url = "${region.baseUrl}/collection/${region.language}/p/${encPath(collectionId)}"
        val json = requestJson(url) as? Map<*, *>
            ?: throw CookidooException(tr("Collection Cookidoo introuvable"))
        return parseCollectionDetail(json.obj())
            ?: throw CookidooException(tr("Collection Cookidoo illisible"))
    }

    fun getManagedCollections(): List<CookidooCollection> =
        fetchCollections("managed-list", "managedlists", MANAGED_COLLECTIONS_ACCEPT)

    fun getCustomCollections(): List<CookidooCollection> =
        fetchCollections("custom-list", "customlists", CUSTOM_COLLECTIONS_ACCEPT)

    fun listCustomRecipes(): List<Cookidoo.ApiRecipeResult> {
        val json = requestJson(
            "${region.baseUrl}/created-recipes/${region.language}",
            accept = CUSTOM_RECIPES_ACCEPT,
        ) as? Map<*, *> ?: return emptyList()
        val out = ArrayList<Cookidoo.ApiRecipeResult>()
        for (item in json.obj()["items"].list()) {
            val m = item.obj()
            val parsed = Cookidoo.parseCustomApiRecipe(m)
            if (parsed != null && parsed.recipe.steps.isNotEmpty()) {
                out += parsed
            } else {
                val id = m.str("recipeId") ?: m.str("id") ?: continue
                try {
                    out += getCustomRecipe(id)
                } catch (_: Exception) {
                    if (parsed != null) out += parsed
                }
            }
        }
        return out
    }

    fun getCustomRecipe(id: String): Cookidoo.ApiRecipeResult {
        val url = "${region.baseUrl}/created-recipes/${region.language}/${encPath(id)}"
        val json = requestJson(url, accept = CUSTOM_RECIPES_ACCEPT) as? Map<*, *>
            ?: throw CookidooException(tr("Recette Cookidoo introuvable"))
        return Cookidoo.parseCustomApiRecipe(json.obj())
            ?: throw CookidooException(tr("Recette Cookidoo illisible"))
    }

    /** Returns Pair(catalogueRecipeIds, customRecipeIds) for the week containing [isoDate] (yyyy-MM-dd). */
    fun getCalendarWeekIds(isoDate: String): Pair<List<String>, List<String>> {
        val url = "${region.baseUrl}/planning/${region.language}/api/my-week/${encPath(isoDate)}"
        val json = requestJson(url) as? Map<*, *> ?: return emptyList<String>() to emptyList()
        return parseCalendarWeek(json.obj())
    }

    /** Returns deduplicated recipe hits planned for the week containing [isoDate] (yyyy-MM-dd). */
    fun getCalendarWeekHits(isoDate: String): List<CookidooHit> {
        val url = "${region.baseUrl}/planning/${region.language}/api/my-week/${encPath(isoDate)}"
        val json = requestJson(url) as? Map<*, *> ?: return emptyList()
        return parseCalendarWeekHits(json.obj())
    }

    fun downloadBytes(url: String, maxBytes: Int = 8 * 1024 * 1024): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 25_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", BROWSER_UA)
            if (c.responseCode != 200) throw CookidooException(tr("réponse %d du serveur", c.responseCode))
            return readStream(c, maxBytes)
        } finally {
            c.disconnect()
        }
    }

    // ------------------------------------------------------------------ private HTTP & OAuth2

    private fun fetchCollections(path: String, listKey: String, accept: String): List<CookidooCollection> {
        val out = ArrayList<CookidooCollection>()
        var page = 0
        var totalPages = 1
        while (page < totalPages && page < 20) {
            val url = "${region.baseUrl}/organize/${region.language}/api/$path?page=$page"
            val json = (requestJson(url, accept = accept) as? Map<*, *>)?.obj() ?: break
            val pageObj = (json["page"] as? Map<*, *>)?.obj()
            if (pageObj != null) {
                totalPages = (pageObj.int("totalPages") ?: 1).coerceAtLeast(1)
            }
            out += parseCollections(json, listKey)
            page++
        }
        return out
    }

    private fun applyTokens(t: CookidooTokens) {
        tokens = t
        try {
            onTokensUpdated(t)
        } catch (_: Exception) {
        }
    }

    private fun ensureValidAccessToken(): String {
        val cur = tokens ?: throw CookidooException(tr("Non connecté à Cookidoo"), authError = true)
        if (System.currentTimeMillis() >= cur.expiresAtMs - TOKEN_EXPIRY_MARGIN_MS) {
            return refresh().accessToken
        }
        return cur.accessToken
    }

    private fun requestJson(url: String, accept: String = "application/json", retried: Boolean = false): Any? {
        val token = ensureValidAccessToken()
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("Accept", accept)
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("User-Agent", BROWSER_UA)
            val code = c.responseCode
            if (code == 401 && !retried) {
                c.disconnect()
                refresh()
                return requestJson(url, accept, retried = true)
            }
            if (code == 401 || code == 403) {
                throw CookidooException(tr("Session Cookidoo expirée"), authError = true)
            }
            if (code !in 200..299) {
                throw CookidooException(tr("réponse %d du serveur", code))
            }
            val body = String(readStream(c, 6 * 1024 * 1024), Charsets.UTF_8)
            return if (body.isBlank()) null else Json.parse(body)
        } finally {
            c.disconnect()
        }
    }

    private fun discoverOidc(): Pair<String, String> {
        val a = authEndpointCache
        val t = tokenEndpointCache
        if (a != null && t != null) return a to t
        val c = URL(OIDC_DISCOVERY_URL).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("User-Agent", BROWSER_UA)
            if (c.responseCode != 200) throw CookidooException(tr("réponse %d du serveur", c.responseCode))
            val body = String(readStream(c, 256 * 1024), Charsets.UTF_8)
            val obj = (Json.parse(body) as? Map<*, *>)?.obj()
                ?: throw CookidooException(tr("Réponse d'authentification invalide"))
            val auth = obj.str("authorization_endpoint")
            val tok = obj.str("token_endpoint")
            if (auth.isNullOrBlank() || tok.isNullOrBlank()) {
                throw CookidooException(tr("Réponse d'authentification invalide"))
            }
            authEndpointCache = auth
            tokenEndpointCache = tok
            return auth to tok
        } finally {
            c.disconnect()
        }
    }

    private fun followForHtml(startUrl: String, cookies: MutableMap<String, String>): String {
        var url = startUrl
        repeat(10) {
            val parsed = URL(url)
            val c = parsed.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.setRequestProperty("User-Agent", BROWSER_UA)
                c.setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*")
                if (parsed.host.equals(CIAM_HOST, ignoreCase = true) && cookies.isNotEmpty()) {
                    c.setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                }
                val code = c.responseCode
                if (parsed.host.equals(CIAM_HOST, ignoreCase = true)) storeCookies(c, cookies)
                val loc = c.getHeaderField("Location")
                if (code in listOf(301, 302, 303, 307, 308) && !loc.isNullOrBlank()) {
                    url = URL(parsed, loc).toString()
                    return@repeat
                }
                if (code !in 200..299) {
                    throw CookidooException(tr("réponse %d du serveur", code), authError = code == 401 || code == 403)
                }
                return String(readStream(c, 512 * 1024), Charsets.UTF_8)
            } finally {
                c.disconnect()
            }
        }
        throw CookidooException(tr("Impossible de lire le formulaire de connexion Cookidoo"), authError = true)
    }

    private fun submitCredentials(
        requestId: String,
        email: String,
        password: String,
        expectedState: String,
        cookies: MutableMap<String, String>,
    ): String {
        var url = CIAM_LOGIN_SRV_URL
        var method = "POST"
        var body: ByteArray? = formEncode(linkedMapOf(
            "requestId" to requestId,
            "username" to email,
            "password" to password,
        )).toByteArray(Charsets.UTF_8)

        repeat(10) {
            val parsed = URL(url)
            if (!parsed.host.equals(CIAM_HOST, ignoreCase = true)) {
                throw CookidooException(tr("Redirection d'authentification refusée"), authError = true)
            }
            val c = parsed.openConnection() as HttpURLConnection
            try {
                c.instanceFollowRedirects = false
                c.connectTimeout = 15_000
                c.readTimeout = 20_000
                c.requestMethod = method
                c.setRequestProperty("User-Agent", BROWSER_UA)
                if (cookies.isNotEmpty()) {
                    c.setRequestProperty("Cookie", cookies.entries.joinToString("; ") { "${it.key}=${it.value}" })
                }
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                    c.outputStream.use { it.write(body!!) }
                }
                val code = c.responseCode
                storeCookies(c, cookies)
                val loc = c.getHeaderField("Location")
                if (code in listOf(301, 302, 303, 307, 308) && !loc.isNullOrBlank()) {
                    if (loc.startsWith(OAUTH_REDIRECT_URI)) {
                        return extractCodeFromRedirect(loc, expectedState)
                            ?: throw CookidooException(tr("Identifiants Cookidoo refusés"), authError = true)
                    }
                    url = URL(parsed, loc).toString()
                    method = "GET"
                    body = null
                    return@repeat
                }
                throw CookidooException(tr("Identifiants Cookidoo refusés"), authError = true)
            } finally {
                c.disconnect()
            }
        }
        throw CookidooException(tr("Identifiants Cookidoo refusés"), authError = true)
    }

    private fun exchangeTokens(
        tokenEndpoint: String,
        params: Map<String, String>,
        fallbackRefresh: String = "",
    ): CookidooTokens {
        val c = URL(tokenEndpoint).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.setRequestProperty("User-Agent", BROWSER_UA)
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            c.outputStream.use { it.write(formEncode(params).toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            if (code !in 200..299) {
                throw CookidooException(tr("Session Cookidoo expirée"), authError = true)
            }
            val obj = (Json.parse(String(readStream(c, 256 * 1024), Charsets.UTF_8)) as? Map<*, *>)?.obj()
                ?: throw CookidooException(tr("Réponse d'authentification invalide"), authError = true)
            val access = obj.str("access_token").orEmpty()
            val refresh = obj.str("refresh_token").orEmpty().ifBlank { fallbackRefresh }
            val expiresIn = obj.int("expires_in")?.takeIf { it > 0 } ?: 43200
            if (access.isBlank()) throw CookidooException(tr("Réponse d'authentification invalide"), authError = true)
            return CookidooTokens(access, refresh, System.currentTimeMillis() + expiresIn * 1000L)
        } finally {
            c.disconnect()
        }
    }

    private fun storeCookies(c: HttpURLConnection, jar: MutableMap<String, String>) {
        val headers = c.headerFields ?: return
        for ((k, values) in headers) {
            if (k != null && k.equals("Set-Cookie", ignoreCase = true)) {
                for (raw in values) {
                    val pair = raw.substringBefore(';').trim()
                    val idx = pair.indexOf('=')
                    if (idx > 0) jar[pair.substring(0, idx).trim()] = pair.substring(idx + 1).trim()
                }
            }
        }
    }

    private fun readStream(c: HttpURLConnection, maxBytes: Int): ByteArray {
        val stream = c.inputStream ?: return ByteArray(0)
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > maxBytes) throw CookidooException(tr("réponse trop grande"))
            }
            return out.toByteArray()
        }
    }

    private fun formEncode(params: Map<String, String>): String =
        params.entries.joinToString("&") { "${URLEncoder.encode(it.key, "UTF-8")}=${URLEncoder.encode(it.value, "UTF-8")}" }

    private fun encPath(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    companion object {
        const val CIAM_HOST = "ciam.prod.cookidoo.vorwerk-digital.com"
        const val CIAM_BASE_URL = "https://$CIAM_HOST"
        const val CIAM_LOGIN_SRV_URL = "$CIAM_BASE_URL/login-srv/login"
        const val OIDC_DISCOVERY_URL = "$CIAM_BASE_URL/.well-known/openid-configuration"
        const val OAUTH_CLIENT_ID = "mobile-android"
        const val OAUTH_REDIRECT_URI = "com.vorwerk.cookidoo://code-grant"
        const val OAUTH_SCOPE = "openid profile email offline offline_access"
        private const val TOKEN_EXPIRY_MARGIN_MS = 300_000L
        private const val BROWSER_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/125.0.0.0 Safari/537.36"
        private const val MANAGED_COLLECTIONS_ACCEPT = "application/vnd.vorwerk.organize.managed-list.mobile+json"
        private const val CUSTOM_COLLECTIONS_ACCEPT = "application/vnd.vorwerk.organize.custom-list.mobile+json"
        private const val CUSTOM_RECIPES_ACCEPT = "application/vnd.vorwerk.customer-recipe.full+json"

        private val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val REQ_ID_1 = Regex("""<input[^>]*name=["']requestId["'][^>]*value=["']([^"']+)["']""")
        private val REQ_ID_2 = Regex("""<input[^>]*value=["']([0-9a-f-]{36})["'][^>]*name=["']requestId["']""")
        private val random = SecureRandom()

        private fun randomBytes(n: Int): ByteArray = ByteArray(n).also { random.nextBytes(it) }

        fun base64UrlNoPad(bytes: ByteArray): String {
            val sb = StringBuilder((bytes.size * 4 + 2) / 3)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val has1 = i + 1 < bytes.size
                val has2 = i + 2 < bytes.size
                val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
                val triple = (b0 shl 16) or (b1 shl 8) or b2
                sb.append(B64[(triple ushr 18) and 0x3F])
                sb.append(B64[(triple ushr 12) and 0x3F])
                if (has1) sb.append(B64[(triple ushr 6) and 0x3F])
                if (has2) sb.append(B64[triple and 0x3F])
                i += 3
            }
            return sb.toString()
        }

        fun pkcePair(): Pair<String, String> {
            val verifier = base64UrlNoPad(randomBytes(48))
            val challenge = base64UrlNoPad(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
            return verifier to challenge
        }

        fun extractRequestId(html: String): String? =
            (REQ_ID_1.find(html) ?: REQ_ID_2.find(html))?.groupValues?.get(1)

        fun extractCodeFromRedirect(location: String, expectedState: String): String? {
            if (!location.startsWith(OAUTH_REDIRECT_URI)) return null
            val q = location.substringAfter('?', "")
            if (q.isEmpty()) return null
            val params = LinkedHashMap<String, String>()
            for (part in q.split('&')) {
                val idx = part.indexOf('=')
                if (idx <= 0) continue
                val k = URLDecoder.decode(part.substring(0, idx), "UTF-8")
                val v = URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                params[k] = v
            }
            if (params["state"] != expectedState) return null
            return params["code"]?.takeIf { it.isNotBlank() }
        }

        fun buildSearchParams(filter: CookidooSearchFilter, region: CookidooRegion): Map<String, String> {
            val params = LinkedHashMap<String, String>()
            val q = filter.query.trim()
            if (q.isNotEmpty()) params["query"] = q
            if (filter.languageOnly) {
                params["countries"] = region.countryCode
                params["languages"] = region.searchLocale
            }
            filter.sortBy.apiValue?.let { params["sortby"] = it }
            if (filter.categories.isNotEmpty()) {
                params["categories"] = filter.categories.joinToString(",")
            }
            filter.difficulty?.takeIf { it.isNotBlank() }?.let { params["difficulty"] = it }
            filter.maxTotalMinutes?.takeIf { it > 0 }?.let { params["totalTime"] = (it * 60).toString() }
            filter.maxPrepMinutes?.takeIf { it > 0 }?.let { params["preparationTime"] = (it * 60).toString() }
            filter.portions?.takeIf { it > 0 }?.let { params["portions"] = it.toString() }
            val ratingValues = filter.ratings.filter { it in 1..5 }.sortedDescending()
            if (ratingValues.isNotEmpty()) params["ratings"] = ratingValues.joinToString(",")
            else if (filter.topRated) params["ratings"] = "5,4"
            val inc = filter.ingredients.map { it.trim() }.filter { it.isNotEmpty() }
            if (inc.isNotEmpty()) params["ingredients"] = inc.joinToString(",")
            val exc = filter.excludeIngredients.map { it.trim() }.filter { it.isNotEmpty() }
            if (exc.isNotEmpty()) params["excludeIngredients"] = exc.joinToString(",")
            val tgs = filter.tags.map { it.trim() }.filter { it.isNotEmpty() }
            if (tgs.isNotEmpty()) params["tags"] = tgs.joinToString(",")
            params["page"] = filter.page.coerceAtLeast(0).toString()
            params["limit"] = filter.pageSize.coerceAtLeast(1).toString()
            return params
        }

        fun buildCollectionSearchParams(
            query: String,
            languageOnly: Boolean,
            page: Int,
            limit: Int,
            region: CookidooRegion,
            sortBy: CookidooSort = CookidooSort.RELEVANCE,
        ): Map<String, String> {
            val params = LinkedHashMap<String, String>()
            params["context"] = "collections"
            val q = query.trim()
            if (q.isNotEmpty()) params["query"] = q
            if (languageOnly) {
                params["countries"] = region.countryCode
                params["languages"] = region.searchLocale
            }
            sortBy.apiValue?.let { params["sortby"] = it }
            params["page"] = page.coerceAtLeast(0).toString()
            params["limit"] = limit.coerceAtLeast(1).toString()
            return params
        }

        fun parseIngredientSuggestions(m: Map<String, Any?>): List<String> =
            m["ingredients"].list()
                .mapNotNull { (it as? Map<*, *>)?.obj()?.str("title")?.trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        private fun parseSeconds(raw: Any?): Int = when (raw) {
            is Number -> raw.toDouble().toInt().coerceAtLeast(0)
            is String -> raw.trim().toDoubleOrNull()?.toInt()?.coerceAtLeast(0) ?: 0
            else -> 0
        }

        private fun imageFromAssetsObject(assetsObj: Map<String, Any?>?, thumbnail: Boolean): String? {
            if (assetsObj == null) return null
            val images = (assetsObj["images"] as? Map<*, *>)?.obj() ?: assetsObj
            val raw = images.str("landscape")?.takeIf { it.isNotBlank() }
                ?: images.str("square")?.takeIf { it.isNotBlank() }
                ?: images.str("portrait")?.takeIf { it.isNotBlank() }
                ?: return null
            val transform = if (thumbnail) "t_web_shared_recipe_221x240" else "t_web_rdp_recipe_584x480_1_5x"
            return raw.replace("{transformation}", transform)
        }

        private fun imageFromString(raw: String?, thumbnail: Boolean): String? {
            if (raw.isNullOrBlank()) return null
            val transform = if (thumbnail) "t_web_shared_recipe_221x240" else "t_web_rdp_recipe_584x480_1_5x"
            return raw.replace("{transformation}", transform)
        }

        private fun parseHit(o: Map<String, Any?>): CookidooHit? {
            val id = o.str("id").orEmpty()
            val title = Cookidoo.clean(o.str("title") ?: o.str("name").orEmpty())
            if (id.isEmpty() || title.isEmpty()) return null
            val totalSeconds = parseSeconds(o["totalTime"]).takeIf { it > 0 }
                ?: o["times"].list().firstOrNull { it.obj().str("type") == "totalTime" }
                    ?.let { parseSeconds((it.obj()["quantity"] as? Map<*, *>)?.obj()?.get("value")) }
                ?: 0
            val descAssets = o["descriptiveAssets"].list()
            val assetsObj = (o["assets"] as? Map<*, *>)?.obj()
            val directImage = o.str("image")
            val thumb = Cookidoo.imageUrlFromAssets(descAssets, thumbnail = true)
                ?: imageFromAssetsObject(assetsObj, thumbnail = true)
                ?: imageFromString(directImage, thumbnail = true)
            val full = Cookidoo.imageUrlFromAssets(descAssets, thumbnail = false)
                ?: imageFromAssetsObject(assetsObj, thumbnail = false)
                ?: imageFromString(directImage, thumbnail = false)
            val rating = o.double("rating") ?: 0.0
            val ratingCount = o.int("numberOfRatings") ?: 0
            return CookidooHit(id, title, totalSeconds, thumb, full, rating, ratingCount)
        }

        fun parseCollectionSearchPage(m: Map<String, Any?>, page: Int = 0, limit: Int = 40): CookidooCollectionPage {
            val rawList = if (m.containsKey("data")) m["data"].list() else m["collections"].list()
            val out = ArrayList<CookidooCollection>()
            for (e in rawList) {
                val o = (e as? Map<*, *>)?.obj() ?: continue
                val id = o.str("id").orEmpty()
                val title = Cookidoo.clean(o.str("title") ?: o.str("name").orEmpty())
                if (id.isEmpty() || title.isEmpty()) continue
                val desc = Cookidoo.clean(o.str("description").orEmpty())
                val cover = Cookidoo.imageUrlFromAssets(o["descriptiveAssets"].list(), thumbnail = true)
                    ?: imageFromAssetsObject((o["assets"] as? Map<*, *>)?.obj(), thumbnail = true)
                    ?: imageFromString(o.str("image"), thumbnail = true)
                out += CookidooCollection(
                    id = id,
                    title = title,
                    recipeIds = emptyList(),
                    description = desc,
                    coverUrl = cover,
                    recipes = emptyList(),
                    isCustom = false,
                )
            }
            val pagination = (m["pagination"] as? Map<*, *>)?.obj()
            val total = m.int("total")
                ?: m.int("nbHits")
                ?: m.int("totalCount")
                ?: m.int("totalHits")
                ?: pagination?.int("total")
                ?: 0
            val totalPages = m.int("totalPages")
                ?: m.int("nbPages")
                ?: pagination?.int("totalPages")
            val hasMore = when {
                out.isEmpty() -> false
                totalPages != null && totalPages > 0 -> page + 1 < totalPages
                total > out.size -> (page + 1) * out.size < total
                else -> out.size >= minOf(limit, 16)
            }
            val effectiveTotal = if (total > 0) total else out.size
            return CookidooCollectionPage(out, effectiveTotal, hasMore)
        }

        fun parseCollectionDetail(m: Map<String, Any?>): CookidooCollection? {
            val c = (m["collection"] as? Map<*, *>)?.obj() ?: m
            val id = c.str("id").orEmpty()
            val title = Cookidoo.clean(c.str("title") ?: c.str("name").orEmpty())
            if (id.isEmpty()) return null
            val desc = Cookidoo.clean(c.str("description").orEmpty())
            val seen = LinkedHashSet<String>()
            val recipes = ArrayList<CookidooHit>()
            for (r in c["recipes"].list()) {
                val ro = r.obj()
                val rid = ro.str("id")?.takeIf { it.isNotBlank() } ?: continue
                if (!seen.add(rid)) continue
                recipes += parseHit(ro) ?: CookidooHit(rid, rid, 0, null, null)
            }
            for (ch in c["chapters"].list()) {
                for (r in ch.obj()["recipes"].list()) {
                    val ro = r.obj()
                    val rid = ro.str("id")?.takeIf { it.isNotBlank() } ?: continue
                    if (!seen.add(rid)) continue
                    recipes += parseHit(ro) ?: CookidooHit(rid, rid, 0, null, null)
                }
            }
            val rawCover = imageFromString(c.str("image"), thumbnail = true)
                ?: imageFromAssetsObject((c["assets"] as? Map<*, *>)?.obj(), thumbnail = true)
                ?: Cookidoo.imageUrlFromAssets(c["descriptiveAssets"].list(), thumbnail = true)
            val cover = rawCover ?: recipes.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
            return CookidooCollection(
                id = id,
                title = title,
                recipeIds = seen.toList(),
                description = desc,
                coverUrl = cover,
                recipes = recipes,
                isCustom = false,
            )
        }

        fun parseSearchPage(m: Map<String, Any?>, page: Int = 0, pageSize: Int = 40): CookidooSearchPage {
            val rawList = if (m.containsKey("data")) m["data"].list() else m["recipes"].list()
            val hits = ArrayList<CookidooHit>()
            for (e in rawList) {
                val o = (e as? Map<*, *>)?.obj() ?: continue
                parseHit(o)?.let { hits += it }
            }
            val pagination = (m["pagination"] as? Map<*, *>)?.obj()
            val total = m.int("total")
                ?: m.int("nbHits")
                ?: m.int("totalCount")
                ?: m.int("totalHits")
                ?: pagination?.int("total")
                ?: 0
            val totalPages = m.int("totalPages")
                ?: m.int("nbPages")
                ?: pagination?.int("totalPages")
            val hasMore = when {
                hits.isEmpty() -> false
                totalPages != null && totalPages > 0 -> page + 1 < totalPages
                total > hits.size -> (page + 1) * hits.size < total
                else -> hits.size >= minOf(pageSize, 16)
            }
            val effectiveTotal = if (total > 0) total else hits.size
            return CookidooSearchPage(hits, effectiveTotal, hasMore)
        }

        fun parseCollections(m: Map<String, Any?>, listKey: String): List<CookidooCollection> {
            val isCustom = listKey == "customlists"
            val out = ArrayList<CookidooCollection>()
            for (cRaw in m[listKey].list()) {
                val c = cRaw.obj()
                val id = c.str("id").orEmpty()
                val title = Cookidoo.clean(c.str("title").orEmpty())
                val desc = Cookidoo.clean(c.str("description").orEmpty())
                val seen = LinkedHashSet<String>()
                val recipes = ArrayList<CookidooHit>()
                for (ch in c["chapters"].list()) {
                    for (r in ch.obj()["recipes"].list()) {
                        val ro = r.obj()
                        val rid = ro.str("id")?.takeIf { it.isNotBlank() } ?: continue
                        if (!seen.add(rid)) continue
                        val hit = parseHit(ro) ?: CookidooHit(rid, rid, 0, null, null)
                        recipes += hit
                    }
                }
                val rawCover = imageFromAssetsObject((c["assets"] as? Map<*, *>)?.obj(), thumbnail = true)
                val cover = rawCover ?: recipes.firstOrNull { !it.thumbnailUrl.isNullOrBlank() }?.thumbnailUrl
                if (id.isNotEmpty()) {
                    out += CookidooCollection(
                        id = id,
                        title = title,
                        recipeIds = seen.toList(),
                        description = desc,
                        coverUrl = cover,
                        recipes = recipes,
                        isCustom = isCustom,
                    )
                }
            }
            return out
        }

        fun parseCalendarWeek(m: Map<String, Any?>): Pair<List<String>, List<String>> {
            val catalogue = ArrayList<String>()
            val custom = ArrayList<String>()
            for (day in m["myDays"].list()) {
                val d = day.obj()
                for (r in d["recipes"].list()) {
                    r.obj().str("id")?.takeIf { it.isNotBlank() }?.let { catalogue += it }
                }
                for (cid in d["customerRecipeIds"].list()) {
                    (cid as? String)?.takeIf { it.isNotBlank() }?.let { custom += it }
                }
            }
            return catalogue.distinct() to custom.distinct()
        }

        fun parseCalendarWeekHits(m: Map<String, Any?>): List<CookidooHit> {
            val seen = LinkedHashSet<String>()
            val hits = ArrayList<CookidooHit>()
            for (day in m["myDays"].list()) {
                val d = day.obj()
                for (r in d["recipes"].list()) {
                    val hit = parseHit(r.obj()) ?: continue
                    if (seen.add(hit.id)) hits += hit
                }
            }
            return hits
        }
    }
}
