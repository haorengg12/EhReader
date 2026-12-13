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

import android.annotation.SuppressLint
import androidx.room.ColumnInfo
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.client.data.GalleryInfo

@SuppressLint("ParcelCreator")
class HistoryInfo() : BaseGalleryInfo() {
    @ColumnInfo(name = "TIME")
    var time: Long = 0

    @ColumnInfo(name = "LOCAL_FAVORITED")
    var localFavorited: Boolean = false

    @ColumnInfo(name = "ONLINE_FAVORITED")
    var onlineFavorited: Boolean = false

    @ColumnInfo(name = "ACCOUNT_ID")
    var accountId: String? = null

    fun onlineFavoritedFor(account: String?): Boolean = onlineFavorited && accountId == account

    fun favoritedFor(account: String?): Boolean = localFavorited || onlineFavoritedFor(account)

    constructor(galleryInfo: GalleryInfo) : this() {
        gid = galleryInfo.gid
        token = galleryInfo.token
        title = galleryInfo.title
        titleJpn = galleryInfo.titleJpn
        thumb = galleryInfo.thumb
        this.category = galleryInfo.category
        posted = galleryInfo.posted
        uploader = galleryInfo.uploader
        rating = galleryInfo.rating
        simpleTags = galleryInfo.simpleTags
        simpleLanguage = galleryInfo.simpleLanguage
        favoriteSlot = galleryInfo.favoriteSlot
    }
}
