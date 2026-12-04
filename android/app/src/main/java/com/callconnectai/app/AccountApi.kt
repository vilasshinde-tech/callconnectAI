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
    private const val TOKEN = "access_token"
    private const val INSTALLATION = "installation_id"

    fun endpoint(): String = BuildConfig.CALLCONNECT_API_URL.trim().trimEnd('/')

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

    fun anonymousQuotaId(context: Context): String {
        val deviceId = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)
        val stableId = deviceId?.takeIf(String::isNotBlank)?.let { "callconnect-anonymous-quota:$it" }
            ?: "callconnect-anonymous-quota:${installationId(context)}"
        return UUID.nameUUIDFromBytes(stableId.toByteArray(Charsets.UTF_8)).toString()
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

data class AnonymousEntitlementSnapshot(
    val state: String,
    val freeUsed: Int,
    val freeGranted: Int,
    val freeRemaining: Int,
    val productId: String,
    val obfuscatedAccountId: String,
    val billingAvailable: Boolean
)

data class SendAuthorization(val id: String, val duplicate: Boolean = false, val anonymous: Boolean = false, val freeRemaining: Int? = null)

class AccountRequestException(val code: String, message: String) : IllegalStateException(message) {
    val requiresSignIn: Boolean
        get() = code in setOf("account_auth_required", "account_session_expired")
}

object AccountApi {
    suspend fun health(context: Context) = withContext(Dispatchers.IO) {
        val base = AccountSessionStore.endpoint()
        require(base.isNotBlank()) { "The CallConnect backend URL is missing from this build." }
        val connection = (URL("$base/health").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15_000
            readTimeout = 60_000
            setRequestProperty("Accept", "application/json")
        }
        try {
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            require(status in 200..299 && JSONObject(body).optBoolean("ok")) {
                "CallConnect service returned an unavailable response."
            }
        } finally {
            connection.disconnect()
        }
    }

    suspend fun register(context: Context, name: String, email: String, password: String): String = request(context, "/api/auth/register", "POST", JSONObject()
        .put("name", name).put("email", email).put("password", password)).optString("developmentCode")

