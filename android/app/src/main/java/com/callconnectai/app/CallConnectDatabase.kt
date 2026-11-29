package com.callconnectai.app

import android.content.Context
import androidx.room.Database
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(entities = [CallRecord::class, WhatsAppRecipientGuard::class], version = 3, exportSchema = false)
abstract class CallConnectDatabase : RoomDatabase() {
    abstract fun callRecordDao(): CallRecordDao

    companion object {
        @Volatile private var instance: CallConnectDatabase? = null
        fun get(context: Context): CallConnectDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, CallConnectDatabase::class.java, "callconnect.db")
                .addMigrations(MIGRATION_1_2)
                .addMigrations(MIGRATION_2_3)
                .build().also { instance = it }
        }

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE calls ADD COLUMN whatsAppDelivery TEXT NOT NULL DEFAULT 'not_sent'")
                db.execSQL("ALTER TABLE calls ADD COLUMN whatsAppSentAt INTEGER")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_calls_whatsAppSentAt ON calls(whatsAppSentAt)")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS whatsapp_recipient_guards (
                        recipientKey TEXT NOT NULL PRIMARY KEY,
                        callId TEXT NOT NULL,
                        state TEXT NOT NULL,
                        reservedAt INTEGER NOT NULL,
                        sentAt INTEGER
                    )""".trimIndent()
                )
            }
        }
    }
}
