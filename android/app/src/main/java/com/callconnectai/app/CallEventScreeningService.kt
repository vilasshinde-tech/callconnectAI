package com.callconnectai.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Observes incoming-call metadata only; never blocks, rejects, records, or answers calls. */
class CallEventScreeningService : CallScreeningService() {
    override fun onScreenCall(callDetails: Call.Details) {
        val isIncoming = callDetails.callDirection == Call.Details.DIRECTION_INCOMING
        // Always answer Telecom promptly and leave the call behavior unchanged.
        val response = CallResponse.Builder()
            .setDisallowCall(false)
            .setRejectCall(false)
            .setSilenceCall(false)
            .setSkipCallLog(false)
            .setSkipNotification(false)
            .build()
        respondToCall(callDetails, response)
        if (!isIncoming) return

        val number = callDetails.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
        val occurredAt = callDetails.creationTimeMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
        // Telecom can deliver the same screening callback more than once. A stable
        // ID lets Room/WorkManager collapse duplicate callbacks for this exact call.
        val normalizedNumber = number.orEmpty().filter(Char::isDigit).takeLast(10)
        val id = UUID.nameUUIDFromBytes("$normalizedNumber|$occurredAt".toByteArray()).toString()
        // At ring time, record only. The phone-state receiver starts outcome
        // reconciliation after Telecom reports IDLE, so no reply is sent while ringing.
        runBlocking(Dispatchers.IO) {
            CallConnectDatabase.get(applicationContext).callRecordDao()
                .upsert(CallRecord(id, number, "incoming", occurredAt))
        }

        createNotificationChannel()
        val label = number ?: "Number unavailable"
        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_call_incoming)
            .setContentTitle("Incoming call detected")
            .setContentText(label)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setAutoCancel(true)
            .build()
        try { NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notification) }
        catch (_: SecurityException) { /* Notifications may be denied by the user. */ }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Call events", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    companion object {
        private const val CHANNEL_ID = "incoming_calls"
        private const val NOTIFICATION_ID = 1001
    }
}


