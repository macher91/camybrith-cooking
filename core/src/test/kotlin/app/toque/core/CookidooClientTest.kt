package app.toque.core

import app.toque.core.json.Json
import app.toque.core.recipes.CookidooClient
import app.toque.core.recipes.CookidooRegion
import app.toque.core.recipes.CookidooSearchFilter
import app.toque.core.recipes.CookidooSort
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class CookidooClientTest {
    @Test
    fun pkcePairIsUrlSafeWithoutPadding() {
        val (verifier, challenge) = CookidooClient.pkcePair()
        assertTrue(verifier.length >= 43)
        assertFalse(verifier.contains('='))
        assertFalse(verifier.contains('+'))
        assertFalse(verifier.contains('/'))
        assertFalse(challenge.contains('='))
        val expected = CookidooClient.base64UrlNoPad(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
        )
        assertEquals(expected, challenge)
    }

    @Test
    fun extractRequestIdHandlesBothAttributeOrders() {
        val h1 = """<form><input type="hidden" name="requestId" value="12345678-1234-1234-1234-1234567890ab" /></form>"""
        val h2 = """<form><input value="abcdef01-1234-1234-1234-1234567890ab" name='requestId' type="hidden"></form>"""
        assertEquals("12345678-1234-1234-1234-1234567890ab", CookidooClient.extractRequestId(h1))
        assertEquals("abcdef01-1234-1234-1234-1234567890ab", CookidooClient.extractRequestId(h2))
        assertNull(CookidooClient.extractRequestId("<html>no token</html>"))
    }

    @Test
    fun extractCodeValidatesState() {
        val ok = "com.vorwerk.cookidoo://code-grant?code=abc123&state=xyz"
        assertEquals("abc123", CookidooClient.extractCodeFromRedirect(ok, "xyz"))
        assertNull(CookidooClient.extractCodeFromRedirect(ok, "wrong"))
        assertNull(CookidooClient.extractCodeFromRedirect("https://evil.example/?code=abc&state=xyz", "xyz"))
    }

    @Test
    fun parsesSearchCollectionsAndCalendar() {
        val searchJson = """{
          "total": 42,
          "data": [{
            "id": "r123",
            "title": "Żurek staropolski",
            "totalTime": 2700,
            "rating": 4.7,
            "numberOfRatings": 798,
            "descriptiveAssets": [{"square": "https://assets.tmecosys.com/image/upload/{transformation}/img/a.jpg"}]
          }]
        }"""
        val page = CookidooClient.parseSearchPage(Json.parse(searchJson) as Map<String, Any?>)
        assertEquals(42, page.total)
        assertEquals(1, page.hits.size)
        assertEquals("r123", page.hits[0].id)
        assertEquals("Żurek staropolski", page.hits[0].title)
        assertEquals(2700, page.hits[0].totalSeconds)
        assertEquals(4.7, page.hits[0].rating, 0.001)
        assertEquals(798, page.hits[0].ratingCount)
        assertNotNull(page.hits[0].thumbnailUrl)
        assertTrue(page.hits[0].thumbnailUrl!!.contains("t_web_shared_recipe_221x240"))

        val colJson = """{
          "customlists": [{
            "id": "col1",
            "title": "Ulubione",
            "chapters": [{"title": "", "recipes": [{"id": "r1", "title": "A", "totalTime": 600}, {"id": "r2", "title": "B", "totalTime": 900}]}]
          }]
        }"""
        val cols = CookidooClient.parseCollections(Json.parse(colJson) as Map<String, Any?>, "customlists")
        assertEquals(1, cols.size)
        assertEquals(listOf("r1", "r2"), cols[0].recipeIds)

        val calJson = """{
          "myDays": [{
            "recipes": [{"id": "r10"}, {"id": "r11"}],
            "customerRecipeIds": ["c1", "c2"]
          }]
        }"""
        val (cat, cust) = CookidooClient.parseCalendarWeek(Json.parse(calJson) as Map<String, Any?>)
        assertEquals(listOf("r10", "r11"), cat)
        assertEquals(listOf("c1", "c2"), cust)
    }

    @Test
    fun polishRegionDefaultsToPl() {
        assertEquals(CookidooRegion.PL, CookidooRegion.defaultForLanguage("pl"))
        assertEquals("pl", CookidooRegion.PL.language)
        assertEquals("https://cookidoo.pl", CookidooRegion.PL.baseUrl)
    }

    @Test
    fun buildSearchParamsOmitsEmptyQueryAndEncodesFilters() {
        val params = CookidooClient.buildSearchParams(
            CookidooSearchFilter(
                query = "   ",
                sortBy = CookidooSort.RATING,
                categories = linkedSetOf("VrkNavCategory-RPF-002", "VrkNavCategory-RPF-011"),
                difficulty = "easy",
                maxTotalMinutes = 30,
                maxPrepMinutes = 15,
                portions = 4,
                ratings = setOf(4, 5),
                ingredients = listOf("masło"),
                excludeIngredients = listOf("mleko"),
                tags = listOf("Wegetariańskie"),
                languageOnly = true,
                page = 2,
                pageSize = 40,
            ),
            CookidooRegion.PL,
        )
        assertFalse(params.containsKey("query"))
        assertEquals("pl", params["countries"])
        assertEquals("pl", params["languages"])
        assertEquals("rating", params["sortby"])
        assertEquals("VrkNavCategory-RPF-002,VrkNavCategory-RPF-011", params["categories"])
        assertEquals("easy", params["difficulty"])
        assertEquals("1800", params["totalTime"])
        assertEquals("900", params["preparationTime"])
        assertEquals("4", params["portions"])
        assertEquals("5,4", params["ratings"])
        assertEquals("masło", params["ingredients"])
        assertEquals("mleko", params["excludeIngredients"])
        assertEquals("Wegetariańskie", params["tags"])
        assertEquals("2", params["page"])
        assertEquals("40", params["limit"])
    }

    @Test
    fun parseIngredientSuggestionsReadsTitles() {
        val json = """{"ingredients":[{"title":"masło"},{"title":"mleko"},{"title":"masło"}]}"""
        val res = CookidooClient.parseIngredientSuggestions(Json.parse(json) as Map<String, Any?>)
        assertEquals(listOf("masło", "mleko"), res)
    }

    @Test
    fun buildCollectionSearchParamsAndParsesCatalogAndDetail() {
        val params = CookidooClient.buildCollectionSearchParams("zupy", true, 1, 40, CookidooRegion.PL, CookidooSort.TITLE)
        assertEquals("collections", params["context"])
        assertEquals("zupy", params["query"])
        assertEquals("pl", params["countries"])
        assertEquals("pl", params["languages"])
        assertEquals("title", params["sortby"])
        assertEquals("1", params["page"])
        assertEquals("40", params["limit"])

        val catalogJson = """{
          "data": [{
            "id": "col453923",
            "title": "Hity 2026",
            "description": "Najlepsze przepisy",
            "image": "https://assets.tmecosys.com/image/upload/{transformation}/img/c.jpg",
            "descriptiveAssets": [{"square": "https://assets.tmecosys.com/image/upload/{transformation}/img/c2.jpg"}]
          }]
        }"""
        val page = CookidooClient.parseCollectionSearchPage(Json.parse(catalogJson) as Map<String, Any?>, page = 0, limit = 40)
        assertEquals(1, page.collections.size)
        assertEquals("col453923", page.collections[0].id)
        assertEquals("Hity 2026", page.collections[0].title)
        assertEquals("Najlepsze przepisy", page.collections[0].description)
        assertTrue(page.collections[0].coverUrl!!.contains("t_web_shared_recipe_221x240"))
        assertFalse(page.hasMore)

        val detailJson = """{
          "collection": {
            "id": "col453923",
            "title": "Hity 2026",
            "description": "Opis",
            "image": "https://assets.tmecosys.com/image/upload/{transformation}/img/col.jpg",
            "recipes": [{
              "id": "r46433",
              "title": "Pasta warzywna",
              "image": "https://assets.tmecosys.com/image/upload/{transformation}/img/r.jpg",
              "totalTime": 900
            }]
          }
        }"""
        val col = CookidooClient.parseCollectionDetail(Json.parse(detailJson) as Map<String, Any?>)!!
        assertEquals("col453923", col.id)
        assertEquals(1, col.recipes.size)
        assertEquals("r46433", col.recipes[0].id)
        assertEquals(900, col.recipes[0].totalSeconds)
        assertTrue(col.recipes[0].thumbnailUrl!!.contains("t_web_shared_recipe_221x240"))
        assertEquals(listOf("r46433"), col.recipeIds)
    }

    @Test
    fun parseSearchPageDetectsHasMoreBeyondTwenty() {
        val items = (1..20).joinToString(",") { """{"id":"r$it","title":"Przepis $it","totalTime":600}""" }
        val noTotalJson = """{"data":[$items]}"""
        val p1 = CookidooClient.parseSearchPage(Json.parse(noTotalJson) as Map<String, Any?>, page = 0, pageSize = 40)
        assertEquals(20, p1.hits.size)
        assertTrue(p1.hasMore)

        val withTotalJson = """{"total":100,"data":[$items]}"""
        val p2 = CookidooClient.parseSearchPage(Json.parse(withTotalJson) as Map<String, Any?>, page = 0, pageSize = 40)
        assertEquals(100, p2.total)
        assertTrue(p2.hasMore)

        val lastPage = CookidooClient.parseSearchPage(Json.parse(withTotalJson) as Map<String, Any?>, page = 4, pageSize = 20)
        assertFalse(lastPage.hasMore)
    }

    @Test
    fun parseManagedCollectionsIncludesRecipesAndCover() {
        val json = """{
          "managedlists": [{
            "id": "col500561",
            "title": "Zimowe słodkości",
            "description": "Pyszne desery",
            "chapters": [{
              "title": "Rozdział 1",
              "recipes": [{
                "id": "r907016",
                "title": "Mini-Pavlova",
                "totalTime": "6600.0",
                "assets": {"images": {"square": "https://assets.tmecosys.com/image/upload/{transformation}/img/a.jpg"}}
              }]
            }]
          }]
        }"""
        val cols = CookidooClient.parseCollections(Json.parse(json) as Map<String, Any?>, "managedlists")
        assertEquals(1, cols.size)
        val col = cols[0]
        assertFalse(col.isCustom)
        assertEquals("Pyszne desery", col.description)
        assertEquals(1, col.recipes.size)
        assertEquals(6600, col.recipes[0].totalSeconds)
        assertNotNull(col.coverUrl)
        assertTrue(col.coverUrl!!.contains("t_web_shared_recipe_221x240"))
    }

    @Test
    fun parseCalendarWeekHitsExtractsRichRecipes() {
        val json = """{
          "myDays": [{
            "recipes": [{
              "id": "r214846",
              "title": "Waffles",
              "totalTime": "1500.0",
              "assets": {"images": {"square": "https://assets.tmecosys.com/image/upload/{transformation}/img/w.jpg"}}
            }]
          }]
        }"""
        val hits = CookidooClient.parseCalendarWeekHits(Json.parse(json) as Map<String, Any?>)
        assertEquals(1, hits.size)
        assertEquals("r214846", hits[0].id)
        assertEquals("Waffles", hits[0].title)
        assertEquals(1500, hits[0].totalSeconds)
        assertNotNull(hits[0].thumbnailUrl)
    }
}
