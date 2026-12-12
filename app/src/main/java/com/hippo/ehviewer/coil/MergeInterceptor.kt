/*
 * Copyright 2023 Tarsin Norbin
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
package com.hippo.ehviewer.coil

import coil3.Extras
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.hippo.ehviewer.client.isNormalPreviewKey
import java.util.concurrent.ConcurrentHashMap

class PreviewSpriteRetries {
    val failures = ConcurrentHashMap<String, Throwable>()

    companion object {
        val key = Extras.Key<PreviewSpriteRetries?>(null)
    }
}

object MergeInterceptor : Interceptor {
    private val mutex = NamedMutex<String>()

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val req = chain.request
        val retries = req.extras[PreviewSpriteRetries.key]
        val key = req.memoryCacheKey?.takeIf { retries != null || it.isNormalPreviewKey }
        return if (key != null) {
            val (result, suspended) = mutex.withLockNeedSuspend(key) {
                if (retries == null) return@withLockNeedSuspend chain.proceed()
                val url = req.data.toString()
                retries.failures[url]?.let {
                    return@withLockNeedSuspend ErrorResult(image = null, request = req, throwable = it)
                }
                val first = chain.proceed()
                if (first !is ErrorResult) return@withLockNeedSuspend first
                val fresh = req.newBuilder()
                    .memoryCachePolicy(CachePolicy.WRITE_ONLY)
                    .diskCachePolicy(CachePolicy.WRITE_ONLY)
                    .build()
                chain.withRequest(fresh).proceed().also {
                    if (it is ErrorResult) retries.failures[url] = it.throwable
                }
            }
            when (result) {
                is SuccessResult if (suspended) -> result.copy(dataSource = DataSource.MEMORY)
                else -> result
            }
        } else {
            chain.proceed()
        }
    }
}
