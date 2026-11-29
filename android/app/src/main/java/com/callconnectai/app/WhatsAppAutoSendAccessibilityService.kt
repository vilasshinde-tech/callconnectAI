package com.callconnectai.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.graphics.Rect
import android.graphics.Path
import android.accessibilityservice.GestureDescription
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/** UI sender: acts only in WhatsApp and only when the queued caller number and exact draft are visible. */
class WhatsAppAutoSendAccessibilityService : AccessibilityService() {
    private val tag = "CallConnectWA"
    private var lastRootAvailable: Boolean? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var confirmationScheduledFor: String? = null
    private var draftRetryScheduledFor: String? = null
    private var draftRetryCallId: String? = null
    private var draftRetryCount = 0
    private var lastWaitStatus: String? = null
    private var returnScheduledFor: String? = null
    private val pendingPoll = object : Runnable {
        override fun run() {
            WhatsAppUiAutomationSettings.clearStalePending(this@WhatsAppAutoSendAccessibilityService)
            val task = WhatsAppUiAutomationSettings.pending(this@WhatsAppAutoSendAccessibilityService)
            if (task != null) {
                val callId = task.optString("callId")
                val queuedAt = task.optLong("queuedAt", System.currentTimeMillis())
                if (!task.optBoolean("sendTapped") &&
                    System.currentTimeMillis() - queuedAt >= AUTO_SEND_DEADLINE_MS
                ) {
                    WhatsAppUiAutomationSettings.finish(
                        this@WhatsAppAutoSendAccessibilityService,
                        callId,
                        "WhatsApp did not open a usable chat in time. No message was confirmed sent."
                    )
                    returnToHomeScreen(callId)
                    mainHandler.postDelayed(this, 1_000L)
                    return
                }
                val root = whatsAppRoot()
                if (lastRootAvailable != (root != null)) {
                    lastRootAvailable = root != null
                    Log.i(tag, "Pending send; WhatsApp accessibility root available=${root != null}")
                }
                if (root != null) {
                    processPendingSend(
                        task,
                        task.optString("callId"),
                        task.optString("body"),
                        task.optString("phone").filter(Char::isDigit),
                        root
                    )
                } else {
                    val launchTask = WhatsAppUiAutomationSettings.claimAutomaticLaunch(this@WhatsAppAutoSendAccessibilityService, callId)
                    if (launchTask != null) {
                        val launchIntent = Intent(
                            Intent.ACTION_VIEW,
                            android.net.Uri.parse(
                                "whatsapp://send?phone=${launchTask.optString("phone")}&text=${android.net.Uri.encode(launchTask.optString("body"))}"
                            )
                        ).setPackage("com.whatsapp")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        Log.i(tag, "Opening the queued WhatsApp chat from the enabled AccessibilityService")
                        runCatching { startActivity(launchIntent) }.onFailure {
                            WhatsAppUiAutomationSettings.finish(this@WhatsAppAutoSendAccessibilityService, callId, "Could not open WhatsApp; make sure it is installed")
                            returnToHomeScreen(callId)
                        }
                    } else {
                        updateWaitStatus(callId, "Waiting for WhatsApp to expose its chat screen…")
                    }
                }
            }
            mainHandler.postDelayed(this, if (task == null) 1_000L else 500L)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        Log.i(tag, "Accessibility service connected")
        serviceInfo = serviceInfo.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        mainHandler.removeCallbacks(pendingPoll)
        mainHandler.post(pendingPoll)
        if (WhatsAppUiAutomationSettings.pending(this) == null) {
            if (WhatsAppUiAutomationSettings.lastStatus(this).isBlank()) {
                WhatsAppUiAutomationSettings.setStatus(this, "WhatsApp automation ready")
            }
            WhatsAppUiAutomationSettings.resumeQueuedAutomatic(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val packageName = event.packageName?.toString() ?: return
        if (packageName != "com.whatsapp") return
        Log.d(tag, "WhatsApp accessibility event type=${event.eventType}")
        WhatsAppUiAutomationSettings.clearStalePending(this)
        val task = WhatsAppUiAutomationSettings.pending(this) ?: return
        val callId = task.optString("callId")
        val expectedBody = task.optString("body")
        val target = task.optString("phone").filter(Char::isDigit)
        val root = whatsAppRoot() ?: return
        processPendingSend(task, callId, expectedBody, target, root)
    }

    private fun whatsAppRoot(): AccessibilityNodeInfo? {
        rootInActiveWindow?.takeIf { it.packageName?.toString() == "com.whatsapp" }?.let { return it }
        return windows.asSequence()
            .mapNotNull { window -> runCatching { window.root }.getOrNull() }
            .firstOrNull { it.packageName?.toString() == "com.whatsapp" }
    }

    private fun processPendingSend(
        task: org.json.JSONObject,
        callId: String,
        expectedBody: String,
        target: String,
        root: AccessibilityNodeInfo
    ) {
        if (returnScheduledFor != callId) returnScheduledFor = null
        val queuedAt = task.optLong("queuedAt", System.currentTimeMillis())
        if (System.currentTimeMillis() - queuedAt >= AUTO_SEND_DEADLINE_MS && !task.optBoolean("sendTapped")) {
            WhatsAppUiAutomationSettings.finish(this, callId, "Timed out before WhatsApp accepted the message; it was not confirmed sent.")
            returnToHomeScreen(callId)
            return
        }
        if (!task.optBoolean("sendTapped") && isUnavailableRecipientScreen(root)) {
            WhatsAppUiAutomationSettings.finish(
                this,
                callId,
                "This number does not appear to have WhatsApp. No WhatsApp message was sent."
            )
            returnToHomeScreen(callId)
            return
        }
        if (task.optBoolean("sendTapped")) {
            if (isSendConfirmed(root, expectedBody, task)) {
                WhatsAppUiAutomationSettings.finish(this, callId, "Message sent. Returning to Home screen.")
                confirmationScheduledFor = null
                returnToHomeScreen(callId)
                return
            }
            scheduleConfirmation(callId, expectedBody, task.optLong("sendTappedAt", System.currentTimeMillis()))
            return
        }

        val editor = findEditor(root)
        val editorText = editor?.text?.toString()?.trim().orEmpty()
        Log.d(tag, "WhatsApp draft state: editor=${editor != null}, textMatches=${editorText == expectedBody}, sendTapped=${task.optBoolean("sendTapped")}")
        if (editorText != expectedBody) {
            // If the user tapped WhatsApp's Send button themselves, the composer clears and
            // the exact caption appears in the chat. Return only after that visible transition.
            if (task.optBoolean("draftSeen") && containsExactText(root, expectedBody)) {
                WhatsAppUiAutomationSettings.finish(this, callId, "Message sent. Returning to Home screen.")
                returnToHomeScreen(callId)
            } else {
                val composerIsEmpty = editor != null &&
                    (editorText.isBlank() || editorText.equals("Message", ignoreCase = true))
                if (composerIsEmpty && WhatsAppUiAutomationSettings.claimDraftFillAttempt(this, callId)) {
                    val arguments = Bundle().apply {
                        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, expectedBody)
                    }
                    val filled = runCatching {
                        editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                        editor.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                    }.getOrDefault(false)
                    val filledFromClipboard = if (!filled) {
                        runCatching {
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("CallConnect reply", expectedBody))
                            editor.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                            editor.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                        }.getOrDefault(false)
                    } else false
                    updateWaitStatus(
                        callId,
                        if (filled || filledFromClipboard) "Filling the saved reply in WhatsApp…" else "WhatsApp rejected draft fill; retrying…"
                    )
                } else if (editor == null) {
                    updateWaitStatus(callId, "WhatsApp is open, but its message field is not accessible yet.")
                } else if (composerIsEmpty) {
                    updateWaitStatus(callId, "WhatsApp message field is still blank; retrying draft fill…")
                } else {
                    updateWaitStatus(callId, "WhatsApp has different text in the message field; left it untouched.")
                }
                scheduleDraftRetry(callId)
            }
            return
        }
        WhatsAppUiAutomationSettings.markDraftVisible(this, callId)
        if (task.optBoolean("verifyPhone") && !containsVisibleNumber(root, target.takeLast(8))) {
            updateWaitStatus(callId, "WhatsApp is open. Select and verify the caller chat to continue.")
            scheduleDraftRetry(callId)
            return
        }
        if (task.optString("imageUri").isNotBlank() && !hasLargeVisibleImage(root)) {
            updateWaitStatus(callId, "Waiting for the selected image preview in WhatsApp.")
            scheduleDraftRetry(callId)
            return
        }
        val sendButton = findNodeByResourceId(root, "com.whatsapp:id/send")
            ?: findSendButton(root)
            ?: findComposerAction(root)
        if (sendButton == null) {
            updateWaitStatus(callId, "WhatsApp draft is ready, but its Send button is not accessible yet.")
            scheduleDraftRetry(callId)
            return
        }
        if (!WhatsAppUiAutomationSettings.claimPending(this, callId)) {
            scheduleDraftRetry(callId)
            return
        }
        WhatsAppUiAutomationSettings.prepareSend(this, callId, countExactOutgoingMessages(root, expectedBody))
        if (!WhatsAppUiAutomationSettings.markSendAttemptStarted(this, callId)) {
            WhatsAppUiAutomationSettings.releasePendingClaim(this, callId)
            scheduleDraftRetry(callId)
            return
        }
        val clicked = clickSendButton(sendButton, task.optInt("tapAttempts") > 0)
        if (clicked) {
            Log.i(tag, "Send control activated")
            lastWaitStatus = null
            WhatsAppUiAutomationSettings.markSendTapped(this, callId)
            scheduleConfirmation(callId, expectedBody, System.currentTimeMillis())
        } else {
            WhatsAppUiAutomationSettings.clearSendAttemptStarted(this, callId)
            WhatsAppUiAutomationSettings.releasePendingClaim(this, callId)
            updateWaitStatus(callId, "WhatsApp Send tap did not register. You can tap Send yourself; CallConnect will return after it detects the sent message.")
            scheduleDraftRetry(callId)
        }
    }

    override fun onInterrupt() = Unit

    private fun containsVisibleNumber(node: AccessibilityNodeInfo, suffix: String): Boolean {
        if (suffix.length < 8) return false
        val visibleDigits = listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
            .joinToString(" ").filter(Char::isDigit)
        if (visibleDigits.contains(suffix)) return true
        for (index in 0 until node.childCount) {
            if (containsVisibleNumber(node.getChild(index) ?: continue, suffix)) return true
        }
        return false
    }

    /** Detect WhatsApp's unregistered-number/invite page instead of waiting until timeout. */
    private fun isUnavailableRecipientScreen(root: AccessibilityNodeInfo): Boolean {
        if (findEditor(root) != null) return false
        val visibleText = mutableListOf<String>()
        val resourceIds = mutableListOf<String>()
        fun collect(node: AccessibilityNodeInfo) {
            node.text?.toString()?.let(visibleText::add)
            node.contentDescription?.toString()?.let(visibleText::add)
            node.viewIdResourceName?.toString()?.let(resourceIds::add)
            for (index in 0 until node.childCount) {
                node.getChild(index)?.let(::collect)
            }
        }
        collect(root)
        val text = visibleText.joinToString(" ").lowercase()
        val explicitUnavailableText = listOf(
            "not on whatsapp",
            "isn't on whatsapp",
            "is not on whatsapp",
            "doesn't use whatsapp",
            "does not use whatsapp",
            "not using whatsapp",
            "invite to whatsapp",
            "no whatsapp account",
            "whatsapp par nahi",
            "whatsapp par nahin",
            "व्हाट्सऐप पर नहीं",
            "व्हाट्सएप पर नहीं"
        ).any(text::contains)
        val invitePageId = resourceIds.any { id ->
            val normalized = id.lowercase()
            normalized.endsWith("invite_to_whatsapp") ||
                normalized.endsWith("invite_not_on_whatsapp") ||
                normalized.endsWith("invite_contact")
        }
        return explicitUnavailableText || invitePageId
    }

    private fun findEditor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.className?.toString()?.contains("EditText", ignoreCase = true) == true && node.isEditable) return node
        for (index in 0 until node.childCount) findEditor(node.getChild(index) ?: continue)?.let { return it }
        return null
    }

    private fun findSendButton(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val label = listOfNotNull(node.text?.toString(), node.contentDescription?.toString()).joinToString(" ")
        val resource = node.viewIdResourceName.orEmpty()
        val labelledSend = label.trim().equals("send", ignoreCase = true) || label.contains("send message", ignoreCase = true)
        if (node.isClickable && (labelledSend || resource.contains("send", ignoreCase = true))) return node
        for (index in 0 until node.childCount) findSendButton(node.getChild(index) ?: continue)?.let { return it }
        return null
    }

    private fun findNodeByResourceId(node: AccessibilityNodeInfo, resourceId: String): AccessibilityNodeInfo? {
        if (node.viewIdResourceName == resourceId && node.isVisibleToUser && node.isEnabled) return node
        for (index in 0 until node.childCount) {
            findNodeByResourceId(node.getChild(index) ?: continue, resourceId)?.let { return it }
        }
        return null
    }

    /** WhatsApp may expose its composer send affordance as a non-clickable animated container. */
    private fun findComposerAction(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val resource = node.viewIdResourceName.orEmpty()
        val isComposerAction = resource.endsWith("conversation_entry_action_button") ||
            resource.endsWith("send_container")
        if (node.isVisibleToUser && isComposerAction) return node
        for (index in 0 until node.childCount) {
            findComposerAction(node.getChild(index) ?: continue)?.let { return it }
        }
        return null
    }

    private fun clickSendButton(button: AccessibilityNodeInfo, gestureFirst: Boolean): Boolean {
        if (gestureFirst && dispatchTap(button)) return true
        if (button.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        var parent = button.parent
        while (parent != null) {
            if (parent.isClickable && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            parent = parent.parent
        }
        return dispatchTap(button)
    }

    private fun dispatchTap(button: AccessibilityNodeInfo): Boolean {
        val bounds = Rect()
        button.getBoundsInScreen(bounds)
        if (bounds.isEmpty) return false
        val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
        return dispatchGesture(
            GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0L, 90L)).build(),
            null,
            null
        )
    }

    private fun updateWaitStatus(callId: String, status: String) {
        if (lastWaitStatus == status) return
        lastWaitStatus = status
        WhatsAppUiAutomationSettings.setStatus(this, status)
    }

    private fun containsExactText(node: AccessibilityNodeInfo, expected: String): Boolean {
        if (node.text?.toString()?.trim() == expected) return true
        for (index in 0 until node.childCount) {
            if (containsExactText(node.getChild(index) ?: continue, expected)) return true
        }
        return false
    }

    private fun countExactOutgoingMessages(node: AccessibilityNodeInfo, body: String): Int {
        val resource = node.viewIdResourceName.orEmpty()
        var count = if (resource.endsWith("message_text") && node.text?.toString()?.trim() == body) 1 else 0
        for (index in 0 until node.childCount) {
            count += countExactOutgoingMessages(node.getChild(index) ?: continue, body)
        }
        return count
    }

    private fun isSendConfirmed(root: AccessibilityNodeInfo, body: String, task: org.json.JSONObject): Boolean {
        if (!task.optBoolean("draftSeen") || body.isBlank()) return false
        val editorText = findEditor(root)?.text?.toString()?.trim().orEmpty()
        if (editorText == body) return false

        // A cleared composer alone does not prove delivery: WhatsApp could have lost
        // focus or cleared the draft. Require the exact message in a chat message row.
        return countExactOutgoingMessages(root, body) > task.optInt("messageCountBeforeSend", 0)
    }

    private fun hasLargeVisibleImage(node: AccessibilityNodeInfo): Boolean {
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val className = node.className?.toString().orEmpty()
        val description = node.contentDescription?.toString().orEmpty()
        val hasImageDescription = description.contains("image", ignoreCase = true) ||
            description.contains("photo", ignoreCase = true) || description.contains("thumbnail", ignoreCase = true)
        val isLargeImageView = className.contains("ImageView", ignoreCase = true) &&
            bounds.width() >= 180 && bounds.height() >= 180
        if (node.isVisibleToUser && (hasImageDescription || isLargeImageView)) return true
        for (index in 0 until node.childCount) {
            if (hasLargeVisibleImage(node.getChild(index) ?: continue)) return true
        }
        return false
    }

    private fun scheduleConfirmation(callId: String, body: String, tappedAt: Long) {
        if (confirmationScheduledFor == callId) return
        confirmationScheduledFor = callId
        mainHandler.postDelayed({ checkConfirmation(callId, body, tappedAt) }, 400L)
    }

    private fun checkConfirmation(callId: String, body: String, tappedAt: Long) {
        val task = WhatsAppUiAutomationSettings.pending(this)
        if (task?.optString("callId") != callId || !task.optBoolean("sendTapped")) {
            confirmationScheduledFor = null
            return
        }
        val root = whatsAppRoot()
        val editorText = root?.let(::findEditor)?.text?.toString()?.trim().orEmpty()
        val sent = root?.packageName?.toString() == "com.whatsapp" &&
            isSendConfirmed(root, body, task)
        if (sent) {
            Log.i(tag, "WhatsApp composer cleared after send; returning Home")
            WhatsAppUiAutomationSettings.finish(this, callId, "Message sent. Returning to Home screen.")
            confirmationScheduledFor = null
            returnToHomeScreen(callId)
            return
        }
        if (root?.packageName?.toString() == "com.whatsapp" && editorText == body &&
            System.currentTimeMillis() - tappedAt >= 3_000L
        ) {
            // Never tap Send a second time just because WhatsApp has not yet exposed
            // the sent bubble to Accessibility. The first tap may already have sent;
            // retrying here was creating duplicate customer messages.
            WhatsAppUiAutomationSettings.setStatus(
                this,
                "Waiting for WhatsApp to confirm the send. No automatic second tap will be made to avoid duplicates."
            )
        }
        val queuedAt = task.optLong("queuedAt", tappedAt)
        if (System.currentTimeMillis() - queuedAt >= AUTO_SEND_DEADLINE_MS) {
            WhatsAppUiAutomationSettings.finish(this, callId, "Timed out before WhatsApp confirmed the message; it was not confirmed sent.")
            confirmationScheduledFor = null
            returnToHomeScreen(callId)
            return
        }
        mainHandler.postDelayed({ checkConfirmation(callId, body, tappedAt) }, 500L)
    }

    private fun scheduleDraftRetry(callId: String) {
        if (draftRetryScheduledFor == callId) return
        if (draftRetryCallId != callId) {
            draftRetryCallId = callId
            draftRetryCount = 0
        }
        if (draftRetryCount >= 30) {
            updateWaitStatus(callId, "WhatsApp is open, but the Send button did not become ready. Tap Send manually to finish.")
            return
        }
        draftRetryScheduledFor = callId
        mainHandler.postDelayed({
            draftRetryScheduledFor = null
            val task = WhatsAppUiAutomationSettings.pending(this)
            if (task?.optString("callId") != callId || task.optBoolean("sendTapped")) return@postDelayed
            draftRetryCount += 1
            val root = whatsAppRoot()
            if (root != null) {
                val currentTask = WhatsAppUiAutomationSettings.pending(this) ?: return@postDelayed
                processPendingSend(currentTask, callId, currentTask.optString("body"), currentTask.optString("phone").filter(Char::isDigit), root)
            } else scheduleDraftRetry(callId)
        }, 500L)
    }

    private fun returnToHomeScreen(callId: String) {
        if (returnScheduledFor == callId) return
        if (WhatsAppUiAutomationSettings.hasQueuedAutomatic(this)) {
            Log.i(tag, "Another automatic call reply is queued; keeping WhatsApp open for the next chat")
            returnScheduledFor = callId
            return
        }
        returnScheduledFor = callId
        // Give WhatsApp a short moment to finish its send transition, then return
        // directly to the launcher without reopening CallConnect. MIUI may ignore
        // the accessibility global action, so also launch Android's Home activity.
        mainHandler.postDelayed({
            val wentHome = performGlobalAction(GLOBAL_ACTION_HOME)
            mainHandler.postDelayed({
                val homeIntent = Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val launcherPackage = packageManager.resolveActivity(homeIntent, 0)?.activityInfo?.packageName
                val currentPackage = rootInActiveWindow?.packageName?.toString()
                if (!wentHome || (launcherPackage != null && currentPackage != launcherPackage)) {
                    runCatching { startActivity(homeIntent) }
                }
            }, 500L)
        }, 2_000L)
    }

    companion object {
        // Reserve the final two seconds for the requested Home-screen return.
        private const val AUTO_SEND_DEADLINE_MS = 13_000L
    }
}
