package app.toque.editeur

import app.toque.core.recipes.Cookidoo
import app.toque.core.recipes.Recipe
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.RoutingCall
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

@Serializable
data class CatalogEntry(
    val id: String,
    val title: String,
    val category: String = "",
    val tags: List<String> = emptyList(),
    val totalMinutes: Int = 0,
    val favorite: Boolean = false,
    val source: String = "lidl",
    val rating: Double = 0.0,
    val ratingCount: Int = 0,
    val machineSteps: Int = 0,
)

@Serializable
data class ActiveRecipeDto(
    val title: String,
    val step: Int,
    val totalSteps: Int,
    val stepText: String,
    val state: String,
)

@Serializable
data class RobotStateDto(
    val status: String,
    val link: String,
    val program: String,
    val temperatureC: Int,
    val targetTemperatureC: Int,
    val speed: Int,
    val weightG: Int,
    val remainingSeconds: Int,
    val lidOpen: Boolean,
    val bowlPresent: Boolean,
    val fault: String,
    val activeRecipe: ActiveRecipeDto? = null,
)

@Serializable
data class OpenRecipeResult(
    val ok: Boolean,
    val reason: String = "",
    val message: String = "",
)

private val McpJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

private const val DEFAULT_PROTOCOL_VERSION = "2025-03-26"
private val SUPPORTED_PROTOCOL_VERSIONS = setOf("2024-11-05", "2025-03-26")

/**
 * Registers the Streamable HTTP MCP (Model Context Protocol, JSON-RPC 2.0) endpoint at `/mcp`.
 * Protected by the same access code + throttle as the web editor (`Authorization: Bearer <code>`
 * or `X-Code` / `editeur` cookie). Machine operations are strictly read-only except for safely
 * opening a recipe screen when idle.
 */
internal fun Route.mcpRoutes(
    store: RecipeStore,
    host: EditorHost,
    throttle: Throttle,
    converted: (EditorRecipe) -> EditorRecipe,
    publish: (String) -> Unit,
) {
    fun extractToken(call: RoutingCall): String? {
        val auth = call.request.headers[HttpHeaders.Authorization]?.trim()
        if (auth != null && auth.startsWith("Bearer ", ignoreCase = true)) {
            return auth.substring(7).trim()
        }
        return call.request.headers["X-Code"]
            ?: cookie(call.request.headers[HttpHeaders.Cookie], RecipeEditorServer.COOKIE)
    }

    suspend fun authorize(call: RoutingCall): Boolean {
        if (throttle.locked()) {
            call.respond(HttpStatusCode.TooManyRequests)
            return false
        }
        val token = extractToken(call)
        if (!AccessCode.matches(token, host.accessCode)) {
            throttle.fail()
            call.response.header(HttpHeaders.WWWAuthenticate, "Bearer realm=\"Camybrith MCP\"")
            call.respond(HttpStatusCode.Unauthorized)
            return false
        }
        throttle.success()
        return true
    }

    get("/mcp") {
        if (!host.mcpEnabled) {
            call.respond(HttpStatusCode.NotFound)
            return@get
        }
        call.response.header(HttpHeaders.Allow, "POST, DELETE")
        call.respond(HttpStatusCode.MethodNotAllowed)
    }

    delete("/mcp") {
        if (!host.mcpEnabled) {
            call.respond(HttpStatusCode.NotFound)
            return@delete
        }
        if (!authorize(call)) return@delete
        call.respond(HttpStatusCode.NoContent)
    }

    post("/mcp") {
        if (!host.mcpEnabled) {
            call.respond(HttpStatusCode.NotFound)
            return@post
        }
        if (!authorize(call)) return@post
        val body = call.receiveText()
        val req = try {
            McpJson.parseToJsonElement(body) as? JsonObject
        } catch (_: Exception) {
            null
        }
        if (req == null) {
            call.respondJsonRpc(jsonRpcError(JsonNull, -32700, "Parse error"))
            return@post
        }

        val id = req["id"]
        val method = (req["method"] as? JsonPrimitive)?.contentOrNull
        if (method.isNullOrBlank()) {
            call.respondJsonRpc(jsonRpcError(id ?: JsonNull, -32600, "Invalid Request: missing method"))
            return@post
        }
        // JSON-RPC notifications have no id (or explicit null when omitted).
        if (id == null || id is JsonNull) {
            call.respond(HttpStatusCode.Accepted)
            return@post
        }

        val params = req["params"] as? JsonObject ?: buildJsonObject {}
        val response = when (method) {
            "initialize" -> {
                val clientVer = (params["protocolVersion"] as? JsonPrimitive)?.contentOrNull
                val proto = if (clientVer in SUPPORTED_PROTOCOL_VERSIONS) clientVer!! else DEFAULT_PROTOCOL_VERSION
                jsonRpcResult(
                    id,
                    buildJsonObject {
                        put("protocolVersion", proto)
                        putJsonObject("capabilities") {
                            putJsonObject("tools") { put("listChanged", false) }
                        }
                        putJsonObject("serverInfo") {
                            put("name", "camybrith-cooking")
                            put("version", host.version.ifBlank { "1.0" })
                        }
                    },
                )
            }
            "ping" -> jsonRpcResult(id, buildJsonObject {})
            "tools/list" -> jsonRpcResult(id, buildJsonObject { put("tools", toolDefinitions()) })
            "tools/call" -> {
                val toolName = (params["name"] as? JsonPrimitive)?.contentOrNull
                val args = params["arguments"] as? JsonObject ?: buildJsonObject {}
                if (toolName.isNullOrBlank()) {
                    jsonRpcError(id, -32602, "Invalid params: missing tool name")
                } else {
                    val result = dispatchTool(toolName, args, store, host, converted, publish)
                    jsonRpcResult(id, result)
                }
            }
            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }
        call.respondJsonRpc(response)
    }
}

