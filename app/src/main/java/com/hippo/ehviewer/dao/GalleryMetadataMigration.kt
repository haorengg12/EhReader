// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
package com.hippo.ehviewer.dao

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject

/** 按信息页顺序重建主表。Room 在同一个升级事务中保留所有子记录，并展开旧账号的收藏快照。 */
internal val MIGRATION_5_6 = object : Migration(5, 6) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE metadata_v6 (
                GID INTEGER NOT NULL PRIMARY KEY, TOKEN TEXT, DETAIL_URL TEXT, TITLE TEXT, TITLE_JPN TEXT,
                THUMB TEXT, CATEGORY INTEGER, UPLOADER TEXT, POSTED TEXT, PARENT TEXT, VISIBLE TEXT, LANGUAGE TEXT,
                PAGES INTEGER, SIZE TEXT, FAVORITE_COUNT INTEGER, ONLINE_FAVORITED INTEGER, FAVORITE_NAME TEXT,
                RATING_COUNT INTEGER, RATING REAL, TORRENT_COUNT INTEGER, TORRENT_URL TEXT, SIMPLE_LANGUAGE TEXT,
                SOURCE TEXT, TAGS TEXT, ACCOUNT_ID TEXT, ACCOUNT_SNAPSHOT TEXT, UPDATED_AT INTEGER,
                METADATA_STATE TEXT NOT NULL, LOCAL_FAVORITED INTEGER NOT NULL DEFAULT 0, FAVORITE_SLOT INTEGER
            )""",
        )
        val existing = "GID, TOKEN, DETAIL_URL, TITLE, TITLE_JPN, THUMB, CATEGORY, UPLOADER, POSTED, PARENT, VISIBLE, LANGUAGE, " +
            "PAGES, SIZE, FAVORITE_COUNT, RATING_COUNT, RATING, TORRENT_COUNT, TORRENT_URL, SIMPLE_LANGUAGE, SOURCE, TAGS, " +
            "ACCOUNT_ID, ACCOUNT_SNAPSHOT, UPDATED_AT, METADATA_STATE"
        db.execSQL(
            "INSERT INTO metadata_v6 ($existing, LOCAL_FAVORITED) SELECT $existing, " +
                "EXISTS(SELECT 1 FROM LOCAL_FAVORITES f WHERE f.GID = m.GID) FROM GALLERY_METADATA m",
        )
        db.query("SELECT GID, ACCOUNT_SNAPSHOT FROM GALLERY_METADATA WHERE ACCOUNT_SNAPSHOT IS NOT NULL").use { cursor ->
            while (cursor.moveToNext()) {
                val snapshot = JSONObject(cursor.getString(1))
                val favorited = snapshot.optBoolean("favorited").takeIf { !snapshot.isNull("favorited") }
                val name = snapshot.optString("favoriteName").takeIf { !snapshot.isNull("favoriteName") && it.isNotBlank() }
                val slot = snapshot.optInt("favoriteSlot", -2).takeIf { favorited == true && it in 0..9 }
                snapshot.remove("favorited")
                snapshot.remove("favoriteName")
                snapshot.remove("favoriteSlot")
                db.execSQL(
                    "UPDATE metadata_v6 SET ONLINE_FAVORITED = ?, FAVORITE_NAME = ?, FAVORITE_SLOT = ?, ACCOUNT_SNAPSHOT = ? WHERE GID = ?",
                    arrayOf<Any?>(favorited?.let { if (it) 1 else 0 }, name, slot, snapshot.toString(), cursor.getLong(0)),
                )
            }
        }

        // 先移出有 RESTRICT 或 CASCADE 依赖的子行，换表后按相反顺序恢复，兼容旧 Android SQLite。
        val children = listOf("DOWNLOAD_TAG", "DOWNLOADS", "HISTORY", "LOCAL_FAVORITES", "READING_STATE", "DOWNLOAD_LOCATIONS")
        for (table in children) {
            db.execSQL("CREATE TEMP TABLE saved_$table AS SELECT * FROM $table")
            db.execSQL("DELETE FROM $table")
        }
        db.execSQL("DROP TABLE GALLERY_METADATA")
        db.execSQL("ALTER TABLE metadata_v6 RENAME TO GALLERY_METADATA")
        for (table in children.asReversed()) {
            db.execSQL("INSERT INTO $table SELECT * FROM saved_$table")
            db.execSQL("DROP TABLE saved_$table")
        }
    }
}
