package com.callconnectai.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.SystemClock
import android.provider.CallLog
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import androidx.work.Data
import androidx.work.OutOfQuotaPolicy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay

class ReconcileCallOutcomeWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val id = inputData.getString(KEY_CALL_ID) ?: return Result.failure()
        val call = CallConnectDatabase.get(applicationContext).callRecordDao().byId(id) ?: return Result.success()
        if (ContextCompat.checkSelfPermission(applicationContext, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            CallConnectDatabase.get(applicationContext).callRecordDao().updateOutcome(id, "unknown", null)
            CallSyncScheduler.schedule(applicationContext)
            return Result.success()
        }

        val columns = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION)
        // Call.Details.creationTimeMillis and CallLog.Calls.DATE are documented as
        // the same call start time. Keep a narrow window to avoid matching an older
        // call from the same number while this call is still ringing.
        val matchWindowMs = 15_000L
        val start = (call.occurredAt - matchWindowMs).coerceAtLeast(0L).toString()
        val rows = applicationContext.contentResolver.query(
            CallLog.Calls.CONTENT_URI, columns,
            "${CallLog.Calls.DATE} >= ? AND ${CallLog.Calls.TYPE} IN (?, ?, ?)",
            arrayOf(start, CallLog.Calls.INCOMING_TYPE.toString(), CallLog.Calls.MISSED_TYPE.toString(), CallLog.Calls.REJECTED_TYPE.toString()),
            "${CallLog.Calls.DATE} DESC"
        )?.use { cursor ->
            buildList {
                val numberCol = cursor.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
                val typeCol = cursor.getColumnIndexOrThrow(CallLog.Calls.TYPE)
                val dateCol = cursor.getColumnIndexOrThrow(CallLog.Calls.DATE)
                val durationCol = cursor.getColumnIndexOrThrow(CallLog.Calls.DURATION)
                while (cursor.moveToNext()) {
                    val number = cursor.getString(numberCol)
                    val type = cursor.getInt(typeCol)
                    val date = cursor.getLong(dateCol)
                    val duration = cursor.getLong(durationCol)
                    if (kotlin.math.abs(date - call.occurredAt) > matchWindowMs) continue
                    if (call.callerNumber != null && normalize(number) != normalize(call.callerNumber)) continue
                    add(Outcome(type, date, duration))
                }
            }
        }.orEmpty()

        val match = rows.minByOrNull { kotlin.math.abs(it.date - call.occurredAt) }
        if (match == null) {
            return if (runAttemptCount < 4) Result.retry() else {
                CallConnectDatabase.get(applicationContext).callRecordDao().updateOutcome(id, "unknown", null)
                CallSyncScheduler.schedule(applicationContext)
                Result.success()
            }
        }
        val status = when {
            match.type == CallLog.Calls.MISSED_TYPE -> "missed"
            match.type == CallLog.Calls.REJECTED_TYPE -> "rejected"
            match.type == CallLog.Calls.INCOMING_TYPE && match.duration > 0L -> "answered"
            // Some OEM call-log providers (observed on this Vivo device) store an
            // unanswered incoming call as INCOMING_TYPE with a zero duration instead
            // of MISSED_TYPE. The screening callback only records calls while they
            // ring, so a zero-duration incoming row after the call ends is missed.
            match.type == CallLog.Calls.INCOMING_TYPE && match.duration == 0L -> "missed"
            else -> "unknown"
        }
        CallConnectDatabase.get(applicationContext).callRecordDao().updateOutcome(id, status, match.date + match.duration * 1000L)
        CallSyncScheduler.schedule(applicationContext)
        val whatsappAutomationActive = WhatsAppUiAutomationSettings.mode(applicationContext) == "automatic" &&
            WhatsAppUiAutomationSettings.enabled(applicationContext) &&
            ((status == "missed" && WhatsAppUiAutomationSettings.missedEnabled(applicationContext)) ||
                (status == "answered" && WhatsAppUiAutomationSettings.answeredEnabled(applicationContext)))
        if (whatsappAutomationActive) {
            // Keep the short call follow-up execution alive while WhatsApp is foregrounded.
            runCatching { setForeground(foregroundInfo()) }
        }
        SmsAutomationSettings.sendForCall(applicationContext, id, call.callerNumber, status)
        WhatsAppUiAutomationSettings.sendForCall(applicationContext, id, call.callerNumber, status)
        if (whatsappAutomationActive) {
            val waitStarted = SystemClock.elapsedRealtime()
            while (SystemClock.elapsedRealtime() - waitStarted < 13_500L) {
                val pending = WhatsAppUiAutomationSettings.pending(applicationContext)
                if (pending?.optString("callId") != id) break
                delay(200L)
            }
        }
        return Result.success()
    }

    private fun foregroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Call follow-up", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle("Sending call follow-up")
            .setContentText("Opening WhatsApp and sending your saved reply")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun normalize(value: String?): String = value.orEmpty().filter(Char::isDigit).takeLast(10)
    private data class Outcome(val type: Int, val date: Long, val duration: Long)

    companion object {
        const val KEY_CALL_ID = "call_id"

        fun enqueue(context: Context, id: String) {
            val request = OneTimeWorkRequestBuilder<ReconcileCallOutcomeWorker>()
                .setInputData(Data.Builder().putString(KEY_CALL_ID, id).build())
                .setBackoffCriteria( androidx.work.BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            // Repeated IDLE broadcasts must not cancel an in-flight reconciliation/send.
            WorkManager.getInstance(context).enqueueUniqueWork("call-outcome-$id", ExistingWorkPolicy.KEEP, request)
        }

        private const val CHANNEL_ID = "call_follow_up_work"
        private const val NOTIFICATION_ID = 2002
    }
}
