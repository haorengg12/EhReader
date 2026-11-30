/*
 * Copyright 2022 Moedog
 *
 * This file is part of EhViewer
 *
 * EhViewer is free software: you can redistribute it and/or
 * modify it under the terms of the GNU General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * EhViewer is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY
 * or FITNESS FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with EhViewer.
 * If not, see <https://www.gnu.org/licenses/>.
 */
package com.hippo.ehviewer.dao

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [GalleryMetadata::class, ReadingState::class, BookmarkRecord::class, DownloadRecord::class, DownloadTag::class, DownloadTagStat::class, DownloadLabel::class, DownloadDirname::class, Filter::class, HistoryRecord::class, LocalFavoriteRecord::class, QuickSearch::class],
    version = 4,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
    exportSchema = true,
)
abstract class EhDatabase : RoomDatabase() {
    abstract fun galleryMetadataDao(): GalleryMetadataDao
    abstract fun bookmarksBao(): BookmarksDao
    abstract fun downloadDirnameDao(): DownloadDirnameDao
    abstract fun downloadLabelDao(): DownloadLabelDao
    abstract fun downloadsDao(): DownloadsDao
    abstract fun filterDao(): FilterDao
    abstract fun historyDao(): HistoryDao
    abstract fun localFavoritesDao(): LocalFavoritesDao
    abstract fun quickSearchDao(): QuickSearchDao
}

/** 在 Room 的升级事务中重建下载表。先暂存标签关系，避免删除旧父表时级联删除标签。 */
internal val MIGRATION_3_4 = object : Migration(3, 4) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TEMP TABLE saved_download_tags AS SELECT GID, NAMESPACE, TAG FROM DOWNLOAD_TAG")
        db.execSQL("DROP TABLE DOWNLOAD_TAG")
        db.execSQL(
            "CREATE TABLE downloads_v4 (GID INTEGER NOT NULL PRIMARY KEY, STATE INTEGER NOT NULL, REMAINING_PAGES INTEGER NOT NULL, " +
                "TIME INTEGER NOT NULL, LABEL TEXT, FINISHED_PAGES INTEGER NOT NULL, ATTEMPTED_PAGES INTEGER NOT NULL, TOTAL_PAGES INTEGER NOT NULL, " +
                "FOREIGN KEY(GID) REFERENCES GALLERY_METADATA(GID) ON DELETE RESTRICT)",
        )
        val columns = "GID, STATE, REMAINING_PAGES, TIME, LABEL, FINISHED_PAGES, ATTEMPTED_PAGES, TOTAL_PAGES"
        db.execSQL("INSERT INTO downloads_v4 ($columns) SELECT $columns FROM DOWNLOADS")
        db.execSQL("DROP TABLE DOWNLOADS")
        db.execSQL("ALTER TABLE downloads_v4 RENAME TO DOWNLOADS")
        db.execSQL("CREATE INDEX index_DOWNLOADS_TIME ON DOWNLOADS (TIME)")
        db.execSQL("CREATE INDEX index_DOWNLOADS_LABEL ON DOWNLOADS (LABEL)")
        db.execSQL(DownloadTagIndex.CREATE_TAG)
        db.execSQL("INSERT INTO DOWNLOAD_TAG (GID, NAMESPACE, TAG) SELECT GID, NAMESPACE, TAG FROM saved_download_tags")
        db.execSQL(DownloadTagIndex.CREATE_REVERSE)
        db.execSQL("DROP TABLE saved_download_tags")
    }
}

internal fun mainDatabaseBuilder(context: Context, name: String) = Room.databaseBuilder(context, EhDatabase::class.java, name).addMigrations(DownloadTagIndex.MIGRATION_2_3, MIGRATION_3_4)

fun buildMainDB(context: Context): EhDatabase {
    // 独立新库不打开、不迁移、不改写 eh.db 及其 WAL；旧版本来源留待手动导入。
    // TODO: Remove allowMainThreadQueries
    return mainDatabaseBuilder(context, "ehreader.db").allowMainThreadQueries()
        .build()
}
