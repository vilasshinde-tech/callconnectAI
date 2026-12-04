package com.callconnectai.app

import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telephony.SmsManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/** Receives the asynchronous send and carrier-delivery results for automatic SMS. */
class SmsStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val callId = intent.getStringExtra(EXTRA_CALL_ID) ?: return
        val part = intent.getIntExtra(EXTRA_PART, -1)
        when (intent.action) {
            SmsAutomationSettings.ACTION_SMS_SENT -> {
                SmsAutomationSettings.onPartSent(context, callId, part, resultCode)
                if (resultCode != Activity.RESULT_OK) {
                    val status = when (resultCode) {
                        SmsManager.RESULT_ERROR_NO_SERVICE -> "No mobile service was available. Check the SIM/network and try another call."
                        SmsManager.RESULT_ERROR_RADIO_OFF -> "The phone radio was off. Turn off airplane mode and try another call."
                        SmsManager.RESULT_ERROR_NULL_PDU -> "Android could not prepare this SMS. Check the saved message and try again."
                        SmsManager.RESULT_ERROR_LIMIT_EXCEEDED -> "The phone or carrier SMS limit was reached. Try later or contact the carrier."
                        else -> "The SIM or carrier rejected this SMS (code $resultCode). Check SMS balance/settings with the carrier."
                    }
                    Log.w(TAG, "SMS send failed: callId=$callId part=$part resultCode=$resultCode")
                    showFailure(context, status, callId.hashCode())
                } else {
                    Log.i(TAG, "SMS accepted by telephony: callId=$callId part=$part")
                }
            }
            SmsAutomationSettings.ACTION_SMS_DELIVERED -> {
                SmsAutomationSettings.onPartDelivered(context, callId, part, resultCode)
                if (resultCode == Activity.RESULT_OK) {
                    Log.i(TAG, "Carrier delivery report received: callId=$callId part=$part")
                } else {
                    Log.w(TAG, "Carrier delivery report failed: callId=$callId part=$part resultCode=$resultCode")
                    showFailure(context, "The carrier reported that this SMS was not delivered (code $resultCode).", callId.hashCode())
                }
            }
        }
    }

    private fun showFailure(context: Context, message: String, notificationId: Int) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "SMS follow-up status", NotificationManager.IMPORTANCE_DEFAULT))
        }
        runCatching {
            NotificationManagerCompat.from(context).notify(
                notificationId,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.stat_notify_error)
                    .setContentTitle("CallConnect SMS was not sent")
                    .setContentText(message)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(message))
                    .setAutoCancel(true)
                    .build()
            )
        }.onFailure { Log.w(TAG, "Unable to show SMS failure notification", it) }
    }

    companion object {
        const val EXTRA_CALL_ID = "com.callconnectai.app.extra.SMS_CALL_ID"
        const val EXTRA_PART = "com.callconnectai.app.extra.SMS_PART"
        private const val CHANNEL_ID = "sms_follow_up_status"
        private const val TAG = "CallConnectSms"
    }
}
