package com.atlas.wake

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Searches the public Grab3D CC0 catalogue for a compatible GLB.
 * Results are ranked locally and lighter variants are preferred for mobile devices.
 */
object Atlas3DModelSearch {
    private const val CATALOG_URL = "https://grab3d.com/api/v1/models.json"
    private const val MAX_MODEL_BYTES = 18L * 1024L * 1024L
    private const val CACHE_TTL_MS = 12L * 60L * 60L * 1000L

    @Volatile private var cachedModels: JSONArray? = null
    @Volatile private var cachedAt = 0L

    fun extractTopic(command: String): String {
        return command.lowercase(Locale.ROOT)
            .replace(Regex("\\b(hey atlas|atlas|please|can you|could you|show me|show|display|render|project|open|view|find|load|put|a|an|the|3d|three dimensional|holographic|hologram|model|object|in|into|on|my|screen|workspace|for|of)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(80)
            .ifBlank { command.trim().take(80) }
    }

    fun search(topic: String): JSONObject? {
        val queryTokens = topic.lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length > 1 && it !in STOP_WORDS }
            .distinct()
        if (queryTokens.isEmpty()) return null

        val models = loadCatalogue() ?: return null
        var best: JSONObject? = null
        var bestScore = 0
        var bestBytes = Long.MAX_VALUE

        for (i in 0 until models.length()) {
            val model = models.optJSONObject(i) ?: continue
            val nameValue = model.opt("name")
            val name = if (nameValue is JSONObject) nameValue.optString("en") else nameValue?.toString().orEmpty()
            val summary = model.optString("summary")
            val tagsArray = model.optJSONArray("tags") ?: JSONArray()
            val tagsBuilder = StringBuilder()
            for (tagIndex in 0 until tagsArray.length()) {
                if (tagIndex > 0) tagsBuilder.append(' ')
                tagsBuilder.append(tagsArray.optString(tagIndex))
            }
            val tags = tagsBuilder.toString()
            val category = model.optString("categoryName") + " " + model.optString("category")
            val searchable = "$name $summary $tags $category".lowercase(Locale.ROOT)
            val titleSearch = name.lowercase(Locale.ROOT)
            var score = 0
            for (token in queryTokens) {
                when {
                    Regex("(^|[^a-z0-9])" + Regex.escape(token) + "([^a-z0-9]|$)").containsMatchIn(titleSearch) -> score += 5
                    Regex("(^|[^a-z0-9])" + Regex.escape(token) + "([^a-z0-9]|$)").containsMatchIn(tags.lowercase(Locale.ROOT)) -> score += 3
                    searchable.contains(token) -> score += 1
                }
            }
            if (queryTokens.size > 1 && queryTokens.all { titleSearch.contains(it) }) score += 5
            if (score < if (queryTokens.size == 1) 3 else maxOf(4, queryTokens.size * 2)) continue

            val files = model.optJSONArray("files") ?: continue
            val glbFiles = (0 until files.length()).mapNotNull { files.optJSONObject(it) }
                .filter { it.optString("format").equals("glb", true) }
                .mapNotNull { file ->
                    val url = file.optString("url")
                    val bytes = file.optLong("bytes", Long.MAX_VALUE)
                    val variant = file.optString("variant")
                    val uri = runCatching { java.net.URI(url) }.getOrNull()
                    if (uri?.scheme != "https" || uri.host != "grab3d.com" ||
                        !uri.path.startsWith("/dl/") || bytes <= 0L || bytes > MAX_MODEL_BYTES) null
                    else Triple(file, bytes, variant)
                }
            if (glbFiles.isEmpty()) continue

            val chosen = glbFiles.sortedWith(
                compareBy<Triple<JSONObject, Long, String>> { if (it.third.equals("light", true)) 0 else 1 }
                    .thenBy { it.second }
            ).first()
            val mobileTierBonus = if (model.optString("tier") == "lightweight") 1 else 0
            val finalScore = score + mobileTierBonus
            if (finalScore > bestScore || (finalScore == bestScore && chosen.second < bestBytes)) {
                best = JSONObject()
                    .put("title", name.ifBlank { topic }.take(90))
                    .put("summary", summary.take(180))
                    .put("modelUrl", chosen.first.optString("url"))
                    .put("sourceUrl", model.optString("page"))
                    .put("license", model.optString("license", "CC0-1.0"))
                    .put("modelBytes", chosen.second)
                    .put("tier", model.optString("tier"))
                bestScore = finalScore
                bestBytes = chosen.second
            }
        }

        val result = best ?: return null
        return JSONObject()
            .put("mode", "workspace")
            .put("type", "model3d")
            .put("title", result.optString("title"))
            .put("subtitle", "Interactive 3D • Drag to rotate • Pinch to zoom • CC0 model")
            .put("modelUrl", result.optString("modelUrl"))
            .put("sourceUrl", result.optString("sourceUrl"))
            .put("license", result.optString("license"))
            .put("modelBytes", result.optLong("modelBytes"))
            .put("tier", result.optString("tier"))
    }

    private fun loadCatalogue(): JSONArray? {
        val now = System.currentTimeMillis()
        cachedModels?.let { if (now - cachedAt < CACHE_TTL_MS) return it }

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(CATALOG_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15000
                readTimeout = 25000
                instanceFollowRedirects = true
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "ATLAS-3D-Model-Search/1.0 (Android)")
            }
            if (connection.responseCode !in 200..299) return null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(body)
            val models = root.optJSONArray("models") ?: JSONArray()
            if (models.length() == 0) return null
            cachedModels = models
            cachedAt = now
            models
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private val STOP_WORDS = setOf(
        "please", "show", "display", "render", "model", "object", "picture",
        "image", "diagram", "three", "dimensional", "holographic", "hologram"
    )
}
