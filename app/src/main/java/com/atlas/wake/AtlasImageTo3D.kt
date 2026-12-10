package com.atlas.wake

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Authenticated image-to-3D bridge. The provider key stays on Vercel;
 * the Android app only receives a short-lived task ID and final GLB URL.
 */
object AtlasImageTo3D {
    private const val ENDPOINT = "https://atlas-wake.vercel.app/api/3d"

    data class Result(val modelUrl: String?, val message: String)

    fun generate(session: AtlasSession, imageUrl: String): Result {
        val created = request(session, JSONObject()
            .put("action", "create")
            .put("imageUrl", imageUrl))
        val taskId = created.optString("taskId")
        if (taskId.isBlank()) return Result(null, "The 3D service did not create a task.")

        // Meshy generation runs in the background. Poll gently and stop after
        // approximately four minutes so a phone request cannot hang indefinitely.
        repeat(48) {
            Thread.sleep(5000)
            val status = request(session, JSONObject()
                .put("action", "status")
                .put("taskId", taskId))
            when (status.optString("status").uppercase()) {
                "SUCCEEDED" -> {
                    val modelUrl = status.optString("modelUrl")
                    if (modelUrl.startsWith("https://")) {
                        return Result(modelUrl, "3D model generated successfully.")
                    }
                    return Result(null, "The 3D service completed without a usable model file.")
                }
                "FAILED", "CANCELED" -> return Result(null,
                    status.optString("error", "3D generation could not complete."))
            }
        }
        return Result(null, "3D generation is taking longer than expected. Please try again later.")
    }

    private fun request(session: AtlasSession, payload: JSONObject): JSONObject {
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 30000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${session.accessToken}")
        }
        try {
            connection.outputStream.use {
                it.write(payload.toString().toByteArray(Charsets.UTF_8))
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val response = JSONObject(stream?.bufferedReader()?.use { it.readText() }.orEmpty().ifBlank { "{}" })
            if (code !in 200..299) {
                throw IllegalStateException(response.optString("error", "3D service request failed (HTTP $code)."))
            }
            return response
        } finally {
            connection.disconnect()
        }
    }
}
