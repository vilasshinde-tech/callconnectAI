package com.callconnectai.app

import androidx.room.Entity
import androidx.room.ColumnInfo
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "calls", indices = [Index(value = ["whatsAppSentAt"])])
data class CallRecord(
    @PrimaryKey val id: String,
    val callerNumber: String?,
    val status: String,
    val occurredAt: Long,
    val endedAt: Long? = null,
    val syncState: String = "pending",
    @ColumnInfo(defaultValue = "not_sent") val whatsAppDelivery: String = "not_sent",
    val whatsAppSentAt: Long? = null
)
