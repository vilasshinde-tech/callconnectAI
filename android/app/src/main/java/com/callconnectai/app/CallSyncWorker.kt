package com.callconnectai.app

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class CallSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val accountToken = AccountSessionStore.token(applicationContext)
        val token = accountToken.ifBlank { SyncSettingsStore.token(applicationContext) }
        if (token.isBlank()) return@withContext Result.success()
        val endpoint = if (accountToken.isNotBlank()) AccountSessionStore.endpoint() else SyncSettingsStore.endpoint(applicationContext)
        val dao = CallConnectDatabase.get(applicationContext).callRecordDao()
        val records = dao.pendingSync()
        try {
            val deviceId = if (accountToken.isNotBlank()) AccountSessionStore.installationId(applicationContext) else "android-primary"
            val payload = JSONObject().put("deviceId", deviceId).put("calls", JSONArray().apply {
                records.forEach { record ->
                    put(JSONObject().put("id", record.id)
                        .put("callerNumber", record.callerNumber ?: JSONObject.NULL)
                        .put("status", record.status)
                        .put("occurredAt", java.time.Instant.ofEpochMilli(record.occurredAt).toString())
                        .put("endedAt", record.endedAt?.let { java.time.Instant.ofEpochMilli(it).toString() } ?: JSONObject.NULL))
                }
            })
            val syncPath = if (accountToken.isNotBlank()) "/api/dashboard/sync" else "/api/calls/sync"
            val connection = (URL("$endpoint$syncPath").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 6000
                readTimeout = 8000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
            }
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val status = connection.responseCode
            if (status !in 200..299) {
                val error = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (status == 401 || status in 400..499) {
                    records.forEach { dao.setSyncState(it.id, "failed") }
                    Log.w("CallConnectSync", "Sync rejected (HTTP $status): $error")
                    return@withContext Result.success()
                }
                return@withContext Result.retry()
            }
            connection.inputStream.close()
            connection.disconnect()
            records.forEach { dao.setSyncState(it.id, "synced") }
            Result.success()
        } catch (error: Exception) {
            Log.w("CallConnectSync", "Sync will retry", error)
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }
}

object CallSyncScheduler {
    fun schedule(context: Context) {
        val request = OneTimeWorkRequestBuilder<CallSyncWorker>().build()
        WorkManager.getInstance(context).enqueueUniqueWork("callconnect-sync", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}
