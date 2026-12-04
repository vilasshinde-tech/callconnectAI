package com.callconnectai.app

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.net.Uri
import android.provider.Settings
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import android.view.accessibility.AccessibilityManager
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import androidx.room.withTransaction
import java.util.Locale

/** On-device WhatsApp UI automation. Off by default and requires an explicit Accessibility grant. */
object WhatsAppUiAutomationSettings {
    private const val PREFS = "whatsapp_ui_automation"
    private const val MODE = "mode"
    private const val ENABLED = "enabled"
    private const val PENDING = "pending"
    private const val AUTOMATIC_QUEUE = "automatic_queue"
    private const val LAST_STATUS = "last_status"
    private const val SUBSCRIPTION_REQUIRED = "subscription_required_pending"
    private const val RECIPIENT_HISTORY_BACKFILLED = "recipient_history_backfilled_v1"
    private val recipientHistoryMutex = Mutex()

    fun mode(context: Context): String {
        val settings = prefs(context)
        val storedMode = settings.getString(MODE, "manual") ?: "manual"
        // Older UI builds let the automatic switch be on while the manual radio
        // selection stayed saved. Treat the user's enabled switch as intent to auto-send.
        return if (settings.getBoolean(ENABLED, false)) "automatic" else storedMode
    }
    fun enabled(context: Context) = prefs(context).getBoolean(ENABLED, false)
    fun missedEnabled(context: Context) = prefs(context).getBoolean("missed_enabled", true)
    fun answeredEnabled(context: Context) = prefs(context).getBoolean("answered_enabled", false)
    fun missedBody(context: Context) = prefs(context).getString("missed_body", "Hello! I noticed your call. I may not be available right now. I will contact you soon. Thank you.") ?: ""
    fun answeredBody(context: Context) = prefs(context).getString("answered_body", "Thank you for calling. We will follow up with you soon.") ?: ""
    fun lastStatus(context: Context) = prefs(context).getString(LAST_STATUS, "") ?: ""

    fun save(
        context: Context,
        mode: String,
        enabled: Boolean,
        missedEnabled: Boolean,
        answeredEnabled: Boolean,
        missedBody: String,
        answeredBody: String
    ) {
        prefs(context).edit()
            .putString(MODE, if (enabled && mode == "automatic") "automatic" else "manual")
            .putBoolean(ENABLED, enabled)
            .putBoolean("missed_enabled", missedEnabled)
            .putBoolean("answered_enabled", answeredEnabled)
            .putString("missed_body", missedBody)
            .putString("answered_body", answeredBody)
            .apply()
    }

