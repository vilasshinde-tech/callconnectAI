package com.callconnectai.app

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Account token and API endpoint storage. Bearer tokens are encrypted with Android Keystore. */
object AccountSessionStore {
    private const val PREFS = "account_session"
    private const val KEY_ALIAS = "callconnect_account_session"
    private const val ENDPOINT = "api_endpoint"
    private const val TOKEN = "access_token"
    private const val INSTALLATION = "installation_id"

    fun endpoint(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(ENDPOINT, BuildConfig.CALLCONNECT_API_URL)?.trim()?.trimEnd('/') ?: BuildConfig.CALLCONNECT_API_URL

    fun saveEndpoint(context: Context, value: String) {
        val endpoint = value.trim().trimEnd('/')
        val parsed = java.net.URI(endpoint)
        require(parsed.scheme == "https" || (parsed.scheme == "http" && parsed.host in setOf("127.0.0.1", "localhost"))) {
            "Production API must use HTTPS. HTTP is allowed only for localhost testing."
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(ENDPOINT, endpoint).apply()
    }

    fun token(context: Context): String = runCatching {
        val stored = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(TOKEN, null) ?: return ""
        val bytes = Base64.decode(stored, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
        String(cipher.doFinal(bytes.copyOfRange(12, bytes.size)), Charsets.UTF_8)
    }.getOrDefault("")

    fun saveToken(context: Context, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secretKey()) }
        val encrypted = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(TOKEN, Base64.encodeToString(encrypted, Base64.NO_WRAP)).apply()
    }

    fun installationId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(INSTALLATION, null)?.let { return it }
        return UUID.randomUUID().toString().also { prefs.edit().putString(INSTALLATION, it).apply() }
    }

    fun logout(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(TOKEN).apply()

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
}

data class AccountSnapshot(
    val name: String,
    val email: String,
    val state: String,
    val freeUsed: Int,
    val freeGranted: Int,
    val freeRemaining: Int,
    val productId: String,
    val obfuscatedAccountId: String,
    val billingAvailable: Boolean
)

data class SendAuthorization(val id: String, val duplicate: Boolean = false)

object AccountApi {
    suspend fun register(context: Context, name: String, email: String, password: String): String = request(context, "/api/auth/register", "POST", JSONObject()
        .put("name", name).put("email", email).put("password", password)).optString("developmentCode")

    suspend fun verify(context: Context, email: String, code: String): AccountSnapshot {
        acceptSession(context, request(context, "/api/auth/verify-email", "POST", JSONObject().put("email", email).put("code", code)))
        return me(context)
    }

    suspend fun login(context: Context, email: String, password: String): AccountSnapshot {
        acceptSession(context, request(context, "/api/auth/login", "POST", JSONObject().put("email", email).put("password", password)))
        return me(context)
    }

    suspend fun me(context: Context): AccountSnapshot {
        request(context, "/api/billing/devices/register", "POST", JSONObject()
            .put("installationId", AccountSessionStore.installationId(context)).put("name", android.os.Build.MODEL.take(100)))
        val json = request(context, "/api/billing/entitlement", "GET")
        val me = request(context, "/api/auth/me", "GET")
        val user = me.optJSONObject("user") ?: JSONObject()
        return snapshot(user, json)
    }

    suspend fun authorize(context: Context, callId: String, recipient: String, automatic: Boolean): SendAuthorization {
        val key = UUID.randomUUID().toString()
        val body = JSONObject().put("callId", callId).put("deviceId", AccountSessionStore.installationId(context))
            .put("recipientHash", sha256(recipient)).put("automatic", automatic)
        val result = request(context, "/api/billing/send-authorizations", "POST", body, mapOf("Idempotency-Key" to key))
        return SendAuthorization(result.optString("authorizationId"), result.optBoolean("duplicateRequest"))
    }

    suspend fun result(context: Context, authorizationId: String, status: String) {
        request(context, "/api/billing/send-authorizations/$authorizationId/result", "POST", JSONObject().put("status", status))
    }

    suspend fun deleteAccount(context: Context, password: String) {
        request(context, "/api/auth/me", "DELETE", JSONObject().put("password", password))
        AccountSessionStore.logout(context)
    }

    suspend fun logout(context: Context) {
        runCatching { request(context, "/api/auth/logout", "POST", JSONObject()) }
        AccountSessionStore.logout(context)
    }

    suspend fun verifyPlayPurchase(context: Context, productId: String, token: String): AccountSnapshot {
        request(context, "/api/billing/google-play/verify", "POST", JSONObject().put("productId", productId).put("purchaseToken", token))
        return me(context)
    }

    private fun acceptSession(context: Context, json: JSONObject): AccountSnapshot {
        val accessToken = json.optString("accessToken")
        require(accessToken.isNotBlank()) { "The server did not return a sign-in session." }
        AccountSessionStore.saveToken(context, accessToken)
        return snapshot(json.optJSONObject("user") ?: JSONObject(), json)
    }

    private fun snapshot(user: JSONObject, entitlement: JSONObject): AccountSnapshot = AccountSnapshot(
        name = user.optString("name"), email = user.optString("email"),
        state = entitlement.optString("state", "free"), freeUsed = entitlement.optInt("freeUsed"),
        freeGranted = entitlement.optInt("freeGranted", 500), freeRemaining = entitlement.optInt("freeRemaining"),
        productId = entitlement.optString("productId"), obfuscatedAccountId = entitlement.optString("obfuscatedAccountId"),
        billingAvailable = entitlement.optBoolean("billingAvailable")
    )

    private suspend fun request(context: Context, path: String, method: String, body: JSONObject? = null, headers: Map<String, String> = emptyMap()): JSONObject = withContext(Dispatchers.IO) {
        val base = AccountSessionStore.endpoint(context)
        require(base.isNotBlank()) { "Set the production backend HTTPS URL in the account setup first." }
        val connection = (URL("$base$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            AccountSessionStore.token(context).takeIf(String::isNotBlank)?.let { setRequestProperty("Authorization", "Bearer $it") }
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            if (body != null) { doOutput = true; setRequestProperty("Content-Type", "application/json") }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            if (status !in 200..299) throw IllegalStateException(serverMessage(json, status))
            json
        } finally { connection.disconnect() }
    }

    private fun serverMessage(json: JSONObject, status: Int): String = when (json.optString("error")) {
        "subscription_required" -> "Free WhatsApp quota is used. Subscribe in CallConnect AI to continue."
        "recipient_already_replied" -> "This caller already received an automatic reply."
        "account_auth_required", "account_session_expired" -> "Sign in to your CallConnect AI account again."
        "device_not_registered_to_account" -> "This phone is not linked to this account. Refresh account status."
        else -> json.optString("error").takeIf(String::isNotBlank) ?: "Backend request failed (HTTP $status)."
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
