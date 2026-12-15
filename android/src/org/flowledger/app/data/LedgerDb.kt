package org.flowledger.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * 本地库。没有网络权限，也没有云同步，数据只活在这个文件里。
 *
 * 只持久化「凭证」和「用户覆盖」；资金流（flow）是每次从凭证重新算出来的派生结果。
 * 这样做的理由：归并规则会随版本改进，如果把归并结果落库，
 * 老用户的历史账就会永远停在旧规则上。
 */
class LedgerDb(context: Context, inMemory: Boolean = false) : SQLiteOpenHelper(context.applicationContext, if (inMemory) null else NAME, null, VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE legs(
                raw_hash TEXT PRIMARY KEY,
                notice_id TEXT NOT NULL,
                channel TEXT NOT NULL,
                amount_cents INTEGER NOT NULL,
                direction TEXT NOT NULL,
                kind TEXT NOT NULL,
                merchant TEXT,
                card_tail TEXT,
                occurred_at INTEGER NOT NULL,
                confidence REAL NOT NULL,
                transfer_subtype TEXT NOT NULL DEFAULT 'NONE'
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_legs_time ON legs(occurred_at)")
        db.execSQL("CREATE INDEX idx_legs_notice_id ON legs(notice_id)")

        db.execSQL(
            """
            CREATE TABLE flow_override(
                origin_hash TEXT PRIMARY KEY,
                status TEXT,
                kind TEXT,
                category TEXT,
                merchant TEXT,
                note TEXT,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE snapshots(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                balance_cents INTEGER NOT NULL,
                at INTEGER NOT NULL,
                source TEXT NOT NULL DEFAULT 'MANUAL'
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE category_memory(
                merchant_key TEXT PRIMARY KEY,
                category TEXT NOT NULL,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent()
        )

        db.execSQL(
            """
            CREATE TABLE capture_log(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                at INTEGER NOT NULL,
                channel TEXT NOT NULL,
                source_app TEXT,
                raw_text TEXT NOT NULL,
                result TEXT NOT NULL,
                detail TEXT
            )
            """.trimIndent()
        )

        db.execSQL("CREATE TABLE settings(key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // 2：允许用户补商户名（缺商户名的记录此前无处可改）
        if (oldVersion < 2) {
            runCatching { db.execSQL("ALTER TABLE flow_override ADD COLUMN merchant TEXT") }
        }
        if (oldVersion < 3) {
            db.execSQL("CREATE INDEX IF NOT EXISTS idx_legs_notice_id ON legs(notice_id)")
        }
    }

    companion object {
        const val NAME = "flowledger.db"
        const val VERSION = 3
    }
}
