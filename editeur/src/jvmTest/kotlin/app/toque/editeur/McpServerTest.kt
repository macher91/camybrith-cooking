package app.toque.editeur

import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.Ingredient
import app.toque.core.recipes.IngredientGroup
import app.toque.core.recipes.Recipe
import app.toque.core.recipes.Step
import app.toque.core.recipes.StepMachine
import app.toque.core.recipes.StepProgram
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class McpServerTest {
    @get:Rule val tmp = TemporaryFolder()

    private inner class FakeHost : EditorHost {
        override val dataDir: File get() = File(tmp.root, "ed")
        override val importDir: File? = null
        override val accessCode = "ABCD-EFGH"
        override var mcpEnabled: Boolean = true
        override val dark = false
        override val version = "1.5.7-test"
        val catalog = linkedMapOf(
            "web-100" to Recipe(
                id = "web-100",
                title = "Zupa pomidorowa",
                category = "Zupy",
                tags = listOf("obiad"),
                servings = 4,
                totalMinutes = 25,
                favorite = true,
                ingredients = listOf(IngredientGroup("", listOf(Ingredient("500", "g", "pomidory")))),
                steps = listOf(Step("Gotować", StepMachine(StepProgram.MANUAL, 600, 1, 100))),
            ),
        )
        var busy = false
        var openedId: String? = null

        override fun publish(recipe: Recipe, image: File?) {
            catalog[recipe.id] = recipe
        }

        override fun unpublish(recipeId: String) {
            catalog.remove(recipeId)
        }

        override fun font(name: String): ByteArray? = null
        override fun log(message: String) {}

        override fun searchCatalog(
            query: String,
            category: String,
            favoritesOnly: Boolean,
            source: String,
            maxMinutes: Int,
            limit: Int,
        ): List<CatalogEntry> = catalog.values.filter { r ->
            (query.isBlank() || r.title.contains(query, ignoreCase = true)) &&
                (category.isBlank() || r.category == category) &&
                (!favoritesOnly || r.favorite) &&
                (maxMinutes <= 0 || (r.totalMinutes in 1..maxMinutes)) &&
                when (source) {
                    "user" -> r.id.startsWith(Cookidoo.ID_PREFIX)
                    "lidl" -> !r.id.startsWith(Cookidoo.ID_PREFIX)
                    else -> true
                }
        }.take(limit).map { r ->
            CatalogEntry(
                id = r.id,
                title = r.title,
                category = r.category,
                tags = r.tags,
                totalMinutes = r.totalMinutes,
                favorite = r.favorite,
                source = if (r.id.startsWith(Cookidoo.ID_PREFIX)) "user" else "lidl",
                machineSteps = r.machineSteps,
            )
        }

        override fun catalogCategories(): List<String> = catalog.values.map { it.category }.filter { it.isNotBlank() }.distinct()
        override fun getCatalogRecipe(id: String): Recipe? = catalog[id]
        override fun robotStatus(): RobotStateDto = RobotStateDto(
            status = if (busy) "running" else "idle",
            link = "ready",
            program = if (busy) "Manual" else "none",
            temperatureC = 42,
            targetTemperatureC = if (busy) 100 else 0,
            speed = if (busy) 2 else 0,
            weightG = 350,
            remainingSeconds = if (busy) 120 else 0,
            lidOpen = false,
            bowlPresent = true,
            fault = "none",
        )

        override fun openRecipeOnRobot(id: String): OpenRecipeResult {
            val r = catalog[id] ?: catalog[Cookidoo.ID_PREFIX + id.removePrefix(Cookidoo.ID_PREFIX)]
                ?: return OpenRecipeResult(false, "not_found", "Not found")
            if (busy) return OpenRecipeResult(false, "busy", "Robot is currently cooking or paused")
            openedId = r.id
            return OpenRecipeResult(true, "ok", "Opened '${r.title}' on robot screen")
        }
    }

    private fun parseToolPayload(respBody: String): Pair<Boolean, JsonObject> {
        val rpc = Json.parseToJsonElement(respBody).jsonObject
        val result = rpc["result"]!!.jsonObject
        val isError = result["isError"]!!.jsonPrimitive.booleanOrNull ?: false
        val text = result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        val obj = Json.parseToJsonElement(text).jsonObject
        return isError to obj
    }

    @Test fun disabledReturnsNotFound() = testApplication {
        val host = FakeHost().apply { mcpEnabled = false }
        val store = RecipeStore(host.dataDir).apply { load() }
        application { editorModule(store, host) }

        val noAuth = client.post("/mcp") {
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        }
        assertEquals(HttpStatusCode.NotFound, noAuth.status)

        val withAuth = client.post("/mcp") {
            header(HttpHeaders.Authorization, "Bearer ABCD-EFGH")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        }
        assertEquals(HttpStatusCode.NotFound, withAuth.status)

        assertEquals(HttpStatusCode.NotFound, client.get("/mcp").status)
        assertEquals(HttpStatusCode.NotFound, client.delete("/mcp") {
            header(HttpHeaders.Authorization, "Bearer ABCD-EFGH")
        }.status)

        host.mcpEnabled = true
        val enabled = client.post("/mcp") {
            header(HttpHeaders.Authorization, "Bearer ABCD-EFGH")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":2,"method":"ping"}""")
        }
        assertEquals(HttpStatusCode.OK, enabled.status)
    }

    @Test fun authAndHandshake() = testApplication {
        val host = FakeHost()
        val store = RecipeStore(host.dataDir).apply { load() }
        application { editorModule(store, host) }

        val noAuth = client.post("/mcp") { contentType(ContentType.Application.Json); setBody("""{"jsonrpc":"2.0","id":1,"method":"ping"}""") }
        assertEquals(HttpStatusCode.Unauthorized, noAuth.status)
        assertTrue(noAuth.headers[HttpHeaders.WWWAuthenticate]?.contains("Bearer") == true)

        val wrong = client.post("/mcp") {
            header(HttpHeaders.Authorization, "Bearer WRONG-CODE")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":1,"method":"ping"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, wrong.status)

        assertEquals(HttpStatusCode.MethodNotAllowed, client.get("/mcp").status)
        assertEquals(HttpStatusCode.NoContent, client.delete("/mcp") { header(HttpHeaders.Authorization, "Bearer abcd-efgh") }.status)

        val init = client.post("/mcp") {
            header(HttpHeaders.Authorization, "Bearer ABCD-EFGH")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"test","version":"1.0"}}}""")
        }
        assertEquals(HttpStatusCode.OK, init.status)
        val initObj = Json.parseToJsonElement(init.bodyAsText()).jsonObject["result"]!!.jsonObject
        assertEquals("2025-03-26", initObj["protocolVersion"]!!.jsonPrimitive.content)
        assertEquals("camybrith-cooking", initObj["serverInfo"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val notif = client.post("/mcp") {
            header(HttpHeaders.Authorization, "Bearer ABCDEFGH")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","method":"notifications/initialized"}""")
        }
        assertEquals(HttpStatusCode.Accepted, notif.status)

        val list = client.post("/mcp") {
            header(HttpHeaders.Authorization, "Bearer ABCD-EFGH")
            contentType(ContentType.Application.Json)
            setBody("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")
        }
        assertEquals(HttpStatusCode.OK, list.status)
        val toolNames = Json.parseToJsonElement(list.bodyAsText()).jsonObject["result"]!!.jsonObject["tools"]!!.jsonArray
            .map { it.jsonObject["name"]!!.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf(
                "get_robot_status", "search_recipes", "list_categories", "get_recipe",
                "create_recipe", "update_recipe", "delete_recipe",
                "import_recipe_from_url", "import_recipe_from_text", "open_recipe_on_robot",
            ),
            toolNames,
        )
    }

    @Test fun statusSearchCrudImportAndOpen() = testApplication {
        val host = FakeHost()
        val store = RecipeStore(host.dataDir).apply { load() }
        application { editorModule(store, host) }

        suspend fun callTool(id: Int, name: String, argsJson: String = "{}"): Pair<Boolean, String> {
            val res = client.post("/mcp") {
                header(HttpHeaders.Authorization, "Bearer ABCD-EFGH")
                contentType(ContentType.Application.Json)
                setBody("""{"jsonrpc":"2.0","id":$id,"method":"tools/call","params":{"name":"$name","arguments":$argsJson}}""")
            }
            assertEquals(HttpStatusCode.OK, res.status)
            val result = Json.parseToJsonElement(res.bodyAsText()).jsonObject["result"]!!.jsonObject
            return (result["isError"]!!.jsonPrimitive.booleanOrNull ?: false) to
                result["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
        }

        // 1. Status & categories & search
        val (stErr, stTxt) = callTool(1, "get_robot_status")
        assertFalse(stErr)
        val stObj = Json.parseToJsonElement(stTxt).jsonObject
        assertEquals("idle", stObj["status"]!!.jsonPrimitive.content)
        assertEquals(42, stObj["temperatureC"]!!.jsonPrimitive.intOrNull)
        assertEquals(350, stObj["weightG"]!!.jsonPrimitive.intOrNull)

        val (catErr, catTxt) = callTool(2, "list_categories")
        assertFalse(catErr)
        assertTrue(catTxt.contains("Zupy"))

        val (srErr, srTxt) = callTool(3, "search_recipes", """{"query":"pomidorowa","source":"lidl"}""")
        assertFalse(srErr)
        assertEquals(1, Json.parseToJsonElement(srTxt).jsonObject["count"]!!.jsonPrimitive.intOrNull)

        val (getErr, getTxt) = callTool(4, "get_recipe", """{"id":"web-100"}""")
        assertFalse(getErr)
        val getObj = Json.parseToJsonElement(getTxt).jsonObject
        assertEquals("Zupa pomidorowa", getObj["title"]!!.jsonPrimitive.content)
        assertFalse(getObj["editable"]!!.jsonPrimitive.booleanOrNull!!)

        // 2. Create, update, get, delete
        val (crErr, crTxt) = callTool(
            5,
            "create_recipe",
            """{"title":"Krem z dyni","category":"Zupy","servings":4,"ingredients":["500 g dynia","400 g woda"],"steps":[{"text":"Miksuj","machine":{"program":"manuel","seconds":1200,"speed":8}},{"text":"Wsyp dynię","weigh":{"label":"dynia","grams":500}}]}""",
        )
        assertFalse(crTxt, crErr)
        val crObj = Json.parseToJsonElement(crTxt).jsonObject
        val edId = crObj["id"]!!.jsonPrimitive.content
        assertEquals("krem-z-dyni", edId)
        assertNotNull(host.catalog["tm-krem-z-dyni"])
        assertTrue(crObj["preview"]!!.jsonObject["steps"]!!.jsonArray[0].jsonObject["review"]!!.jsonPrimitive.booleanOrNull!!)

        val (upErr, upTxt) = callTool(6, "update_recipe", """{"id":"tm-krem-z-dyni","servings":6}""")
        assertFalse(upTxt, upErr)
        assertEquals(6, Json.parseToJsonElement(upTxt).jsonObject["recipe"]!!.jsonObject["servings"]!!.jsonPrimitive.intOrNull)

        val (getUserErr, getUserTxt) = callTool(7, "get_recipe", """{"id":"krem-z-dyni"}""")
        assertFalse(getUserErr)
        assertTrue(Json.parseToJsonElement(getUserTxt).jsonObject["editable"]!!.jsonPrimitive.booleanOrNull!!)

        // 3. Import from text (draft then save)
        val (impDraftErr, impDraftTxt) = callTool(
            8,
            "import_recipe_from_text",
            """{"text":"Zupa marchewkowa\nIngrédients :\n500 g marchew\nPréparation :\n1. Mixer 5 sec/vit. 5.","save":false}""",
        )
        assertFalse(impDraftTxt, impDraftErr)
        assertFalse(Json.parseToJsonElement(impDraftTxt).jsonObject["saved"]!!.jsonPrimitive.booleanOrNull!!)

        val (impSaveErr, impSaveTxt) = callTool(
            9,
            "import_recipe_from_text",
            """{"text":"Zupa marchewkowa\nIngrédients :\n500 g marchew\nPréparation :\n1. Mixer 5 sec/vit. 5.","save":true}""",
        )
        assertFalse(impSaveTxt, impSaveErr)
        assertTrue(Json.parseToJsonElement(impSaveTxt).jsonObject["saved"]!!.jsonPrimitive.booleanOrNull!!)
        assertNotNull(host.catalog["tm-zupa-marchewkowa"])

        // 4. Open recipe on robot (idle vs busy)
        val (opErr, opTxt) = callTool(10, "open_recipe_on_robot", """{"id":"web-100"}""")
        assertFalse(opTxt, opErr)
        assertEquals("web-100", host.openedId)

        host.busy = true
        val (opBusyErr, opBusyTxt) = callTool(11, "open_recipe_on_robot", """{"id":"web-100"}""")
        assertTrue(opBusyErr)
        assertTrue(opBusyTxt.contains("busy"))

        // 5. Delete
        val (delErr, _) = callTool(12, "delete_recipe", """{"id":"krem-z-dyni"}""")
        assertFalse(delErr)
        assertFalse(host.catalog.containsKey("tm-krem-z-dyni"))
    }
}