    fun isServiceEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val expected = ComponentName(context, WhatsAppAutoSendAccessibilityService::class.java).flattenToString()
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.let { service -> ComponentName(service.packageName, service.name).flattenToString() == expected } }
    }

    fun accessibilitySettingsIntent(context: Context): Intent {
        // Android's Settings app accepts the service component on its details action.
        // Keep the generic list as a caller-side fallback for OEMs that block this hidden action.
        return Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME,
                ComponentName(context, WhatsAppAutoSendAccessibilityService::class.java).flattenToString())
    }

    suspend fun sendForCall(context: Context, callId: String, phone: String?, callStatus: String) {
        if (mode(context) != "automatic" || !enabled(context)) return
        if (callStatus == "missed" && !missedEnabled(context)) return
        if (callStatus == "answered" && !answeredEnabled(context)) return
        if (callStatus != "missed" && callStatus != "answered") return
        if (!isServiceEnabled(context)) {
            setStatus(context, "Skipped: enable CallConnect accessibility in Android Settings")
            return
        }
        val target = whatsappNumber(context, phone.orEmpty())
        if (target.length < 8) {
            setStatus(context, "Skipped: caller number is unavailable")
            return
        }
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (keyguard.isKeyguardLocked) {
            setStatus(context, "Skipped: unlock the phone before the automatic WhatsApp send")
            return
        }
        val body = (if (callStatus == "missed") missedBody(context) else answeredBody(context)).trim()
        if (body.isBlank()) {
            setStatus(context, "Skipped: the selected message is blank")
            return
        }

        val settings = prefs(context)
        if (settings.getStringSet("handled_auto_call_ids", emptySet())?.contains(callId) == true) return
        val database = CallConnectDatabase.get(context)
        ensureLegacyRecipientHistory(context, database)
        val recipientReserved = database.callRecordDao().reserveWhatsAppRecipient(
            WhatsAppRecipientGuard(
                recipientKey = target,
                callId = callId,
                state = "reserved",
                reservedAt = System.currentTimeMillis()
            )
        )
        if (!recipientReserved) {
            recordDelivery(context, callId, "skipped_duplicate")
            setStatus(context, "Already sent an automatic WhatsApp reply to this number. Skipping this call.")
            return
        }

        val authorization = try {
            AccountApi.authorize(context, callId, target, automatic = true)
        } catch (error: Exception) {
            database.callRecordDao().releaseWhatsAppRecipient(target, callId)
            if ((error as? AccountRequestException)?.code == "subscription_required") {
                prefs(context).edit().putBoolean(SUBSCRIPTION_REQUIRED, true).apply()
            }
            setStatus(context, "WhatsApp not opened: ${error.message ?: "free message quota is unavailable"}")
            return
        }

        val payload = JSONObject().put("callId", callId).put("phone", target).put("body", body)
            // The direct WhatsApp link routes to this exact number. A saved contact's
            // chat header shows its name instead of digits, so screen-text verification
            // can strand a valid chat at the draft stage.
            .put("verifyPhone", false).put("queuedAt", System.currentTimeMillis())
            .put("authorizationId", authorization.id).put("anonymousAuthorization", authorization.anonymous)
        val openNow = synchronized(this) {
            val settings = prefs(context)
            val handledIds = settings.getStringSet("handled_auto_call_ids", emptySet())
                ?.toMutableSet() ?: mutableSetOf()
            if (callId in handledIds) return
            handledIds += callId
            while (handledIds.size > 250) handledIds.remove(handledIds.first())
            val current = pending(context)
            val editor = settings.edit().putStringSet("handled_auto_call_ids", handledIds)
                .putString("last_call_id", callId)
            val shouldOpen = if (current == null) {
                editor.putString(PENDING, payload.toString())
                    .putString(LAST_STATUS, "Opening the caller's WhatsApp chat…")
                true
            } else {
                val queue = runCatching { JSONArray(settings.getString(AUTOMATIC_QUEUE, "[]")) }
                    .getOrDefault(JSONArray())
                if (current.optString("callId") != callId && !queueContains(queue, callId)) queue.put(payload)
                editor.putString(AUTOMATIC_QUEUE, queue.toString())
                    .putString(LAST_STATUS, "Another WhatsApp reply is in progress. This caller is queued next.")
                false
            }
            editor.apply()
            shouldOpen
        }
        recordDelivery(context, callId, "pending")
        if (openNow) setStatus(context, "Waiting for CallConnect accessibility to open the WhatsApp chat…")
    }

    /** Queue an explicitly user-triggered row send so the Accessibility service can tap Send once. */
    fun queueManual(context: Context, callId: String, phone: String?, body: String, image: Uri? = null, authorizationId: String = "", anonymousAuthorization: Boolean = false): Boolean {
        if (!isServiceEnabled(context)) return false
        val target = whatsappNumber(context, phone.orEmpty())
        val message = body.trim()
        if (target.length < 8 || message.isBlank()) return false
        val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
        if (keyguard.isKeyguardLocked) {
            setStatus(context, "Unlock the phone before sending the WhatsApp message")
            return false
        }
        val manualId = "manual:$callId:${System.currentTimeMillis()}"
        synchronized(this) {
            val settings = prefs(context)
            if (settings.getString(PENDING, null) != null) {
                setStatus(context, "Another WhatsApp send is still open; finish it before starting another")
                return false
            }
            val payload = JSONObject().put("callId", manualId).put("phone", target).put("body", message)
                .put("queuedAt", System.currentTimeMillis()).put("authorizationId", authorizationId)
                .put("anonymousAuthorization", anonymousAuthorization)
            if (image != null) payload.put("imageUri", image.toString()).put("verifyPhone", true)
            else payload.put("verifyPhone", false)
            settings.edit().putString(PENDING, payload.toString()).putString(LAST_STATUS, "Opening WhatsApp for this call…").apply()
        }
        val intent = if (image == null) {
            Intent(Intent.ACTION_VIEW, Uri.parse("whatsapp://send?phone=$target&text=${Uri.encode(message)}"))
                .setPackage("com.whatsapp")
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, image)
                putExtra(Intent.EXTRA_TEXT, message)
                clipData = android.content.ClipData.newUri(context.contentResolver, "Call follow-up image", image)
                setPackage("com.whatsapp")
            }
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        runCatching {
            context.startActivity(intent)
            return true
        }.onFailure {
            finish(context, manualId, "Could not open WhatsApp; make sure it is installed")
        }
        return false
    }

    fun pending(context: Context): JSONObject? = runCatching {
        prefs(context).getString(PENDING, null)?.let(::JSONObject)
    }.getOrNull()

    /** Claims a one-time chat launch so the bound AccessibilityService owns foreground UI work. */
    @Synchronized
    fun claimAutomaticLaunch(context: Context, callId: String): JSONObject? {
        val current = pending(context) ?: return null
        if (current.optString("callId") != callId || current.optBoolean("launchAttempted")) return null
        current.put("launchAttempted", true).put("launchAttemptedAt", System.currentTimeMillis())
        prefs(context).edit().putString(PENDING, current.toString()).apply()
        return current
    }

    fun hasQueuedAutomatic(context: Context): Boolean = runCatching {
        JSONArray(prefs(context).getString(AUTOMATIC_QUEUE, "[]")).length() > 0
    }.getOrDefault(false)

    fun clearStalePending(context: Context) {
        var expired: JSONObject? = null
        synchronized(this) {
            val settings = prefs(context)
            val current = pending(context) ?: return
            val queuedAt = current.optLong("queuedAt", 0L)
            if (queuedAt == 0L || System.currentTimeMillis() - queuedAt > 120_000L) {
                expired = current
                val mayHaveSent = current.optBoolean("sendTapped") || current.optBoolean("sendAttemptStarted")
                val status = if (mayHaveSent) {
                    "WhatsApp send could not be confirmed. Check the chat before retrying."
                } else {
                    "Previous WhatsApp send expired. Tap the call again to retry."
                }
                settings.edit().remove(PENDING).remove("click_claimed")
                    .putString(LAST_STATUS, status)
                    .apply()
            }
        }
        expired?.let { task ->
            val callId = task.optString("callId")
            if (callId.isNotBlank() && !callId.startsWith("manual:")) {
            recordAutomaticOutcome(
                    context,
                    callId,
                    task.optString("phone").takeIf(String::isNotBlank),
                    "failed",
                    task.optBoolean("sendTapped") || task.optBoolean("sendAttemptStarted"),
                    task.optString("authorizationId"), task.optBoolean("anonymousAuthorization")
                )
            }
            startNextAutomatic(context)
        }
    }

    /** Resume persisted work after Android reconnects the Accessibility service. */
    fun resumeQueuedAutomatic(context: Context) {
        if (pending(context) == null && hasQueuedAutomatic(context)) startNextAutomatic(context)
    }

    @Synchronized
    fun claimPending(context: Context, callId: String): Boolean {
        val settings = prefs(context)
        val current = pending(context) ?: return false
        if (current.optString("callId") != callId || settings.getBoolean("click_claimed", false)) return false
        settings.edit().putBoolean("click_claimed", true).apply()
        return true
    }

    @Synchronized
    fun releasePendingClaim(context: Context, callId: String) {
        val current = pending(context) ?: return
        if (current.optString("callId") == callId) prefs(context).edit().remove("click_claimed").apply()
    }

    @Synchronized
    fun prepareSend(context: Context, callId: String, messageCountBeforeSend: Int) {
        val current = pending(context) ?: return
        if (current.optString("callId") != callId) return
        current.put("messageCountBeforeSend", messageCountBeforeSend)
        prefs(context).edit().putString(PENDING, current.toString()).apply()
    }

    /** Persist the at-most-once boundary before the Accessibility service activates Send. */
    @Synchronized
    fun markSendAttemptStarted(context: Context, callId: String): Boolean {
        val current = pending(context) ?: return false
        if (current.optString("callId") != callId) return false
        current.put("sendAttemptStarted", true).put("sendAttemptStartedAt", System.currentTimeMillis())
        return prefs(context).edit().putString(PENDING, current.toString()).commit()
    }

    @Synchronized
    fun clearSendAttemptStarted(context: Context, callId: String) {
        val current = pending(context) ?: return
        if (current.optString("callId") != callId || current.optBoolean("sendTapped")) return
        current.remove("sendAttemptStarted")
        current.remove("sendAttemptStartedAt")
        prefs(context).edit().putString(PENDING, current.toString()).apply()
    }

    fun markSendTapped(context: Context, callId: String) {
        synchronized(this) {
            val current = pending(context) ?: return
            if (current.optString("callId") != callId) return
            current.put("sendTapped", true)
                .put("sendTappedAt", System.currentTimeMillis())
                .put("tapAttempts", current.optInt("tapAttempts") + 1)
            prefs(context).edit().putString(PENDING, current.toString()).putString(LAST_STATUS, "WhatsApp is sending; waiting for confirmation…").apply()
        }
    }

    fun markDraftVisible(context: Context, callId: String) {
        synchronized(this) {
            val current = pending(context) ?: return
            if (current.optString("callId") != callId || current.optBoolean("draftSeen")) return
            current.put("draftSeen", true)
            prefs(context).edit().putString(PENDING, current.toString()).apply()
        }
    }

    @Synchronized
    fun claimDraftFillAttempt(context: Context, callId: String, maxAttempts: Int = 4): Boolean {
        val current = pending(context) ?: return false
        if (current.optString("callId") != callId) return false
        val attempts = current.optInt("draftFillAttempts")
        if (attempts >= maxAttempts) return false
        current.put("draftFillAttempts", attempts + 1)
        prefs(context).edit().putString(PENDING, current.toString()).apply()
        return true
    }

    @Synchronized
    fun finish(context: Context, callId: String, status: String) {
        val settings = prefs(context)
        val current = pending(context)
        var completedCurrent = false
        var recipientKey: String? = null
        var sendTapped = false
        if (current?.optString("callId") == callId) {
            recipientKey = current.optString("phone").takeIf(String::isNotBlank)
            sendTapped = current.optBoolean("sendTapped") || current.optBoolean("sendAttemptStarted")
            settings.edit().remove(PENDING).remove("click_claimed").apply()
            val delivery = if (status.startsWith("Message sent.")) "sent" else "failed"
            recordAutomaticOutcome(context, callId, recipientKey, delivery, sendTapped, current.optString("authorizationId"), current.optBoolean("anonymousAuthorization"))
            completedCurrent = true
        }
        if (completedCurrent || current == null) setStatus(context, status)
        if (completedCurrent) startNextAutomatic(context)
    }

    private fun queueContains(queue: JSONArray, callId: String): Boolean =
        (0 until queue.length()).any { queue.optJSONObject(it)?.optString("callId") == callId }

    private fun startNextAutomatic(context: Context) {
        // Let WhatsApp finish its send transition before changing the active task.
        // This also avoids an old Home-screen return interrupting the next chat.
        Handler(Looper.getMainLooper()).postDelayed({ startNextAutomaticNow(context) }, 2_600L)
    }

    private fun startNextAutomaticNow(context: Context) {
        val next = synchronized(this) {
            val settings = prefs(context)
            if (pending(context) != null) return
            val queue = runCatching { JSONArray(settings.getString(AUTOMATIC_QUEUE, "[]")) }
                .getOrDefault(JSONArray())
            if (queue.length() == 0) return
            val task = queue.optJSONObject(0)
            val remaining = JSONArray()
            for (index in 1 until queue.length()) queue.optJSONObject(index)?.let(remaining::put)
            settings.edit()
                .putString(PENDING, task?.put("queuedAt", System.currentTimeMillis())?.toString())
                .putString(AUTOMATIC_QUEUE, remaining.toString())
                .putString(LAST_STATUS, if (task == null) "Discarded an invalid queued WhatsApp reply." else "Opening the next caller's WhatsApp chat…")
                .apply()
            task
        }
        // The bound AccessibilityService observes PENDING and opens the next chat itself.
        if (next == null && hasQueuedAutomatic(context)) startNextAutomatic(context)
    }

    private fun recordDelivery(context: Context, callId: String, delivery: String) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                CallConnectDatabase.get(context).callRecordDao().updateWhatsAppDelivery(
                    callId,
                    delivery,
                    if (delivery == "sent") System.currentTimeMillis() else null
                )
            }
        }
    }

    private fun recordAutomaticOutcome(
        context: Context,
        callId: String,
        recipientKey: String?,
        delivery: String,
        sendTapped: Boolean,
        authorizationId: String,
        anonymousAuthorization: Boolean
    ) {
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val database = CallConnectDatabase.get(context)
                database.withTransaction {
                    database.callRecordDao().updateWhatsAppDelivery(
                        callId,
                        delivery,
                        if (delivery == "sent") System.currentTimeMillis() else null
                    )
                    if (!recipientKey.isNullOrBlank()) {
                        when {
                            delivery == "sent" -> database.callRecordDao().markWhatsAppRecipientSent(
                                recipientKey, callId, System.currentTimeMillis()
                            )
                            sendTapped -> database.callRecordDao().markWhatsAppRecipientUncertain(recipientKey, callId)
                            else -> database.callRecordDao().releaseWhatsAppRecipient(recipientKey, callId)
                        }
                    }
                }
            }
            if (authorizationId.isNotBlank()) {
                runCatching {
                    AccountApi.result(context, authorizationId, when {
                        delivery == "sent" -> "confirmed"
                        sendTapped -> "uncertain"
                        else -> "failed_before_send"
                    }, anonymousAuthorization)
                }
            }
        }
    }

    private suspend fun ensureLegacyRecipientHistory(context: Context, database: CallConnectDatabase) {
        val preferences = prefs(context)
        if (preferences.getBoolean(RECIPIENT_HISTORY_BACKFILLED, false)) return
        recipientHistoryMutex.withLock {
            if (preferences.getBoolean(RECIPIENT_HISTORY_BACKFILLED, false)) return
            val dao = database.callRecordDao()
            val legacyNumbers = dao.legacyWhatsAppSentNumbers().distinct()
            legacyNumbers.forEach { rawNumber ->
                val key = whatsappNumber(context, rawNumber)
                if (key.length >= 8) {
                    dao.insertWhatsAppRecipientGuard(
                        WhatsAppRecipientGuard(
                            recipientKey = key,
                            callId = "legacy-sent-history",
                            state = "sent",
                            reservedAt = System.currentTimeMillis(),
                            sentAt = System.currentTimeMillis()
                        )
                    )
                }
            }
            preferences.edit().putBoolean(RECIPIENT_HISTORY_BACKFILLED, true).commit()
        }
    }

    fun setStatus(context: Context, status: String) {
        prefs(context).edit().putString(LAST_STATUS, status).apply()
    }

    fun consumeSubscriptionRequired(context: Context): Boolean {
        val settings = prefs(context)
        if (!settings.getBoolean(SUBSCRIPTION_REQUIRED, false)) return false
        settings.edit().remove(SUBSCRIPTION_REQUIRED).commit()
        return true
    }

    /** WhatsApp click-to-chat expects international digits; call logs are often local-format. */
    private fun whatsappNumber(context: Context, value: String): String {
        val raw = value.trim()
        val rawDigits = digits(raw)
        if (raw.startsWith("+")) return rawDigits
        if (raw.startsWith("00")) return rawDigits.drop(2)

        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val countryIso = runCatching {
            telephony?.simCountryIso?.takeIf(String::isNotBlank)
                ?: telephony?.networkCountryIso?.takeIf(String::isNotBlank)
                ?: Locale.getDefault().country
        }.getOrDefault(Locale.getDefault().country).uppercase(Locale.ROOT)
        val e164 = countryIso.takeIf(String::isNotBlank)?.let { iso ->
            runCatching { PhoneNumberUtils.formatNumberToE164(raw, iso) }.getOrNull()
        }
        return digits(e164 ?: raw)
    }

    private fun digits(value: String): String = value.filter(Char::isDigit)
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
