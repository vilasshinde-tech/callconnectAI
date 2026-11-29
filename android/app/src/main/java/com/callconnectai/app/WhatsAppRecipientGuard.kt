package com.callconnectai.app

import androidx.room.Entity
import androidx.room.PrimaryKey

/** Persists the one-automatic-WhatsApp-reply-per-caller rule across app restarts. */
@Entity(tableName = "whatsapp_recipient_guards")
data class WhatsAppRecipientGuard(
    @PrimaryKey val recipientKey: String,
    val callId: String,
    /** reserved = queued/in progress, sent = confirmed, uncertain = tap occurred but not confirmed */
    val state: String,
    val reservedAt: Long,
    val sentAt: Long? = null
)
