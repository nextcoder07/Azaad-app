package com.azaad.app.knowledge

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class LocatorTargetSpec(
    val semanticRole: String,
    val labelCandidates: List<String> = emptyList(),
    val resourceIdHints: List<String> = emptyList(),
    val visualConcepts: List<String> = emptyList(),
    val expectedControlRoles: List<String> = emptyList(),
    val spatialHint: String? = null,
    val excludeLabels: List<String> = emptyList(),
)

@Serializable
data class LocatorRecipe(
    val recipeId: String,
    val application: String,
    val screenType: String,
    val target: LocatorTargetSpec,
    val expectedTransition: String,
)

/**
 * Loads structured locator recipes from assets/application_knowledge/.
 * Recipes provide semantic clues, aliases, resource-ID hints, and structural/spatial expectations;
 * actual element locations are always resolved from live device windows and snapshots.
 */
class ApplicationKnowledgeRepository(
    private val context: Context? = null,
) {
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedRecipes: List<LocatorRecipe>? = null

    fun getAllRecipes(): List<LocatorRecipe> {
        cachedRecipes?.let { return it }
        val loaded = loadFromAssets()
        cachedRecipes = loaded
        return loaded
    }

    fun findMatchingRecipes(packageName: String?, query: String): List<LocatorRecipe> {
        val normQuery = query.lowercase().trim()
        val all = getAllRecipes().filter { recipe ->
            recipe.application == "*" ||
                packageName == null ||
                packageName.equals(recipe.application, ignoreCase = true) ||
                (recipe.application == "com.whatsapp" && packageName == "com.whatsapp.w4b")
        }
        return all.filter { recipe ->
            val t = recipe.target
            val matchesRole = normQuery.contains(t.semanticRole.lowercase().replace('_', ' '))
            val matchesOverflow = ("three dot" in normQuery || "overflow" in normQuery || "more option" in normQuery || "menu" in normQuery) &&
                t.semanticRole == "OVERFLOW_MENU"
            val matchesLabel = t.labelCandidates.any { it.lowercase() in normQuery || normQuery in it.lowercase() }
            val matchesConcept = t.visualConcepts.any { it.lowercase().replace('_', ' ') in normQuery }
            matchesRole || matchesOverflow || matchesLabel || matchesConcept
        }
    }

    private fun loadFromAssets(): List<LocatorRecipe> {
        val assetMgr = context?.assets ?: return emptyList()
        val files = listOf(
            "application_knowledge/whatsapp/locator_recipes.json",
            "application_knowledge/chrome/locator_recipes.json",
            "application_knowledge/youtube/locator_recipes.json",
            "application_knowledge/android/system_controls.json",
        )
        return files.flatMap { path ->
            runCatching {
                val text = assetMgr.open(path).bufferedReader().use { it.readText() }
                json.decodeFromString<List<LocatorRecipe>>(text)
            }.getOrDefault(emptyList())
        }
    }
}
