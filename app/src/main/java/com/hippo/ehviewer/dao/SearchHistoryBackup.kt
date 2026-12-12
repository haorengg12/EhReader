// Copyright (C) 2026 haorengg12. SPDX-License-Identifier: GPL-3.0-only
package com.hippo.ehviewer.dao

import androidx.sqlite.db.SupportSQLiteDatabase

/** 只在导出副本中附加历史关键词，主库和独立搜索库的版本与表结构保持不变。 */
object SearchHistoryBackup {
    const val LIMIT = 100

    fun write(target: SupportSQLiteDatabase, history: Map<String, Long>) {
        target.execSQL("CREATE TABLE SEARCH_HISTORY_BACKUP (QUERY TEXT NOT NULL PRIMARY KEY, DATE INTEGER NOT NULL)")
        history.forEach { (query, date) ->
            target.execSQL("INSERT INTO SEARCH_HISTORY_BACKUP (QUERY, DATE) VALUES (?, ?)", arrayOf<Any>(query, date))
        }
    }

    fun read(source: SupportSQLiteDatabase): Map<String, Long> {
        val exists = source.query("SELECT 1 FROM sqlite_master WHERE type='table' AND name='SEARCH_HISTORY_BACKUP'").use { it.moveToFirst() }
        if (!exists) return emptyMap()
        return source.query(
            "SELECT QUERY, DATE FROM SEARCH_HISTORY_BACKUP WHERE typeof(QUERY)='text' AND QUERY<>'' AND typeof(DATE)='integer' " +
                "ORDER BY DATE DESC, rowid ASC LIMIT $LIMIT",
        ).use { cursor ->
            buildMap {
                while (cursor.moveToNext()) put(cursor.getString(0), cursor.getLong(1))
            }
        }
    }

    /** 保留精确输入值和原时间，相同时间优先保留本机记录。 */
    @JvmStatic
    fun merge(local: Map<String, Long>, imported: Map<String, Long>): Map<String, Long> {
        val combined = local.toMutableMap()
        imported.forEach { (query, date) ->
            if (query.isNotEmpty() && date > (combined[query] ?: Long.MIN_VALUE)) combined[query] = date
        }
        return combined.entries.sortedByDescending { it.value }.take(LIMIT).associate { it.key to it.value }
    }
}
