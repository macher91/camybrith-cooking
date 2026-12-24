package app.toque.core

import app.toque.core.json.Json
import app.toque.core.recipes.CookidooClient
import app.toque.core.recipes.CookidooRegion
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
            "descriptiveAssets": [{"square": "https://assets.tmecosys.com/image/upload/{transformation}/img/a.jpg"}]
          }]
        }"""
        val page = CookidooClient.parseSearchPage(Json.parse(searchJson) as Map<String, Any?>)
        assertEquals(42, page.total)
        assertEquals(1, page.hits.size)
        assertEquals("r123", page.hits[0].id)
        assertEquals("Żurek staropolski", page.hits[0].title)
        assertEquals(2700, page.hits[0].totalSeconds)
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
}