    suspend fun resendVerification(context: Context, email: String): String =
        request(context, "/api/auth/resend-verification", "POST", JSONObject().put("email", email))
            .optString("developmentCode")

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
            .put("installationId", AccountSessionStore.installationId(context))
            .put("anonymousQuotaId", AccountSessionStore.anonymousQuotaId(context))
            .put("name", android.os.Build.MODEL.take(100)))
        CallConnectDatabase.get(context).callRecordDao().retryFailedSyncs()
        CallSyncScheduler.schedule(context)
        val json = request(context, "/api/billing/entitlement", "GET")
        val me = request(context, "/api/auth/me", "GET")
        val user = me.optJSONObject("user") ?: JSONObject()
        return snapshot(user, json)
    }

    suspend fun anonymousEntitlement(context: Context): AnonymousEntitlementSnapshot = anonymousSnapshot(request(
        context,
        "/api/billing/anonymous-entitlement?installationId=${AccountSessionStore.anonymousQuotaId(context)}",
        "GET"
    ))

    suspend fun anonymousFreeRemaining(context: Context): Int = anonymousEntitlement(context).freeRemaining

    suspend fun authorize(context: Context, callId: String, recipient: String, automatic: Boolean): SendAuthorization {
        val key = UUID.randomUUID().toString()
        val anonymous = AccountSessionStore.token(context).isBlank()
        val body = JSONObject().put("callId", callId).put("deviceId", if (anonymous) AccountSessionStore.anonymousQuotaId(context) else AccountSessionStore.installationId(context))
            .put("anonymousQuotaId", AccountSessionStore.anonymousQuotaId(context))
            .put("recipientHash", sha256(recipient)).put("automatic", automatic)
        val path = if (anonymous) "/api/billing/send-authorizations/anonymous" else "/api/billing/send-authorizations"
        val result = request(context, path, "POST", body, mapOf("Idempotency-Key" to key))
        return SendAuthorization(
            result.optString("authorizationId"), result.optBoolean("duplicateRequest"), anonymous,
            result.optJSONObject("entitlement")?.optInt("freeRemaining")
        )
    }

    suspend fun result(context: Context, authorizationId: String, status: String, anonymous: Boolean = false) {
        val body = JSONObject().put("status", status)
        val path = if (anonymous) {
            body.put("installationId", installationId(context))
            "/api/billing/send-authorizations/anonymous/$authorizationId/result"
        } else "/api/billing/send-authorizations/$authorizationId/result"
        request(context, path, "POST", body)
    }

    private fun installationId(context: Context): String = AccountSessionStore.anonymousQuotaId(context)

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

    suspend fun verifyAnonymousPlayPurchase(context: Context, productId: String, token: String): AnonymousEntitlementSnapshot {
        val response = request(context, "/api/billing/google-play/verify/anonymous", "POST", JSONObject()
            .put("installationId", AccountSessionStore.anonymousQuotaId(context))
            .put("productId", productId)
            .put("purchaseToken", token))
        return anonymousSnapshot(response.optJSONObject("entitlement") ?: response)
    }

    fun anonymousPlayAccountId(context: Context): String = sha256(
        "${BuildConfig.APPLICATION_ID}:anonymous:${AccountSessionStore.anonymousQuotaId(context)}"
    ).take(64)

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

    private fun anonymousSnapshot(entitlement: JSONObject) = AnonymousEntitlementSnapshot(
        state = entitlement.optString("state", "free"),
        freeUsed = entitlement.optInt("freeUsed"),
        freeGranted = entitlement.optInt("freeGranted", 500),
        freeRemaining = entitlement.optInt("freeRemaining", 500),
        productId = entitlement.optString("productId"),
        obfuscatedAccountId = entitlement.optString("obfuscatedAccountId"),
        billingAvailable = entitlement.optBoolean("billingAvailable")
    )

    private suspend fun request(context: Context, path: String, method: String, body: JSONObject? = null, headers: Map<String, String> = emptyMap()): JSONObject = withContext(Dispatchers.IO) {
        val base = AccountSessionStore.endpoint()
        require(base.isNotBlank()) { "The CallConnect backend URL is missing from this build." }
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
            if (status !in 200..299) throw AccountRequestException(json.optString("error"), serverMessage(json, status))
            json
        } finally { connection.disconnect() }
    }

    private fun serverMessage(json: JSONObject, status: Int): String = when (json.optString("error")) {
        "invalid_credentials" -> "Check your email address and password."
        "invalid_email" -> "Enter a valid email address."
        "email_already_registered", "email_already_verified" -> "This email already has an account. Sign in to continue."
        "email_verification_required" -> "Verify your email to sign in. You can request a new code below."
        "invalid_verification_code" -> "That code is incorrect. Check the email and try again."
        "verification_expired_request_new_code" -> "Request a new verification code."
        "email_verification_unavailable" -> "Sign-up email is not configured on the server yet. Please try again later."
        "verification_email_unavailable" -> "Email verification is temporarily unavailable. Please try again later."
        "verification_email_failed" -> "The email provider couldn't deliver the code. Please try again later."
        "subscription_required" -> "Free WhatsApp quota is used. Subscribe in CallConnect AI to continue."
        "play_verification_not_configured" -> "Google Play subscription verification is not configured on the server yet."
        "subscription_not_active" -> "Google Play has not confirmed an active subscription yet."
        "purchase_linked_to_another_installation", "purchase_linked_to_another_account" -> "This Google Play subscription is linked to a different CallConnect account or phone."
        "recipient_already_replied" -> "This caller already received an automatic reply."
        "account_auth_required", "account_session_expired" -> "Sign in to your CallConnect AI account again."
        "device_not_registered_to_account" -> "This phone is not linked to this account. Refresh account status."
        else -> if (status == 429) "Too many attempts. Try again later." else "CallConnect couldn't complete this request. Try again."
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
