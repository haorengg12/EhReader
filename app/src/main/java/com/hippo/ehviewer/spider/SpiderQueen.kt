/*
 * Copyright 2016 Hippo Seven
 * Rewrite with Kotlin coroutines, Tarsin Norbin 2023
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.spider

import android.util.Log
import androidx.annotation.IntDef
import androidx.collection.LongSparseArray
import androidx.collection.set
import com.hippo.ehviewer.EhApplication.Companion.okHttpClient as plainTextOkHttpClient
import com.hippo.ehviewer.EhDB
import com.hippo.ehviewer.GetText
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhCookieStore
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhRequestBuilder
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils.isMPVAvailable
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.exception.QuotaExceededException
import com.hippo.ehviewer.client.parser.GalleryDetailParser
import com.hippo.ehviewer.client.parser.GalleryPageUrlParser
import com.hippo.ehviewer.download.DownloadStorage
import com.hippo.ehviewer.download.GalleryOperations
import com.hippo.image.Image
import com.hippo.image.UniFileSource
import com.hippo.unifile.UniFile
import com.hippo.util.ExceptionUtils
import com.hippo.util.launchIO
import com.hippo.util.runSuspendCatching
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.coroutines.executeAsync

class SpiderQueen private constructor(val galleryInfo: GalleryInfo) : CoroutineScope {
    override val coroutineContext = Dispatchers.IO + Job()

    @Volatile
    lateinit var mPageStateArray: IntArray
    lateinit var mSpiderInfo: SpiderInfo

    val mSpiderDen: SpiderDen = SpiderDen(galleryInfo)
    private val mPageStateLock = Any()
    private val mDownloadedPages = AtomicInteger(0)
    private val mFinishedPages = AtomicInteger(0)
    private val mSpiderListeners: MutableList<OnSpiderListener> = ArrayList()

    private var mOldDownloadDir: UniFile? = null
    private var mOldHashMap: MutableMap<String, Int>? = null

    @Volatile
    private var mReadReference = 0

    @Volatile
    private var mDownloadReference = 0

    @Volatile
    private var downloadListener: OnSpiderListener? = null

    fun addOnSpiderListener(listener: OnSpiderListener, forDownload: Boolean = false) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.add(listener)
            if (forDownload) downloadListener = listener
        }
        // 订阅完成后才启动下载，避免本地命中或准备失败早于监听器注册。
        launchIO {
            try {
                if (forDownload) {
                    val pages = DownloadStorage.reconnectImported(galleryInfo.gid) { ensureActive() }
                    if (pages != null) {
                        synchronized(mSpiderListeners) {
                            if (downloadListener === listener) listener.onFinish(pages, pages, pages)
                        }
                        return@launchIO
                    }
                }
                check(awaitReady()) { "Cannot prepare gallery" }
                synchronized(mSpiderListeners) { if (listener in mSpiderListeners) listener.onGetPages(size) }
                updateMode()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.e(TAG, "Cannot start gallery task", error)
                synchronized(mSpiderListeners) {
                    // 启动失败时还没有逐页结果，不能凭空计为缺一页。
                    if (listener in mSpiderListeners) listener.onFinish(0, 0, 0, publishFailed = true)
                }
            }
        }
    }

    fun removeOnSpiderListener(listener: OnSpiderListener) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.remove(listener)
            if (downloadListener === listener) downloadListener = null
        }
    }

    private fun notifyGetPages(pages: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach { it.onGetPages(pages) }
        }
    }

    fun notifyGet509(index: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach { it.onGet509(index) }
        }
    }

    fun notifyPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageDownload(
                    index,
                    contentLength,
                    receivedSize,
                    bytesRead,
                )
            }
        }
    }

    private fun notifyPageSuccess(index: Int) {
        mSpiderInfo.saveToCache()
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageSuccess(
                    index,
                    mFinishedPages.get(),
                    mDownloadedPages.get(),
                    mPageStateArray.size,
                )
            }
        }
    }

    private fun notifyPageFailure(index: Int, error: String?) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageFailure(
                    index,
                    error,
                    mFinishedPages.get(),
                    mDownloadedPages.get(),
                    mPageStateArray.size,
                )
            }
        }
    }

    @Synchronized
    private fun notifyAllPageDownloaded() {
        if (mDownloadedPages.get() != size) return
        if (!finishing.compareAndSet(false, true)) return
        val publish = downloadMode
        val listeners = synchronized(mSpiderListeners) { mSpiderListeners.toList() }
        finishJob = launch {
            val success = mFinishedPages.get()
            var publishFailed = false
            if (publish && success == size) {
                try {
                    writeSpiderInfoToLocal()
                    val context = currentCoroutineContext()
                    DownloadStorage.finish(galleryInfo.gid, size) { context.ensureActive() }
                    mSpiderDen.downloadDir = DownloadStorage.imageDirectory(galleryInfo.gid)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e(TAG, "Cannot finalize gallery", error)
                    EhDB.getDownloadLocation(galleryInfo.gid)?.let {
                        it.lastError = error.message
                        EhDB.putDownloadLocation(it)
                    }
                    publishFailed = true
                }
            }
            if (success == size && !publishFailed) {
                mSpiderInfo.upgradeFrom = null
                mSpiderInfo.saveToCache()
            }
            synchronized(mSpiderListeners) {
                listeners.filter { it in mSpiderListeners && (publish || it !== downloadListener) }.forEach { it.onFinish(success, mDownloadedPages.get(), size, publishFailed) }
            }
        }
    }

    fun notifyGetImageSuccess(index: Int, image: Image) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onGetImageSuccess(index, image)
            }
        }
    }

    fun notifyGetImageFailure(index: Int, error: String) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onGetImageFailure(index, error)
            }
        }
    }

    private val finishing = AtomicBoolean(false)
    private var finishJob: Job? = null
    private var downloadExit: Job? = null
    private var downloadMode = false
    val isReady
        get() = this::mSpiderInfo.isInitialized && this::mPageStateArray.isInitialized

    @Synchronized
    private fun updateMode() {
        if (!isReady) return
        val mode: Int = if (mDownloadReference > 0 && downloadListener != null) {
            MODE_DOWNLOAD
        } else {
            MODE_READ
        }
        mSpiderDen.mode = mode

        // Update download page
        val intoDownloadMode = mode == MODE_DOWNLOAD
        if (intoDownloadMode && !downloadMode) {
            downloadMode = true
            finishing.set(false)
            // Clear download state
            synchronized(mPageStateLock) {
                val temp: IntArray = mPageStateArray
                var i = 0
                val n = temp.size
                while (i < n) {
                    val oldState = temp[i]
                    if (STATE_DOWNLOADING != oldState) {
                        temp[i] = STATE_NONE
                    }
                    i++
                }
                mDownloadedPages.lazySet(0)
                mFinishedPages.lazySet(0)
            }
            mWorkerScope.enterDownloadMode()
        }
    }

    /** 阅读器仍占用同一个 Spider 时，仅撤销整部下载并等待其页写入和归档退出。 */
    private fun leaveDownloadForReading(): Job = launch {
        val jobs = synchronized(this@SpiderQueen) {
            if (!downloadMode) return@launch
            downloadMode = false
            mSpiderDen.mode = MODE_READ
            val jobs = mWorkerScope.leaveDownloadMode()
            jobs + listOfNotNull(finishJob?.also { it.cancel() })
        }
        jobs.joinAll()
    }

    private fun resetStates() {
        synchronized(mPageStateLock) {
            if (this::mPageStateArray.isInitialized) {
                mPageStateArray.fill(STATE_NONE)
            }
            mDownloadedPages.set(0)
            mFinishedPages.set(0)
        }
        mWorkerScope.clearRAList()
    }

    private fun setMode(@Mode mode: Int) {
        when (mode) {
            MODE_READ -> mReadReference++
            MODE_DOWNLOAD -> mDownloadReference++
        }
        check(mDownloadReference <= 1) { "mDownloadReference can't more than 1" }
    }

    private fun clearMode(@Mode mode: Int) {
        when (mode) {
            MODE_READ -> mReadReference--
            MODE_DOWNLOAD -> mDownloadReference--
        }
        check(!(mReadReference < 0 || mDownloadReference < 0)) { "Mode reference < 0" }
    }

    // 等待首次阅读或下载请求，已核验的导入成品无需联网、解包或重新发布。
    private val prepareJob = launch(start = CoroutineStart.LAZY) {
        try {
            doPrepare()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // 保持父作用域可通知失败，目录撤权等异常不能让下载队列永久停在运行状态。
            Log.e(TAG, "Cannot prepare gallery", error)
        }
    }

    private suspend fun doPrepare() {
        mSpiderDen.downloadDir = SpiderDen.getGalleryDownloadDir(galleryInfo.gid)?.takeIf { it.isDirectory }
        mSpiderInfo = readSpiderInfoFromLocal() ?: readSpiderInfoFromInternet() ?: return
        mPageStateArray = IntArray(mSpiderInfo.pages)
        prepareUpgrade()
        notifyGetPages(mSpiderInfo.pages)
    }

    private suspend fun prepareUpgrade() {
        mOldDownloadDir = mSpiderInfo.upgradeFrom?.let { gid ->
            SpiderDen.getGalleryDownloadDir(gid)?.takeIf { it.isDirectory }
        }
        mSpiderInfo.upgradeFrom?.let { oldGid ->
            val oldInfo = readFromCache(oldGid)
            if (oldInfo != null) {
                mOldHashMap = oldInfo.pTokenMap.entries.associateBy({ it.value }, { it.key }).toMutableMap()
            }
        }
    }

    suspend fun awaitReady(): Boolean {
        prepareJob.join()
        return isReady
    }

    suspend fun awaitStartPage(): Int {
        prepareJob.join()
        if (!isReady) return 0
        return mSpiderInfo.startPage
    }

    private fun stop(): Job {
        val queenScope = this
        // 独立收尾任务等待所有写文件/写库协程退出，删除操作可等待本任务，避免退出后重建位置。
        return CoroutineScope(Dispatchers.IO).launch {
            queenScope.coroutineContext[Job]!!.cancelAndJoin()
            mSpiderDen.closeArchive()
            runCatching {
                writeSpiderInfoToLocal()
            }.onFailure {
                Log.e(TAG, "Error", it)
            }
        }
    }

    val size
        get() = mPageStateArray.size

    fun forceRequest(index: Int) {
        request(index, true)
    }

    fun request(index: Int) {
        request(index, false)
    }

    private fun getPageState(index: Int): Int {
        synchronized(mPageStateLock) {
            return if (index >= 0 && index < mPageStateArray.size) {
                mPageStateArray[index]
            } else {
                STATE_NONE
            }
        }
    }

    fun cancelRequest(index: Int) {
        mWorkerScope.cancelDecode(index)
    }

    fun preloadPages(pages: List<Int>, pair: Pair<Int, Int>) {
        mWorkerScope.updateRAList(pages, pair)
    }

    private fun request(index: Int, force: Boolean) {
        // Get page state
        val state = getPageState(index)

        // Fix state for force
        if (force && state == STATE_FINISHED || state == STATE_FAILED) {
            // Update state to none at once
            updatePageState(index, STATE_NONE)
        }
        mWorkerScope.launch(index, force)
    }

    suspend fun downloadOriginal(index: Int, dir: UniFile, filename: String): UniFile? {
        val pToken = getPToken(index) ?: return null
        val pageUrl = EhUrl.getPageUrl(mSpiderInfo.gid, index, pToken)
        val originImageUrl = EhEngine.getGalleryPage(pageUrl, mSpiderInfo.gid, mSpiderInfo.token)
            .originImageUrl ?: return save(index, dir, filename)
        return runSuspendCatching {
            val targetImageUrl = EhEngine.getOriginalImageUrl(originImageUrl, pageUrl)
            mSpiderDen.saveImageFromUrl(targetImageUrl, pageUrl, dir, filename)
        }.onFailure {
            Log.e(TAG, "Error", it)
        }.getOrNull()
    }

    fun save(index: Int, file: UniFile): Boolean {
        val state = getPageState(index)
        return if (STATE_FINISHED != state) {
            false
        } else {
            mSpiderDen.saveToUniFile(index, file)
        }
    }

    fun save(index: Int, dir: UniFile, filename: String): UniFile? {
        val state = getPageState(index)
        if (STATE_FINISHED != state) {
            return null
        }
        val ext = mSpiderDen.getExtension(index)
        val dst = dir.subFile(if (null != ext) "$filename.$ext" else filename) ?: return null
        return if (!mSpiderDen.saveToUniFile(index, dst)) null else dst
    }

    fun getExtension(index: Int): String? {
        val state = getPageState(index)
        return if (STATE_FINISHED != state) {
            null
        } else {
            mSpiderDen.getExtension(index)
        }
    }

    val startPage: Int
        get() = mSpiderInfo.startPage

    fun putStartPage(page: Int) {
        mSpiderInfo.startPage = page
        EhDB.putReadingState(galleryInfo.gid, page = page)
    }

    private fun readSpiderInfoFromLocal(): SpiderInfo? {
        fun matches(info: SpiderInfo) = info.gid == galleryInfo.gid && info.token == galleryInfo.token
        readFromCache(galleryInfo.gid)?.takeIf(::matches)?.let { return it }
        val restored = DownloadStorage.container(galleryInfo.gid)?.let(DownloadStorage::readRecoveryInfo)?.takeIf(::matches) ?: return null
        // 主库页码仍是权威值；回填续传快照后，下载准备阶段也能直接使用本地身份。
        EhDB.getReadingState(galleryInfo.gid)?.let { restored.startPage = it.page.coerceIn(0, restored.pages - 1) }
        restored.saveToCache()
        return restored
    }

    private suspend fun readSpiderInfoFromInternet(): SpiderInfo? {
        val url = EhUrl.getGalleryDetailUrl(
            galleryInfo.gid,
            galleryInfo.token,
            0,
            false,
            GET_FULL_HASH,
        )
        val request = EhRequestBuilder(url, EhUrl.referer).build()
        return runSuspendCatching {
            plainTextOkHttpClient.newCall(request).executeAsync().use { response ->
                val body = response.body.string()
                val detail = GalleryDetailParser.parse(body)
                EhDB.putGalleryMetadata(detail, url, EhCookieStore.getCookieValue(EhUrl.HOST_E.toHttpUrl(), EhCookieStore.KEY_IPB_MEMBER_ID))
                val pages = detail.pages
                val spiderInfo = SpiderInfo(galleryInfo.gid, galleryInfo.token, pages)
                readPreviews(body, 0, spiderInfo)
                spiderInfo.saveToCache()
                spiderInfo
            }
        }.onFailure {
            Log.e(TAG, "Error", it)
        }.getOrNull()
    }

    private suspend fun getPTokenFromMultiPageViewer(gid: Long, token: String, spiderInfo: SpiderInfo) {
        if (!isMPVAvailable) return
        runSuspendCatching {
            EhEngine.getPTokenFromMultiPageViewer(
                gid,
                token,
                GET_FULL_HASH,
            ).forEachIndexed { index, pToken ->
                spiderInfo.pTokenMap[index] = pToken
            }
        }.onFailure {
            Log.e(TAG, "Error", it)
        }
    }

    private suspend fun getPTokenFromMultiPageViewer(index: Int): String? {
        getPTokenFromMultiPageViewer(galleryInfo.gid, galleryInfo.token!!, mSpiderInfo)
        return mSpiderInfo.pTokenMap[index]
    }

    private suspend fun getPTokenFromInternet(index: Int): String? {
        // Check previewIndex
        val previewIndex = if (mSpiderInfo.previewPerPage >= 0) {
            (index / mSpiderInfo.previewPerPage).coerceAtMost(mSpiderInfo.previewPages.takeIf { it > 0 }?.minus(1) ?: Int.MAX_VALUE)
        } else {
            0
        }
        val url = EhUrl.getGalleryDetailUrl(
            galleryInfo.gid,
            galleryInfo.token,
            previewIndex,
            false,
            GET_FULL_HASH,
        )
        val request = EhRequestBuilder(url, EhUrl.referer).build()
        return runSuspendCatching {
            plainTextOkHttpClient.newCall(request).executeAsync().use { response ->
                val body = response.body.string()
                readPreviews(body, previewIndex, mSpiderInfo)
                mSpiderInfo.pTokenMap[index]
            }
        }.getOrElse {
            Log.e(TAG, "Error", it)
            null
        }
    }

    suspend fun getPToken(index: Int): String? {
        if (index !in 0 until size) return null
        return mSpiderInfo.pTokenMap[index]
            ?: getPTokenFromMultiPageViewer(index)
            ?: getPTokenFromInternet(index)
            // Preview size may changed, so try to get pToken twice
            ?: getPTokenFromInternet(index)
    }

    @Synchronized
    private fun writeSpiderInfoToLocal() {
        if (!isReady) return
        mSpiderInfo.saveToCache()
        DownloadStorage.saveRecoveryInfo(mSpiderInfo)
    }

    private fun isStateDone(state: Int): Boolean = state == STATE_FINISHED || state == STATE_FAILED

    fun updatePageState(index: Int, @State state: Int, error: String? = null) {
        var oldState: Int
        synchronized<Unit>(mPageStateLock) {
            oldState = mPageStateArray[index]
            mPageStateArray[index] = state
            if (!isStateDone(oldState) && isStateDone(state)) {
                mDownloadedPages.incrementAndGet()
            } else if (isStateDone(oldState) && !isStateDone(state)) {
                mDownloadedPages.decrementAndGet()
            }
            if (oldState != STATE_FINISHED && state == STATE_FINISHED) {
                mFinishedPages.incrementAndGet()
            } else if (oldState == STATE_FINISHED && state != STATE_FINISHED) {
                mFinishedPages.decrementAndGet()
            }
        }

        // Notify listeners
        if (state == STATE_FAILED) {
            notifyPageFailure(index, error)
        } else if (state == STATE_FINISHED) {
            notifyPageSuccess(index)
        }
        if (mDownloadedPages.get() == size) notifyAllPageDownloaded()
    }

    @IntDef(MODE_READ, MODE_DOWNLOAD)
    @Retention
    annotation class Mode

    @IntDef(STATE_NONE, STATE_DOWNLOADING, STATE_FINISHED, STATE_FAILED)
    @Retention(AnnotationRetention.SOURCE)
    annotation class State
    interface OnSpiderListener {
        fun onGetPages(pages: Int)
        fun onGet509(index: Int)
        fun onPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int)
        fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int)
        fun onPageFailure(index: Int, error: String?, finished: Int, downloaded: Int, total: Int)
        fun onFinish(finished: Int, downloaded: Int, total: Int, publishFailed: Boolean = false)
        fun onGetImageSuccess(index: Int, image: Image?)
        fun onGetImageFailure(index: Int, error: String?)
    }

    private val mWorkerScope = object {
        private val mFetcherJobMap = hashMapOf<Int, Job>()
        private val mSemaphore = Semaphore(Settings.downloadThreadCount)
        private val pTokenLock = Mutex()
        private var showKey: String? = null
        private val showKeyLock = Mutex()
        private val mDownloadDelay = Settings.downloadDelay.milliseconds
        private val downloadTimeout = Settings.downloadTimeout.seconds
        private var lastRequestTime = TimeSource.Monotonic.markNow()

        @Volatile
        private var isDownloadMode = false

        fun cancelDecode(index: Int) {
            decoder.cancel(index)
        }

        @Synchronized
        fun enterDownloadMode() {
            if (isDownloadMode) return
            updateRAList((0 until size).toList())
            isDownloadMode = true
        }

        fun updateRAList(list: List<Int>, cancelBounds: Pair<Int, Int> = 0 to Int.MAX_VALUE) {
            if (isDownloadMode) return
            synchronized(mFetcherJobMap) {
                mFetcherJobMap.forEach { (i, job) ->
                    if (i < cancelBounds.first || i > cancelBounds.second) {
                        job.cancel()
                    }
                }
                list.forEach {
                    if (mFetcherJobMap[it]?.isActive != true) {
                        doLaunchDownloadJob(it, false)
                    }
                }
            }
        }

        fun clearRAList() {
            synchronized(mFetcherJobMap) {
                mFetcherJobMap.forEach { (_, job) ->
                    job.cancel()
                }
                mFetcherJobMap.clear()
            }
        }

        fun leaveDownloadMode(): List<Job> = synchronized(mFetcherJobMap) {
            isDownloadMode = false
            mFetcherJobMap.values.toList().also { jobs ->
                jobs.forEach { it.cancel() }
                mFetcherJobMap.clear()
            }
        }

        private fun doLaunchDownloadJob(index: Int, force: Boolean) {
            val state = mPageStateArray[index]
            if (!force && state == STATE_FINISHED) return
            val currentJob = mFetcherJobMap[index]
            val skipHath = force && currentJob?.isActive == true
            if (force) currentJob?.cancel(CancellationException(FORCE_RETRY))
            if (currentJob?.isActive != true) {
                mFetcherJobMap[index] = launch {
                    runCatching {
                        if (force) currentJob?.join()
                        mSemaphore.withPermit {
                            doInJob(index, force, skipHath)
                        }
                    }.onFailure {
                        if (it is CancellationException) {
                            if (mReadReference > 0) {
                                Log.d(WORKER_DEBUG_TAG, "Download image $index cancelled")
                                if (it.message != FORCE_RETRY) {
                                    updatePageState(index, STATE_FAILED, "Cancelled")
                                }
                            }
                            throw it
                        }
                        updatePageState(index, STATE_FAILED, ExceptionUtils.getReadableString(it))
                    }
                }
            }
        }

        fun launch(index: Int, force: Boolean = false) {
            check(index in 0 until size)
            if (force) decoder.cancel(index)
            synchronized(mFetcherJobMap) {
                if (!isDownloadMode) doLaunchDownloadJob(index, force)
                decoder.launch(index, force && !isDownloadMode, mFetcherJobMap[index])
            }
        }

        private suspend fun doInJob(index: Int, force: Boolean, skipHath: Boolean) {
            val refreshArchive = force && DownloadStorage.isCompletedArchive(galleryInfo.gid)
            val previousPToken: String?
            val pToken: String
            pTokenLock.withLock {
                if (!force && index in mSpiderDen) {
                    return updatePageState(index, STATE_FINISHED)
                }
                pToken = getPToken(index) ?: return updatePageState(index, STATE_FAILED, PTOKEN_FAILED_MESSAGE)
                previousPToken = getPToken(index - 1)

                if (!refreshArchive && (mOldDownloadDir != null || mSpiderInfo.upgradeFrom != null)) {
                    (mOldHashMap?.get(pToken) ?: mOldHashMap?.get(pToken.take(10)))?.let { oldIndex ->
                        if (mOldDownloadDir?.let { mSpiderDen.copyFromUniFileToDownloadDir(it, oldIndex, index) } == true || mSpiderInfo.upgradeFrom?.let { mSpiderDen.copyFromArchive(it, oldIndex, index) } == true) {
                            return updatePageState(index, STATE_FINISHED)
                        }
                    }
                }

                // The lock for delay should be acquired before anything else to maintain FIFO order
                delay(mDownloadDelay - lastRequestTime.elapsedNow())
                lastRequestTime = TimeSource.Monotonic.markNow()
            }
            updatePageState(index, STATE_DOWNLOADING)

            var skipHathKey: String? = null
            var originImageUrl: String? = null
            var error: String? = null
            var forceHtml = false
            runSuspendCatching {
                repeat(2) { retries ->
                    var imageUrl: String? = null
                    var localShowKey: String?

                    showKeyLock.withLock {
                        localShowKey = showKey
                        if (localShowKey == null || forceHtml) {
                            var pageUrl = EhUrl.getPageUrl(mSpiderInfo.gid, index, pToken)
                            // Skipping H@H costs 50 points, only use it as last resort
                            if (skipHathKey != null) {
                                pageUrl += if ("?" in pageUrl) {
                                    "&nl=$skipHathKey"
                                } else {
                                    "?nl=$skipHathKey"
                                }
                            }
                            EhEngine.getGalleryPage(pageUrl, mSpiderInfo.gid, mSpiderInfo.token)
                                .let { result ->
                                    check509(result.imageUrl)
                                    imageUrl = result.imageUrl
                                    skipHathKey = result.skipHathKey
                                    originImageUrl = result.originImageUrl
                                    localShowKey = result.showKey
                                    showKey = result.showKey
                                }
                        }
                    }

                    if (imageUrl == null) {
                        runSuspendCatching {
                            EhEngine.getGalleryPageApi(
                                mSpiderInfo.gid,
                                index,
                                pToken,
                                localShowKey,
                                previousPToken,
                            )
                        }.getOrElse {
                            forceHtml = true
                            return@repeat
                        }.let {
                            check509(it.imageUrl)
                            imageUrl = it.imageUrl
                            skipHathKey = it.skipHathKey
                            originImageUrl = it.originImageUrl
                        }
                    }

                    if (retries == 0 && skipHath) {
                        forceHtml = true
                        return@repeat
                    }

                    val targetImageUrl: String?
                    val referer: String?

                    if (Settings.getDownloadOriginImage(refreshArchive || mSpiderDen.downloadDir != null) && originImageUrl != null) {
                        if (retries == 1 && skipHathKey != null) {
                            originImageUrl += if ("?" in originImageUrl!!) {
                                "&nl=$skipHathKey"
                            } else {
                                "?nl=$skipHathKey"
                            }
                        }
                        val pageUrl = EhUrl.getPageUrl(mSpiderInfo.gid, index, pToken)
                        targetImageUrl = EhEngine.getOriginalImageUrl(originImageUrl!!, pageUrl)
                        referer = EhUrl.referer
                    } else {
                        // Original image url won't change, so only set forceHtml in this case
                        forceHtml = true
                        targetImageUrl = imageUrl
                        referer = null
                    }
                    checkNotNull(targetImageUrl)

                    repeat(3) { times ->
                        var archivePageReceived = false
                        runCatching {
                            Log.d(WORKER_DEBUG_TAG, "Start download image $index attempt #$times")
                            val success = mSpiderDen.makeHttpCallAndSaveImage(
                                index,
                                targetImageUrl,
                                referer,
                                refreshArchive,
                                downloadTimeout,
                                onArchivePage = { name, page ->
                                    archivePageReceived = true
                                    decoder.showAndSaveArchivePage(index, name, page)
                                },
                            ) { contentLength, receivedSize, bytesRead ->
                                notifyPageDownload(index, contentLength, receivedSize, bytesRead)
                            }

                            check(success)
                            Log.d(WORKER_DEBUG_TAG, "Download image $index succeed")
                            updatePageState(index, STATE_FINISHED)
                            return
                        }.onFailure {
                            if (archivePageReceived) throw it
                            if (!refreshArchive) mSpiderDen.remove(index)
                            Log.d(WORKER_DEBUG_TAG, "Download image $index attempt #$times failed")
                            error = when (it) {
                                is TimeoutCancellationException -> ERROR_TIMEOUT
                                is CancellationException -> throw it
                                else -> ExceptionUtils.getReadableString(it)
                            }
                        }
                    }
                }
            }.onFailure {
                when (it) {
                    is QuotaExceededException -> notifyGet509(index)
                }
                error = ExceptionUtils.getReadableString(it)
            }
            updatePageState(index, STATE_FAILED, error)
        }

        private val decoder = object {
            private val mSemaphore = Semaphore(4)
            private val mDecodeJobMap = hashMapOf<Int, Job>()

            fun cancel(index: Int) {
                synchronized(mDecodeJobMap) {
                    mDecodeJobMap.remove(index)?.cancel()
                }
            }

            suspend fun showAndSaveArchivePage(index: Int, name: String, page: UniFile) {
                val context = currentCoroutineContext()
                val source = object : UniFileSource {
                    override val source = page
                    override fun close() {}
                }
                val image = mSemaphore.withPermit { Image.decode(source) }
                var displayed = false
                try {
                    context.ensureActive()
                    checkNotNull(image) { DECODE_ERROR }
                    mSpiderDen.refreshArchivePage(index, name, page) {
                        context.ensureActive()
                        if (mReadReference > 0) {
                            notifyGetImageSuccess(index, image)
                            displayed = true
                        }
                    }
                } finally {
                    if (!displayed) image?.recycle()
                }
            }

            fun launch(index: Int, force: Boolean, fetch: Job?) {
                synchronized(mDecodeJobMap) {
                    val currentJob = mDecodeJobMap[index]
                    if (currentJob?.isActive != true) {
                        mDecodeJobMap[index] = launch {
                            doInJob(index, force, fetch)
                        }
                    }
                }
            }

            private suspend fun doInJob(index: Int, force: Boolean, fetch: Job?) {
                fetch?.join()
                // CBZ 刷新已从下载到的页面直接通知阅读器，避免换包后重复解压、解码。
                if (force && DownloadStorage.isCompletedArchive(galleryInfo.gid)) return
                val image = try {
                    // 限制在途页面的内存占用，等待解码许可时不提前解压 CBZ。
                    mSemaphore.withPermit {
                        currentCoroutineContext().ensureActive()
                        val src = mSpiderDen.getImageSource(index) ?: return
                        Image.decode(src)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.e(TAG, "Cannot read gallery page", error)
                    notifyGetImageFailure(index, READ_ERROR)
                    return
                }
                runCatching {
                    currentCoroutineContext().ensureActive()
                }.onFailure {
                    image?.recycle()
                    throw it
                }
                if (image == null) {
                    notifyGetImageFailure(index, DECODE_ERROR)
                } else {
                    notifyGetImageSuccess(index, image)
                }
            }
        }
    }

    companion object {
        private val TAG = SpiderQueen::class.java.simpleName
        const val MODE_READ = 0
        const val MODE_DOWNLOAD = 1
        const val STATE_NONE = 0
        const val STATE_DOWNLOADING = 1
        const val STATE_FINISHED = 2
        const val STATE_FAILED = 3
        const val SPIDER_INFO_FILENAME = ".ehreader"
        const val GET_FULL_HASH = true
        private val sQueenMap = LongSparseArray<SpiderQueen>()
        private val stopping = mutableMapOf<Long, Job>()
        private val PTOKEN_FAILED_MESSAGE = GetText.getString(R.string.error_get_ptoken_error)
        private val ERROR_TIMEOUT = GetText.getString(R.string.error_timeout)
        private val DECODE_ERROR = GetText.getString(R.string.error_decoding_failed)
        private val READ_ERROR = GetText.getString(R.string.error_reading_failed)
        private val URL_509_PATTERN = Regex("\\.org/.+/509s?\\.gif")
        private const val FORCE_RETRY = "Force retry"
        private const val WORKER_DEBUG_TAG = "SpiderQueenWorker"

        @Synchronized
        fun isInUse(gid: Long): Boolean = sQueenMap[gid]?.let { it.mReadReference > 0 || it.mDownloadReference > 0 } == true || stopping[gid]?.isCompleted == false

        suspend fun awaitStopped(gid: Long) {
            synchronized(this) { stopping[gid] }?.join()
        }

        fun reset(gid: Long) {
            sQueenMap[gid]?.resetStates()
        }

        private fun check509(url: String) {
            if (URL_509_PATTERN in url) throw QuotaExceededException()
        }

        fun obtainSpiderQueen(galleryInfo: GalleryInfo, @Mode mode: Int): SpiderQueen = GalleryOperations.available(galleryInfo.gid) {
            synchronized(this) { obtainAvailableQueen(galleryInfo, mode) }
        } ?: throw java.io.IOException("Gallery is being maintained")

        /** 删除或上次退出尚未完成时留在队首，其他异常仍交给调用方处理。 */
        fun obtainDownloadQueenIfAvailable(info: GalleryInfo): SpiderQueen? = GalleryOperations.available(info.gid) {
            synchronized(this) {
                if (stopping[info.gid]?.isCompleted == false || sQueenMap[info.gid]?.downloadExit?.isCompleted == false) null else obtainAvailableQueen(info, MODE_DOWNLOAD)
            }
        }

        private fun obtainAvailableQueen(galleryInfo: GalleryInfo, @Mode mode: Int): SpiderQueen {
            val gid = galleryInfo.gid
            check(stopping[gid]?.isCompleted != false) { "Gallery is stopping; retry shortly" }
            return (sQueenMap[gid] ?: SpiderQueen(galleryInfo).also { sQueenMap[gid] = it }).apply {
                setMode(mode)
            }
        }

        @Synchronized
        fun releaseSpiderQueen(queen: SpiderQueen, @Mode mode: Int) {
            queen.run {
                clearMode(mode)
                if (mReadReference == 0 && mDownloadReference == 0) {
                    val gid = galleryInfo.gid
                    val job = stop()
                    stopping[gid] = job
                    job.invokeOnCompletion { synchronized(this@Companion) { if (stopping[gid] === job) stopping.remove(gid) } }
                    sQueenMap.remove(galleryInfo.gid)
                } else if (mode == MODE_DOWNLOAD) {
                    downloadExit = leaveDownloadForReading()
                } else {
                    launchIO { if (awaitReady()) updateMode() }
                }
            }
        }

        fun readPreviews(body: String, index: Int, spiderInfo: SpiderInfo) {
            spiderInfo.previewPages = GalleryDetailParser.parsePreviewPages(body)
            val previewSet = GalleryDetailParser.parsePreviewSet(body)
            if (previewSet.size() > 0) {
                if (index == 0) {
                    spiderInfo.previewPerPage = previewSet.size()
                } else {
                    spiderInfo.previewPerPage = previewSet.getPosition(0) / index
                }
            }
            for (i in 0 until previewSet.size()) {
                if (GET_FULL_HASH) {
                    spiderInfo.pTokenMap[previewSet.getPosition(i)] = previewSet.getSha1At(i)
                } else {
                    GalleryPageUrlParser.parse(previewSet.getPageUrlAt(i))?.let {
                        spiderInfo.pTokenMap[it.page] = it.pToken
                    }
                }
            }
        }
    }
}
