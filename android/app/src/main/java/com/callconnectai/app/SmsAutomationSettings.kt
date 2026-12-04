package com.callconnectai.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.content.Intent
import android.app.PendingIntent
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.util.Locale

/** Per-install SMS rules. Message sending uses the SIM in this phone. */
object SmsAutomationSettings {
    const val ACTION_SMS_SENT = "com.callconnectai.app.action.SMS_SENT"
    const val ACTION_SMS_DELIVERED = "com.callconnectai.app.action.SMS_DELIVERED"
    private const val PREFS = "sms_automation"
    private const val ENABLED = "enabled"
    private const val MISSED_ENABLED = "missed_enabled"
    private const val ANSWERED_ENABLED = "answered_enabled"
    private const val MISSED_BODY = "missed_body"
    private const val ANSWERED_BODY = "answered_body"
    private const val OUTBOX = "outbox"
    private const val CALLBACKS = "sms_callbacks_v1"
    private const val RECIPIENTS = "recipient_history_v1"
    private const val HISTORY_BACKFILLED = "recipient_history_backfilled_v1"

    fun enabled(context: Context) = prefs(context).getBoolean(ENABLED, false)
    fun missedEnabled(context: Context) = prefs(context).getBoolean(MISSED_ENABLED, true)
    fun answeredEnabled(context: Context) = prefs(context).getBoolean(ANSWERED_ENABLED, false)
    fun missedBody(context: Context) = prefs(context).getString(MISSED_BODY, DEFAULT_MISSED) ?: DEFAULT_MISSED
    fun answeredBody(context: Context) = prefs(context).getString(ANSWERED_BODY, DEFAULT_ANSWERED) ?: DEFAULT_ANSWERED

    fun save(context: Context, enabled: Boolean, missedEnabled: Boolean, answeredEnabled: Boolean, missedBody: String, answeredBody: String) {
        prefs(context).edit()
            .putBoolean(ENABLED, enabled)
            .putBoolean(MISSED_ENABLED, missedEnabled)
            .putBoolean(ANSWERED_ENABLED, answeredEnabled)
            .putString(MISSED_BODY, missedBody.take(1600))
            .putString(ANSWERED_BODY, answeredBody.take(1600))
            .remove("consented_numbers")
            .apply()
    }

    /** Claims one call id once so WorkManager retries can never send duplicate SMS. */
    @Synchronized
    fun claimCall(context: Context, callId: String): Boolean {
        val prefs = prefs(context)
        val outbox = runCatching { JSONObject(prefs.getString(OUTBOX, "{}") ?: "{}") }.getOrDefault(JSONObject())
        if (outbox.has(callId)) return false
        outbox.put(callId, "sending")
        // Bound local history while retaining recent idempotency keys.
        val keys = outbox.keys().asSequence().toList()
        keys.take((keys.size - 500).coerceAtLeast(0)).forEach(outbox::remove)
        prefs.edit().putString(OUTBOX, outbox.toString()).apply()
        return true
    }

    @Synchronized
    fun finishCall(context: Context, callId: String, status: String) {
        val prefs = prefs(context)
        val outbox = runCatching { JSONObject(prefs.getString(OUTBOX, "{}") ?: "{}") }.getOrDefault(JSONObject())
        outbox.put(callId, status)
        prefs.edit().putString(OUTBOX, outbox.toString()).apply()
    }

