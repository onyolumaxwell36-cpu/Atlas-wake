package com.atlas.wake

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Retrieves real reference illustrations from Wikimedia Commons.
 * Results include source and licence information for attribution.
 */
object AtlasVisualSearch {
    fun search(command: String): JSONObject? {
        val topic = command
            .replace(Regex("(?i)\\b(please|can you|could you|show me|show|display|draw|make|create|give me|a|an|the|diagram|chart|graph|table|flowchart|mind map|mindmap|visualize|visualise|illustrate|picture|image|of)\\b"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(90)
            .ifBlank { command.trim().take(90) }

        if (topic.isBlank()) return null

        val endpoint = Uri.parse("https://commons.wikimedia.org/w/api.php").buildUpon()
            .appendQueryParameter("action", "query")
            .appendQueryParameter("generator", "search")
            .appendQueryParameter("gsrsearch", topic)
            .appendQueryParameter("gsrnamespace", "6")
            .appendQueryParameter("gsrlimit", "8")
            .appendQueryParameter("prop", "imageinfo")
            .appendQueryParameter("iiprop", "url|extmetadata")
            .appendQueryParameter("iiurlwidth", "1400")
            .appendQueryParameter("format", "json")
            .appendQueryParameter("formatversion", "2")
            .build()
            .toString()

        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 12000
                readTimeout = 18000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "ATLAS-Visual-Display/1.0 (Android educational reference viewer)")
            }
            if (connection.responseCode !in 200..299) return null

            val body = connection.inputStream.bufferedReader().use { it.readText() }
            val response = JSONObject(body)
            val pages = response.optJSONObject("query")?.optJSONArray("pages") ?: JSONArray()
            val images = JSONArray()

            for (index in 0 until minOf(pages.length(), 8)) {
                val page = pages.optJSONObject(index) ?: continue
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                val imageUrl = info.optString("thumburl").ifBlank { info.optString("url") }
                if (!imageUrl.startsWith("https://")) continue

                val metadata = info.optJSONObject("extmetadata") ?: JSONObject()
                val title = page.optString("title").removePrefix("File:")
                val description = plainText(metadata.optJSONObject("ImageDescription")?.optString("value").orEmpty())
                val license = plainText(metadata.optJSONObject("LicenseShortName")?.optString("value").orEmpty())
                    .ifBlank { "Licence details on source page" }
                val source = info.optString("descriptionurl")

                images.put(JSONObject()
                    .put("title", title.take(110))
                    .put("description", description.take(260))
                    .put("image", imageUrl)
                    .put("source", source)
                    .put("license", license.take(80)))
            }

            if (images.length() == 0) null else JSONObject()
                .put("mode", "workspace")
                .put("type", "imagegallery")
                .put("title", topic.replaceFirstChar { it.uppercase() })
                .put("subtitle", "Reference images from Wikimedia Commons • Tap an image to inspect it")
                .put("images", images)
        } catch (_: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }

    private fun plainText(value: String): String {
        return value.replace(Regex("<[^>]*>"), " ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace(Regex("\\s+"), " ")
            .trim()
    }
}
