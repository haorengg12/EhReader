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

import android.util.Log
import coil3.Extras
import coil3.decode.BitmapFactoryDecoder
import coil3.decode.DataSource
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.intercept.Interceptor
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageResult
import coil3.request.SuccessResult
import com.hippo.ehviewer.BuildConfig
import com.hippo.ehviewer.client.isNormalPreviewKey
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class PreviewSpriteRetries {
    val failures = ConcurrentHashMap<String, Throwable>()

    companion object {
        val key = Extras.Key<PreviewSpriteRetries?>(null)
    }
}

object MergeInterceptor : Interceptor {
    private val mutex = NamedMutex<String>()
    private val fallback = BitmapFactoryDecoder.Factory()

    /** 只窥读文件头，保留解码器的读位置。日志不记录签名链接。 */
    private fun logSource(name: String, source: ImageSource) {
        try {
            val size = source.fileOrNull()?.let { source.fileSystem.metadataOrNull(it)?.size }
            val header = source.source().peek().use { peek ->
                peek.request(12)
                peek.readByteString(minOf(12L, peek.buffer.size)).hex()
            }
            Log.d("PreviewSprite", "$name bytes=${size ?: "unknown"} header=$header")
        } catch (e: IOException) {
            Log.d("PreviewSprite", "$name probe=${e.javaClass.simpleName}")
        }
    }

    private fun spriteDecoder(name: String, retry: Boolean) = Decoder.Factory { result, options, loader ->
        if (BuildConfig.DEBUG) {
            val attempt = if (retry) "retry=1 decoder=BitmapFactory" else "retry=0"
            logSource("$name $attempt source=${result.dataSource}", result.source)
        }
        // 首次返回 null，让 Coil 继续选择原有解码器。
        if (retry) fallback.create(result, options, loader) else null
    }

    /** 同一拼图在锁内只重取一次，改用 BitmapFactory 避开系统 ImageDecoder 的解码失败。 */
    private suspend fun loadSprite(chain: Interceptor.Chain, retries: PreviewSpriteRetries): ImageResult {
        val req = chain.request
        val url = req.data.toString()
        retries.failures[url]?.let { return ErrorResult(image = null, request = req, throwable = it) }
        val name = url.substringBefore('?').substringAfterLast('/').takeIf { it.matches(spriteName) } ?: "sprite"
        val initial = if (BuildConfig.DEBUG) {
            req.newBuilder().decoderFactory(spriteDecoder(name, retry = false)).build()
        } else {
            req
        }
        val first = chain.withRequest(initial).proceed()
        if (first !is ErrorResult) return first
        if (BuildConfig.DEBUG) Log.d("PreviewSprite", "$name retry=1 cause=${first.throwable.javaClass.simpleName}")
        val fresh = req.newBuilder()
            .memoryCachePolicy(CachePolicy.WRITE_ONLY)
            .diskCachePolicy(CachePolicy.WRITE_ONLY)
            .decoderFactory(spriteDecoder(name, retry = true))
            .build()
        val result = chain.withRequest(fresh).proceed()
        if (result is ErrorResult) retries.failures[url] = result.throwable
        if (BuildConfig.DEBUG) Log.d("PreviewSprite", "$name retry=1 success=${result is SuccessResult}")
        return result
    }

    internal val spriteName = Regex("""\d+-\d+\.(?:webp|jpg|jpeg|png)""", RegexOption.IGNORE_CASE)

    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val req = chain.request
        val retries = req.extras[PreviewSpriteRetries.key]
        val key = req.memoryCacheKey?.takeIf { retries != null || it.isNormalPreviewKey }
        return if (key != null) {
            val (result, suspended) = mutex.withLockNeedSuspend(key) {
                if (retries == null) chain.proceed() else loadSprite(chain, retries)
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
