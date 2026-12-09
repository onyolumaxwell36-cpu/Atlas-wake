package com.atlas.wake

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class AtlasSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Long,
    val email: String
)

class AtlasSessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("atlas_secure_session", Context.MODE_PRIVATE)
    private val alias = "atlas_session_key"

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }

    fun save(session: AtlasSession) {
        val plain = JSONObject().apply {
            put("access", session.accessToken)
            put("refresh", session.refreshToken)
            put("expires", session.expiresAt)
            put("email", session.email)
        }.toString().toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val packed = cipher.iv + cipher.doFinal(plain)
        prefs.edit().putString("session", Base64.encodeToString(packed, Base64.NO_WRAP)).apply()
    }

    fun load(): AtlasSession? {
        val packedText = prefs.getString("session", null) ?: return null
        return try {
            val packed = Base64.decode(packedText, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(),
                GCMParameterSpec(128, packed.copyOfRange(0, 12)))
            val json = JSONObject(String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8))
            AtlasSession(json.getString("access"), json.getString("refresh"),
                json.optLong("expires", 0L), json.optString("email", ""))
        } catch (_: Exception) {
            clear()
            null
        }
    }

    fun clear() { prefs.edit().remove("session").apply() }
}

object AtlasAccountApi {
    private const val ENDPOINT = "https://atlas-wake.vercel.app/api/auth"

    fun request(action: String, email: String = "", password: String = "",
                refreshToken: String = "", accessToken: String = ""): JSONObject {
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val body = JSONObject().apply {
                put("action", action)
                if (email.isNotBlank()) put("email", email)
                if (password.isNotEmpty()) put("password", password)
                if (refreshToken.isNotBlank()) put("refreshToken", refreshToken)
                if (accessToken.isNotBlank()) put("accessToken", accessToken)
            }
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val result = JSONObject(stream?.bufferedReader()?.use { it.readText() }.orEmpty().ifBlank { "{}" })
            if (code !in 200..299) throw IllegalStateException(
                result.optString("error", "Account request failed (HTTP $code)."))
            return result
        } finally { connection.disconnect() }
    }
}

object AtlasCloudApi {
    private const val ENDPOINT = "https://atlas-wake.vercel.app/api/cloud"

    fun request(session: AtlasSession, payload: JSONObject): JSONObject {
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer ${session.accessToken}")
        }
        try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val result = JSONObject(stream?.bufferedReader()?.use { it.readText() }.orEmpty().ifBlank { "{}" })
            if (code !in 200..299) throw IllegalStateException(
                result.optString("error", "Cloud sync failed (HTTP $code)."))
            return result
        } finally { connection.disconnect() }
    }
}
