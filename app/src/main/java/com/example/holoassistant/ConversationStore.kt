package com.example.holoassistant

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Stores chat messages only in this app's private on-device SQLite database. */
class ConversationStore(context: Context) : SQLiteOpenHelper(
    context.applicationContext, "holo_conversations.db", null, 1
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE messages (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            role TEXT NOT NULL CHECK(role IN ('user', 'assistant')),
            body TEXT NOT NULL,
            created_at INTEGER NOT NULL
        )""".trimIndent())
        db.execSQL("CREATE INDEX idx_messages_created_at ON messages(created_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Add non-destructive schema migrations here when the database version changes.
    }

    fun addMessage(role: String, body: String) {
        if ((role != "user" && role != "assistant") || body.isBlank()) return
        val values = ContentValues().apply {
            put("role", role)
            put("body", body)
            put("created_at", System.currentTimeMillis())
        }
        writableDatabase.insert("messages", null, values)
    }

    fun getRecentMessages(limit: Int = 100): List<String> {
        val result = mutableListOf<String>()
        readableDatabase.query(
            "messages", arrayOf("role", "body"), null, null, null, null,
            "created_at DESC, id DESC", limit.coerceIn(1, 500).toString()
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val speaker = if (cursor.getString(0) == "user") "Ты" else "Холо"
                result += "$speaker: ${cursor.getString(1)}"
            }
        }
        return result.asReversed()
    }

    fun clearHistory() {
        writableDatabase.delete("messages", null, null)
    }
}
