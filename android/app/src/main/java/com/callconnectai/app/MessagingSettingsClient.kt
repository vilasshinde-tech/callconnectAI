package com.callconnectai.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class MessagingSettings(
    val provider: String,
    val messagingEnabled: Boolean,
    val answeredEnabled: Boolean,
    val cloudApiConfigured: Boolean,
    val missedBody: String,
    val answeredBody: String,
    val missedTemplateName: String,
    val answeredTemplateName: String
)

object MessagingSettingsClient {
    suspend fun load(endpoint: String, token: String): MessagingSettings = withContext(Dispatchers.IO) {
        val json = request(endpoint, token, "GET", "/api/settings")
        val templates = json.getJSONArray("templates")
        fun template(id: String): JSONObject = (0 until templates.length())
            .map { templates.getJSONObject(it) }
            .firstOrNull { it.optString("id") == id } ?: JSONObject()
        val missed = template("missed")
        val answered = template("answered")
        MessagingSettings(
            json.optString("provider", "personal"),
            json.optBoolean("messagingEnabled"),
            json.optBoolean("answeredEnabled"),
            json.optBoolean("cloudApiConfigured"),
            missed.optString("body"),
            answered.optString("body"),
            missed.optString("providerTemplateName", "callconnect_missed"),
            answered.optString("providerTemplateName", "callconnect_answered")
        )
    }

    suspend fun save(endpoint: String, token: String, settings: MessagingSettings) = withContext(Dispatchers.IO) {
        request(endpoint, token, "PUT", "/api/settings", JSONObject()
            .put("messagingEnabled", settings.messagingEnabled)
            .put("answeredEnabled", settings.answeredEnabled)
            .put("provider", settings.provider))
        request(endpoint, token, "PUT", "/api/templates/missed", JSONObject()
            .put("body", settings.missedBody)
            .put("providerTemplateName", settings.missedTemplateName)
            .put("enabled", true))
        request(endpoint, token, "PUT", "/api/templates/answered", JSONObject()
            .put("body", settings.answeredBody)
            .put("providerTemplateName", settings.answeredTemplateName)
            .put("enabled", true))
    }

    suspend fun setConsent(endpoint: String, token: String, phone: String, consented: Boolean) = withContext(Dispatchers.IO) {
        request(endpoint, token, "PUT", "/api/consents/${java.net.URLEncoder.encode(phone, "UTF-8")}", JSONObject().put("consented", consented))
    }

    private fun request(endpoint: String, token: String, method: String, path: String, body: JSONObject? = null): JSONObject {
        val connection = (URL(endpoint.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 6000
            readTimeout = 8000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (status !in 200..299) throw IllegalStateException("Service returned HTTP $status: ${runCatching { JSONObject(response).optString("error") }.getOrDefault("request failed")}")
            return if (response.isBlank()) JSONObject() else JSONObject(response)
        } finally {
            connection.disconnect()
        }
    }
}
