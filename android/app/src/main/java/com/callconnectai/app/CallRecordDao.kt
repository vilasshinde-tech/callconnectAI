package com.callconnectai.app

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface CallRecordDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(record: CallRecord)

    @Query("UPDATE calls SET status=:status, endedAt=:endedAt, syncState='pending' WHERE id=:id")
    suspend fun updateOutcome(id: String, status: String, endedAt: Long?)

    @Query("SELECT * FROM calls ORDER BY occurredAt DESC LIMIT 200")
    fun observeRecent(): Flow<List<CallRecord>>

    @Query("SELECT * FROM calls WHERE id=:id LIMIT 1")
    suspend fun byId(id: String): CallRecord?

    @Query("UPDATE calls SET whatsAppDelivery=:delivery, whatsAppSentAt=:sentAt WHERE id=:id AND (:delivery != 'pending' OR whatsAppDelivery NOT IN ('sent', 'failed'))")
    suspend fun updateWhatsAppDelivery(id: String, delivery: String, sentAt: Long?)

    @Query("SELECT COUNT(*) FROM calls WHERE whatsAppDelivery='sent' AND whatsAppSentAt >= :since AND whatsAppSentAt < :until")
    fun observeWhatsAppSentCount(since: Long, until: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM calls WHERE whatsAppDelivery='pending' AND occurredAt >= :since AND occurredAt < :until")
    fun observeWhatsAppPendingCount(since: Long, until: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM calls WHERE whatsAppDelivery='failed' AND occurredAt >= :since AND occurredAt < :until")
    fun observeWhatsAppFailedCount(since: Long, until: Long): Flow<Int>

    @Query("SELECT * FROM calls WHERE status='incoming' AND occurredAt >= :since ORDER BY occurredAt DESC")
    suspend fun unresolvedIncoming(since: Long): List<CallRecord>

    @Query("SELECT * FROM calls WHERE syncState='pending' ORDER BY occurredAt LIMIT 500")
    suspend fun pendingSync(): List<CallRecord>

    @Query("UPDATE calls SET syncState=:state WHERE id=:id")
    suspend fun setSyncState(id: String, state: String)

    @Query("UPDATE calls SET syncState='pending' WHERE syncState='failed'")
    suspend fun retryFailedSyncs()

    @Query("SELECT callerNumber FROM calls WHERE whatsAppDelivery='sent' AND callerNumber IS NOT NULL")
    suspend fun legacyWhatsAppSentNumbers(): List<String>

    @Query("SELECT * FROM calls ORDER BY occurredAt DESC LIMIT 500")
    suspend fun recentForSmsHistory(): List<CallRecord>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertWhatsAppRecipientGuard(guard: WhatsAppRecipientGuard): Long

    @Query("SELECT * FROM whatsapp_recipient_guards WHERE recipientKey=:recipientKey LIMIT 1")
    suspend fun whatsappRecipientGuard(recipientKey: String): WhatsAppRecipientGuard?

    @Query("UPDATE whatsapp_recipient_guards SET state='sent', sentAt=:sentAt WHERE recipientKey=:recipientKey AND callId=:callId AND state IN ('reserved','uncertain')")
    suspend fun markWhatsAppRecipientSent(recipientKey: String, callId: String, sentAt: Long): Int

    @Query("UPDATE whatsapp_recipient_guards SET state='uncertain' WHERE recipientKey=:recipientKey AND callId=:callId AND state='reserved'")
    suspend fun markWhatsAppRecipientUncertain(recipientKey: String, callId: String): Int

    @Query("DELETE FROM whatsapp_recipient_guards WHERE recipientKey=:recipientKey AND callId=:callId AND state='reserved'")
    suspend fun releaseWhatsAppRecipient(recipientKey: String, callId: String): Int

    @Transaction
    suspend fun reserveWhatsAppRecipient(guard: WhatsAppRecipientGuard): Boolean {
        if (whatsappRecipientGuard(guard.recipientKey) != null) return false
        return insertWhatsAppRecipientGuard(guard) != -1L
    }
}
