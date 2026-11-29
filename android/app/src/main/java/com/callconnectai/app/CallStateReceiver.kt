package com.callconnectai.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Kicks off outcome reconciliation as soon as Android reports that the call ended. */
class CallStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        if (intent.getStringExtra(TelephonyManager.EXTRA_STATE) != TelephonyManager.EXTRA_STATE_IDLE) return

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                // The call-log provider and the incoming-call callback can settle just after IDLE.
                delay(300L)
                val since = System.currentTimeMillis() - 3 * 60_000L
                val calls = CallConnectDatabase.get(appContext).callRecordDao().unresolvedIncoming(since)
                calls.forEach { ReconcileCallOutcomeWorker.enqueue(appContext, it.id) }
            } finally {
                pendingResult.finish()
            }
        }
    }
}