    suspend fun sendForCall(context: Context, callId: String, phone: String?, callStatus: String) {
        if (!enabled(context)) return
        val body = when (callStatus) {
            "missed" -> if (missedEnabled(context)) missedBody(context) else return
            "answered" -> if (answeredEnabled(context)) answeredBody(context) else return
            else -> return
        }.trim()
        val recipient = normalize(context, phone) ?: return
        if (body.isBlank()) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            finishCall(context, callId, "failed_permission")
            return
        }
        backfillRecipientHistory(context)
        if (!claimCall(context, callId)) return
        if (!claimRecipient(context, recipient, callId)) {
            finishCall(context, callId, "skipped_duplicate")
            return
        }
        try {
            val manager = context.getSystemService(SmsManager::class.java)
                ?: throw IllegalStateException("Android SMS service is unavailable")
            val parts = manager.divideMessage(body)
            if (parts.isEmpty()) throw IllegalArgumentException("Android could not split this SMS")
            prepareCallbacks(context, callId, parts.size)
            val sentIntents = parts.indices.mapTo(ArrayList()) { part -> callbackIntent(context, callId, part, ACTION_SMS_SENT) }
            val deliveryIntents = parts.indices.mapTo(ArrayList()) { part -> callbackIntent(context, callId, part, ACTION_SMS_DELIVERED) }
            if (parts.size == 1) manager.sendTextMessage(recipient, null, parts.single(), sentIntents.single(), deliveryIntents.single())
            else manager.sendMultipartTextMessage(recipient, null, parts, sentIntents, deliveryIntents)
        } catch (_: SecurityException) {
            finishCall(context, callId, "failed_permission")
            releaseRecipient(context, recipient, callId)
        } catch (error: Exception) {
            finishCall(context, callId, "failed_submit")
            releaseRecipient(context, recipient, callId)
        }
    }

    /** Android calls this only after the SMS dispatcher reports each part's send result. */
    @Synchronized
    fun onPartSent(context: Context, callId: String, part: Int, resultCode: Int) {
        val prefs = prefs(context)
        val callbacks = runCatching { JSONObject(prefs.getString(CALLBACKS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val state = callbacks.optJSONObject(callId) ?: return
        val total = state.optInt("total", 0)
        if (part !in 0 until total) return
        val sentParts = state.optJSONArray("sentParts") ?: return
        if (sentParts.optBoolean(part)) return
        sentParts.put(part, true)
        if (resultCode != Activity.RESULT_OK) {
            state.put("partFailed_$part", true)
            if (state.optString("error").isBlank()) state.put("error", sendError(resultCode))
        }
        state.put("sentParts", sentParts)
        callbacks.put(callId, state)
        prefs.edit().putString(CALLBACKS, callbacks.toString()).apply()

        if ((0 until total).any { !sentParts.optBoolean(it) }) return
        val error = state.optString("error")
        if (error.isBlank()) {
            finishCall(context, callId, "sent")
            updateRecipientStateForCall(context, callId, "sent")
        } else {
            val successfulParts = (0 until total).count { !state.optBoolean("partFailed_$it") }
            finishCall(context, callId, if (successfulParts > 0) "failed_partial" else error)
            if (successfulParts > 0) updateRecipientStateForCall(context, callId, "uncertain")
            else updateRecipientStateForCall(context, callId, "failed", remove = true)
        }
    }

    /** A carrier delivery report, when available, is stronger than the send callback. */
    @Synchronized
    fun onPartDelivered(context: Context, callId: String, part: Int, resultCode: Int) {
        val prefs = prefs(context)
        val callbacks = runCatching { JSONObject(prefs.getString(CALLBACKS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val state = callbacks.optJSONObject(callId) ?: return
        val total = state.optInt("total", 0)
        if (part !in 0 until total) return
        val deliveredParts = state.optJSONArray("deliveredParts") ?: return
        if (deliveredParts.optBoolean(part)) return
        deliveredParts.put(part, true)
        if (resultCode != Activity.RESULT_OK) state.put("deliveryFailed_$part", true)
        state.put("deliveredParts", deliveredParts)
        callbacks.put(callId, state)
        prefs.edit().putString(CALLBACKS, callbacks.toString()).apply()
        if ((0 until total).all { deliveredParts.optBoolean(it) }) {
            val failed = (0 until total).any { state.optBoolean("deliveryFailed_$it") }
            finishCall(context, callId, if (failed) "failed_delivery" else "delivered")
        }
    }

    @Synchronized
    private fun prepareCallbacks(context: Context, callId: String, total: Int) {
        val prefs = prefs(context)
        val callbacks = runCatching { JSONObject(prefs.getString(CALLBACKS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val sent = org.json.JSONArray()
        val delivered = org.json.JSONArray()
        repeat(total) { sent.put(false); delivered.put(false) }
        callbacks.put(callId, JSONObject().put("total", total).put("sentParts", sent).put("deliveredParts", delivered))
        val keys = callbacks.keys().asSequence().toList()
        keys.take((keys.size - 500).coerceAtLeast(0)).forEach(callbacks::remove)
        prefs.edit().putString(CALLBACKS, callbacks.toString()).commit()
    }

    private fun callbackIntent(context: Context, callId: String, part: Int, action: String): PendingIntent {
        val intent = Intent(context, SmsStatusReceiver::class.java)
            .setAction(action)
            .setData(android.net.Uri.parse("callconnect-sms://$callId/${action.substringAfterLast('.')}/$part"))
            .putExtra(SmsStatusReceiver.EXTRA_CALL_ID, callId)
            .putExtra(SmsStatusReceiver.EXTRA_PART, part)
        return PendingIntent.getBroadcast(
            context,
            31 * callId.hashCode() + part,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun sendError(resultCode: Int): String = when (resultCode) {
        SmsManager.RESULT_ERROR_NO_SERVICE -> "failed_no_service"
        SmsManager.RESULT_ERROR_RADIO_OFF -> "failed_radio_off"
        SmsManager.RESULT_ERROR_NULL_PDU -> "failed_invalid_message"
        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "failed_carrier_limit"
        else -> "failed_carrier"
    }

    @Synchronized
    private fun updateRecipientStateForCall(context: Context, callId: String, state: String, remove: Boolean = false) {
        val prefs = prefs(context)
        val recipients = runCatching { JSONObject(prefs.getString(RECIPIENTS, "{}") ?: "{}") }.getOrDefault(JSONObject())
        val key = recipients.keys().asSequence().firstOrNull { recipients.optJSONObject(it)?.optString("callId") == callId } ?: return
        if (remove) recipients.remove(key) else recipients.optJSONObject(key)?.put("state", state)
        prefs.edit().putString(RECIPIENTS, recipients.toString()).apply()
    }

    private suspend fun backfillRecipientHistory(context: Context) {
        val preferences = prefs(context)
        if (preferences.getBoolean(HISTORY_BACKFILLED, false)) return
        val sentCallIds = runCatching {
            val outbox = JSONObject(preferences.getString(OUTBOX, "{}") ?: "{}")
            outbox.keys().asSequence()
                .filter { id -> outbox.optString(id) == "sent" }
                .toSet()
        }.getOrDefault(emptySet())
        val priorCalls = if (sentCallIds.isEmpty()) emptyList() else
            CallConnectDatabase.get(context).callRecordDao().recentForSmsHistory()
                .filter { it.id in sentCallIds }

        synchronized(this) {
            if (preferences.getBoolean(HISTORY_BACKFILLED, false)) return
            val recipients = runCatching { JSONObject(preferences.getString(RECIPIENTS, "{}") ?: "{}") }
                .getOrDefault(JSONObject())
            priorCalls.forEach { record ->
                val number = normalize(context, record.callerNumber) ?: return@forEach
                if (!recipients.has(number)) {
                    recipients.put(number, JSONObject().put("callId", record.id).put("state", "sent"))
                }
            }
            preferences.edit().putString(RECIPIENTS, recipients.toString())
                .putBoolean(HISTORY_BACKFILLED, true).commit()
        }
    }

    /** A permanent per-recipient claim prevents later calls from sending another automatic SMS. */
    @Synchronized
    private fun claimRecipient(context: Context, recipient: String, callId: String): Boolean {
        val preferences = prefs(context)
        val recipients = runCatching { JSONObject(preferences.getString(RECIPIENTS, "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        if (recipients.has(recipient)) return false
        recipients.put(recipient, JSONObject().put("callId", callId).put("state", "sending"))
        return preferences.edit().putString(RECIPIENTS, recipients.toString()).commit()
    }

    @Synchronized
    private fun releaseRecipient(context: Context, recipient: String, callId: String) {
        val preferences = prefs(context)
        val recipients = runCatching { JSONObject(preferences.getString(RECIPIENTS, "{}") ?: "{}") }
            .getOrDefault(JSONObject())
        if (recipients.optJSONObject(recipient)?.optString("callId") == callId) {
            recipients.remove(recipient)
            preferences.edit().putString(RECIPIENTS, recipients.toString()).apply()
        }
    }

    private fun normalize(context: Context, value: String?): String? {
        val raw = value.orEmpty().trim()
        val cleaned = raw.filter { it.isDigit() || it == '+' }
        val digits = cleaned.count(Char::isDigit)
        if (digits !in 8..15 || cleaned.count { it == '+' } > 1 || (cleaned.contains('+') && !cleaned.startsWith('+'))) return null
        if (cleaned.startsWith('+')) return cleaned
        val country = runCatching {
            val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            telephony?.simCountryIso?.takeIf(String::isNotBlank)
                ?: telephony?.networkCountryIso?.takeIf(String::isNotBlank)
                ?: Locale.getDefault().country
        }.getOrDefault(Locale.getDefault().country).uppercase(Locale.ROOT)
        return country.takeIf(String::isNotBlank)?.let { runCatching { PhoneNumberUtils.formatNumberToE164(cleaned, it) }.getOrNull() }
            ?: cleaned
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private const val DEFAULT_MISSED = "Thanks for calling. We missed your call and will get back to you shortly."
    private const val DEFAULT_ANSWERED = "Thanks for calling. We will follow up with you shortly."
}