private suspend fun RoutingCall.respondJsonRpc(payload: JsonObject) {
    response.header(HttpHeaders.CacheControl, "no-store")
    respondText(McpJson.encodeToString(JsonObject.serializer(), payload), ContentType.Application.Json)
}

private fun jsonRpcResult(id: JsonElement, result: JsonObject): JsonObject = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id)
    put("result", result)
}

private fun jsonRpcError(id: JsonElement, code: Int, message: String): JsonObject = buildJsonObject {
    put("jsonrpc", "2.0")
    put("id", id)
    putJsonObject("error") {
        put("code", code)
        put("message", message)
    }
}

private fun toolOk(payload: JsonElement): JsonObject = buildJsonObject {
    putJsonArray("content") {
        add(
            buildJsonObject {
                put("type", "text")
                put("text", McpJson.encodeToString(JsonElement.serializer(), payload))
            },
        )
    }
    put("isError", false)
}

private fun toolError(message: String): JsonObject = buildJsonObject {
    putJsonArray("content") {
        add(
            buildJsonObject {
                put("type", "text")
                put("text", message)
            },
        )
    }
    put("isError", true)
}

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.intVal(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.boolVal(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.strList(key: String): List<String>? =
    (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }?.filter { it.isNotEmpty() }

private fun parseSteps(arr: JsonArray): Pair<List<EditorStep>?, String?> {
    val out = ArrayList<EditorStep>(arr.size)
    for ((idx, el) in arr.withIndex()) {
        val o = el as? JsonObject ?: return null to "Step #$idx must be an object"
        val text = o.str("text")?.trim().orEmpty()
        val machineObj = o["machine"] as? JsonObject
        val weighObj = o["weigh"] as? JsonObject
        if (machineObj != null && weighObj != null) {
            return null to "Step #$idx cannot specify both 'machine' and 'weigh'"
        }
        val machine = if (machineObj != null) {
            val progKey = machineObj.str("program") ?: Program.MANUAL.key
            val prog = Program.of(progKey)
                ?: return null to "Step #$idx: unknown program '$progKey' (valid: ${Program.values().joinToString { it.key }})"
            Machine(
                program = prog,
                seconds = machineObj.intVal("seconds") ?: 60,
                speed = machineObj.intVal("speed") ?: 1,
                tempC = machineObj.intVal("temp_c") ?: 0,
                reverse = machineObj.boolVal("reverse") ?: false,
                whisk = machineObj.boolVal("whisk") ?: false,
                pulses = machineObj.intVal("pulses") ?: 0,
            )
        } else null
        val weigh = if (weighObj != null) {
            Weighing(
                label = weighObj.str("label")?.trim().orEmpty(),
                grams = weighObj.intVal("grams") ?: 0,
            )
        } else null
        out += EditorStep(text = text, machine = machine, weigh = weigh)
    }
    return out to null
}

private suspend fun dispatchTool(
    name: String,
    args: JsonObject,
    store: RecipeStore,
    host: EditorHost,
    converted: (EditorRecipe) -> EditorRecipe,
    publish: (String) -> Unit,
): JsonObject {
    return when (name) {
    "get_robot_status" -> {
        val st = host.robotStatus()
            ?: return toolError("Robot status is unavailable on this host")
        toolOk(McpJson.encodeToJsonElement(RobotStateDto.serializer(), st))
    }

    "list_categories" -> {
        val cats = host.catalogCategories()
        toolOk(
            buildJsonObject {
                putJsonArray("categories") { cats.forEach { add(JsonPrimitive(it)) } }
            },
        )
    }

    "search_recipes" -> {
        val query = args.str("query").orEmpty()
        val category = args.str("category").orEmpty()
        val favoritesOnly = args.boolVal("favorites_only") ?: false
        val source = args.str("source")?.lowercase() ?: "all"
        val maxMinutes = args.intVal("max_minutes") ?: 0
        val limit = (args.intVal("limit") ?: 30).coerceIn(1, 100)
        val entries = host.searchCatalog(query, category, favoritesOnly, source, maxMinutes, limit)
        toolOk(
            buildJsonObject {
                put("count", entries.size)
                put("recipes", McpJson.encodeToJsonElement(kotlinx.serialization.builtins.ListSerializer(CatalogEntry.serializer()), entries))
            },
        )
    }

    "get_recipe" -> {
        val rawId = args.str("id")?.trim().orEmpty()
        if (rawId.isEmpty()) return toolError("Missing required parameter 'id'")
        val editorId = rawId.removePrefix(Cookidoo.ID_PREFIX)
        val editable = store.get(editorId) != null
        val catalogId = if (rawId.startsWith(Cookidoo.ID_PREFIX) || !editable) rawId else Cookidoo.ID_PREFIX + editorId
        val recipe = host.getCatalogRecipe(catalogId)
            ?: host.getCatalogRecipe(Cookidoo.ID_PREFIX + editorId)
            ?: store.entry(editorId)?.let { Conversion.recipe(it) }
            ?: return toolError("Recipe not found: $rawId")
        toolOk(recipeToJson(recipe, editable, if (editable) editorId else null))
    }

    "create_recipe" -> {
        val title = args.str("title")?.trim().orEmpty()
        if (title.isBlank()) return toolError("Missing or blank required parameter 'title'")
        val stepsArr = args["steps"] as? JsonArray
        val steps = if (stepsArr != null) {
            val (parsed, err) = parseSteps(stepsArr)
            if (err != null) return toolError(err)
            parsed!!.ifEmpty { listOf(EditorStep()) }
        } else listOf(EditorStep())

        val draft = EditorRecipe(
            title = title,
            author = args.str("author")?.trim().orEmpty(),
            category = args.str("category")?.trim().orEmpty(),
            servings = args.intVal("servings") ?: 0,
            prepMinutes = args.intVal("prep_minutes") ?: 0,
            totalMinutes = args.intVal("total_minutes") ?: 0,
            tags = args.strList("tags") ?: emptyList(),
            ingredients = args.strList("ingredients") ?: emptyList(),
            sections = listOf(EditorSection(steps = steps)),
        )
        val saved = store.save(draft)
        publish(saved.id)
        val preview = Conversion.preview(store.entry(saved.id)?.let { Conversion.recipe(it) })
        toolOk(
            buildJsonObject {
                put("id", saved.id)
                put("catalog_id", Cookidoo.ID_PREFIX + saved.id)
                put("recipe", McpJson.encodeToJsonElement(EditorRecipe.serializer(), saved))
                put("preview", McpJson.encodeToJsonElement(Preview.serializer(), preview))
            },
        )
    }

    "update_recipe" -> {
        val rawId = args.str("id")?.trim().orEmpty()
        if (rawId.isEmpty()) return toolError("Missing required parameter 'id'")
        val cleanId = rawId.removePrefix(Cookidoo.ID_PREFIX)
        val existing = store.get(cleanId)
            ?: return toolError("Editable user recipe not found: $rawId (Lidl recipes are read-only)")
        val newTitle = args.str("title")?.trim()
        if (newTitle != null && newTitle.isBlank()) return toolError("Parameter 'title' must not be blank")
        val stepsArr = args["steps"] as? JsonArray
        val newSections = if (stepsArr != null) {
            val (parsed, err) = parseSteps(stepsArr)
            if (err != null) return toolError(err)
            listOf(EditorSection(steps = parsed!!.ifEmpty { listOf(EditorStep()) }))
        } else existing.sections

        val updated = existing.copy(
            title = newTitle ?: existing.title,
            author = args.str("author")?.trim() ?: existing.author,
            category = args.str("category")?.trim() ?: existing.category,
            servings = args.intVal("servings") ?: existing.servings,
            prepMinutes = args.intVal("prep_minutes") ?: existing.prepMinutes,
            totalMinutes = args.intVal("total_minutes") ?: existing.totalMinutes,
            tags = args.strList("tags") ?: existing.tags,
            ingredients = args.strList("ingredients") ?: existing.ingredients,
            sections = newSections,
        )
        val saved = store.save(updated.copy(id = cleanId))
        publish(saved.id)
        val preview = Conversion.preview(store.entry(saved.id)?.let { Conversion.recipe(it) })
        toolOk(
            buildJsonObject {
                put("id", saved.id)
                put("catalog_id", Cookidoo.ID_PREFIX + saved.id)
                put("recipe", McpJson.encodeToJsonElement(EditorRecipe.serializer(), saved))
                put("preview", McpJson.encodeToJsonElement(Preview.serializer(), preview))
            },
        )
    }

    "delete_recipe" -> {
        val rawId = args.str("id")?.trim().orEmpty()
        if (rawId.isEmpty()) return toolError("Missing required parameter 'id'")
        val cleanId = rawId.removePrefix(Cookidoo.ID_PREFIX)
        if (!store.delete(cleanId)) {
            return toolError("Editable user recipe not found: $rawId")
        }
        host.unpublish(Cookidoo.ID_PREFIX + cleanId)
        toolOk(
            buildJsonObject {
                put("deleted", true)
                put("id", cleanId)
                put("catalog_id", Cookidoo.ID_PREFIX + cleanId)
            },
        )
    }

    "import_recipe_from_url" -> {
        val url = args.str("url")?.trim().orEmpty()
        if (url.isEmpty()) return toolError("Missing required parameter 'url'")
        val save = args.boolVal("save") ?: false
        try {
            val draft = converted(withContext(Dispatchers.IO) { Linking.draft(url) })
            saveOrPreviewDraft(draft, save, store, publish)
        } catch (e: Linking.Refused) {
            toolError(e.message.orEmpty().ifBlank { "URL refused" })
        } catch (e: Exception) {
            toolError("Failed to fetch URL: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    "import_recipe_from_text" -> {
        val text = args.str("text").orEmpty()
        if (text.isBlank()) return toolError("Missing required parameter 'text'")
        if (text.length > RecipeEditorServer.MAX_PASTE) return toolError("Recipe text exceeds maximum length (${RecipeEditorServer.MAX_PASTE} chars)")
        val save = args.boolVal("save") ?: false
        val draft = converted(Pasting.draft(text))
        saveOrPreviewDraft(draft, save, store, publish)
    }

    "open_recipe_on_robot" -> {
        val rawId = args.str("id")?.trim().orEmpty()
        if (rawId.isEmpty()) return toolError("Missing required parameter 'id'")
        val res = host.openRecipeOnRobot(rawId)
        if (!res.ok) {
            toolError("${res.reason}: ${res.message}")
        } else {
            toolOk(McpJson.encodeToJsonElement(OpenRecipeResult.serializer(), res))
        }
    }

    else -> toolError("Unknown tool: $name")
    }
}

private fun saveOrPreviewDraft(
    draft: EditorRecipe,
    save: Boolean,
    store: RecipeStore,
    publish: (String) -> Unit,
): JsonObject {
    if (!save) {
        val preview = Conversion.preview(Conversion.recipe(store.entryOf(draft.copy(title = draft.title.ifBlank { "?" }))))
        return toolOk(
            buildJsonObject {
                put("saved", false)
                put("draft", McpJson.encodeToJsonElement(EditorRecipe.serializer(), draft))
                put("preview", McpJson.encodeToJsonElement(Preview.serializer(), preview))
            },
        )
    }
    val toSave = draft.copy(id = "", title = draft.title.ifBlank { "Imported recipe" })
    val saved = store.save(toSave)
    publish(saved.id)
    val preview = Conversion.preview(store.entry(saved.id)?.let { Conversion.recipe(it) })
    return toolOk(
        buildJsonObject {
            put("saved", true)
            put("id", saved.id)
            put("catalog_id", Cookidoo.ID_PREFIX + saved.id)
            put("recipe", McpJson.encodeToJsonElement(EditorRecipe.serializer(), saved))
            put("preview", McpJson.encodeToJsonElement(Preview.serializer(), preview))
        },
    )
}

private fun recipeToJson(r: Recipe, editable: Boolean, editorId: String?): JsonObject = buildJsonObject {
    put("id", r.id)
    if (editorId != null) put("editor_id", editorId)
    put("editable", editable)
    put("title", r.title)
    put("author", r.author)
    put("category", r.category)
    putJsonArray("tags") { r.tags.forEach { add(JsonPrimitive(it)) } }
    put("servings", r.servings)
    put("prep_minutes", r.prepMinutes)
    put("total_minutes", r.totalMinutes)
    put("rating", r.rating)
    put("rating_count", r.ratingCount)
    put("favorite", r.favorite)
    put("notes", r.notes)
    putJsonArray("ingredients") {
        for (g in r.ingredients) {
            add(
                buildJsonObject {
                    put("group", g.title)
                    putJsonArray("items") {
                        for (i in g.items) {
                            add(
                                buildJsonObject {
                                    put("qty", i.qty)
                                    put("unit", i.unit)
                                    put("name", i.name)
                                    put("note", i.note)
                                    put("display", i.display)
                                },
                            )
                        }
                    }
                },
            )
        }
    }
    putJsonArray("steps") {
        for (s in r.steps) {
            add(
                buildJsonObject {
                    put("text", s.text)
                    put("needs_review", s.needsReview)
                    s.machine?.let { m ->
                        putJsonObject("machine") {
                            put("program", m.program.key)
                            put("seconds", m.seconds)
                            put("speed", m.speed)
                            put("temp_c", m.tempC)
                            put("reverse", m.reverse)
                            put("accessory", m.accessory.name.lowercase())
                            put("pulses", m.pulses)
                            put("summary", m.summary)
                        }
                    }
                    s.weigh?.let { w ->
                        putJsonObject("weigh") {
                            put("label", w.label)
                            put("grams", w.grams)
                        }
                    }
                },
            )
        }
    }
}

private fun toolDefinitions(): JsonArray = buildJsonArray {
    add(
        toolDef(
            "get_robot_status",
            "Read live robot status (temperature, target temperature, speed, scale weight, remaining time, lid/bowl sensors, fault, and active guided recipe). Strictly read-only.",
            emptyMap(),
            emptyList(),
        ),
    )
    add(
        toolDef(
            "search_recipes",
            "Search the robot's full recipe catalog (Lidl official recipes and user/Thermomix recipes).",
            mapOf(
                "query" to prop("string", "Search query (title, ingredient, or keyword). Empty lists recipes."),
                "category" to prop("string", "Filter by exact category name."),
                "favorites_only" to prop("boolean", "Only return favourite recipes."),
                "source" to prop("string", "Filter by source: 'all', 'lidl', or 'user'."),
                "max_minutes" to prop("integer", "Maximum total time in minutes (0 = no limit)."),
                "limit" to prop("integer", "Maximum number of results (1..100, default 30)."),
            ),
            emptyList(),
        ),
    )
    add(
        toolDef(
            "list_categories",
            "List all recipe categories present in the robot's catalog.",
            emptyMap(),
            emptyList(),
        ),
    )
    add(
        toolDef(
            "get_recipe",
            "Get full details of a recipe by ID (ingredients, steps, machine settings, weighings, notes).",
            mapOf("id" to prop("string", "Recipe ID (e.g. 'web-12345' or 'tm-soupe').")),
            listOf("id"),
        ),
    )
    val stepSchema = buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {
            put("text", prop("string", "Step instruction text."))
            putJsonObject("machine") {
                put("type", "object")
                put("description", "Optional Monsieur Cuisine machine setting for this step.")
                putJsonObject("properties") {
                    put("program", prop("string", "Program: manuel, petrir, vapeur, rissoler, turbo, mixer, smoothie, sous-vide, mijoter, fermenter."))
                    put("seconds", prop("integer", "Duration in seconds."))
                    put("speed", prop("integer", "Blade speed 1..10 (max 3 when heating or reverse, max 4 with whisk)."))
                    put("temp_c", prop("integer", "Target temperature in °C (0 = no heat)."))
                    put("reverse", prop("boolean", "Reverse blade rotation."))
                    put("whisk", prop("boolean", "Butterfly/whisk attachment mounted."))
                    put("pulses", prop("integer", "Number of turbo pulses (when program=turbo)."))
                }
            }
            putJsonObject("weigh") {
                put("type", "object")
                put("description", "Optional scale weighing prompt for this step.")
                putJsonObject("properties") {
                    put("label", prop("string", "Ingredient name to weigh."))
                    put("grams", prop("integer", "Target weight in grams (1..5000)."))
                }
                putJsonArray("required") { add(JsonPrimitive("grams")) }
            }
        }
        putJsonArray("required") { add(JsonPrimitive("text")) }
    }
    add(
        toolDef(
            "create_recipe",
            "Create a new custom recipe and publish it directly to the robot's catalog.",
            mapOf(
                "title" to prop("string", "Recipe title."),
                "author" to prop("string", "Author name."),
                "category" to prop("string", "Category name."),
                "servings" to prop("integer", "Number of servings."),
                "prep_minutes" to prop("integer", "Preparation time in minutes."),
                "total_minutes" to prop("integer", "Total time in minutes."),
                "tags" to arrProp("Tags."),
                "ingredients" to arrProp("Ingredient lines (e.g. '300 g carrots')."),
                "steps" to buildJsonObject {
                    put("type", "array")
                    put("description", "Ordered recipe steps.")
                    put("items", stepSchema)
                },
            ),
            listOf("title"),
        ),
    )
    add(
        toolDef(
            "update_recipe",
            "Update an existing user recipe in the robot's editor and republish it. Only provided fields are updated.",
            mapOf(
                "id" to prop("string", "User recipe ID (with or without 'tm-' prefix)."),
                "title" to prop("string", "Recipe title."),
                "author" to prop("string", "Author name."),
                "category" to prop("string", "Category name."),
                "servings" to prop("integer", "Number of servings."),
                "prep_minutes" to prop("integer", "Preparation time in minutes."),
                "total_minutes" to prop("integer", "Total time in minutes."),
                "tags" to arrProp("Tags."),
                "ingredients" to arrProp("Ingredient lines."),
                "steps" to buildJsonObject {
                    put("type", "array")
                    put("description", "Replacement ordered recipe steps.")
                    put("items", stepSchema)
                },
            ),
            listOf("id"),
        ),
    )
    add(
        toolDef(
            "delete_recipe",
            "Delete a custom user recipe from the editor and remove it from the robot's catalog.",
            mapOf("id" to prop("string", "User recipe ID (with or without 'tm-' prefix).")),
            listOf("id"),
        ),
    )
    add(
        toolDef(
            "import_recipe_from_url",
            "Fetch a public recipe URL (schema.org), convert Thermomix settings for Monsieur Cuisine Smart, and optionally save it to the robot.",
            mapOf(
                "url" to prop("string", "Public http(s) URL of the recipe page."),
                "save" to prop("boolean", "If true, save & publish to robot immediately; if false (default), return converted draft for review."),
            ),
            listOf("url"),
        ),
    )
    add(
        toolDef(
            "import_recipe_from_text",
            "Parse raw pasted recipe text, convert Thermomix settings for Monsieur Cuisine Smart, and optionally save it to the robot.",
            mapOf(
                "text" to prop("string", "Full recipe text (title, ingredients, steps)."),
                "save" to prop("boolean", "If true, save & publish to robot immediately; if false (default), return converted draft for review."),
            ),
            listOf("text"),
        ),
    )
    add(
        toolDef(
            "open_recipe_on_robot",
            "Wake the robot's screen and open the specified recipe screen ready to begin cooking. Refuses if the robot is currently cooking or paused; never starts the motor or heater.",
            mapOf("id" to prop("string", "Recipe ID to open on the robot screen.")),
            listOf("id"),
        ),
    )
}

private fun prop(type: String, description: String): JsonObject = buildJsonObject {
    put("type", type)
    put("description", description)
}

private fun arrProp(description: String): JsonObject = buildJsonObject {
    put("type", "array")
    put("description", description)
    putJsonObject("items") { put("type", "string") }
}

private fun toolDef(
    name: String,
    description: String,
    properties: Map<String, JsonObject>,
    required: List<String>,
): JsonObject = buildJsonObject {
    put("name", name)
    put("description", description)
    putJsonObject("inputSchema") {
        put("type", "object")
        putJsonObject("properties") {
            for ((k, v) in properties) put(k, v)
        }
        if (required.isNotEmpty()) {
            putJsonArray("required") { required.forEach { add(JsonPrimitive(it)) } }
        }
    }
}
