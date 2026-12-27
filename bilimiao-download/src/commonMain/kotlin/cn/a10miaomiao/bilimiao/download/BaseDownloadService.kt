package cn.a10miaomiao.bilimiao.download

import cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo
import cn.a10miaomiao.bilimiao.download.entry.BiliDownloadMediaFileInfo
import cn.a10miaomiao.bilimiao.download.entry.CurrentDownloadInfo
import com.a10miaomiao.bilimiao.comm.datastore.DownloadSettings
import com.a10miaomiao.bilimiao.comm.datastore.appDataStore
import com.a10miaomiao.bilimiao.comm.miao.MiaoJson
import com.a10miaomiao.bilimiao.comm.network.MiaoHttp
import com.a10miaomiao.bilimiao.comm.network.MiaoHttp.Companion.bytes
import com.a10miaomiao.bilimiao.comm.utils.CompressionTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException

/**
 * 下载服务基类（平台无关）。
 *
 * - Android：由 [DownloadService] 继承，挂载到 Service 生命周期并附加系统通知。
 * - 桌面端：由 [DownloadServiceDesktop] 继承，使用普通协程作用域与桌面通知器。
 *
 * 支持并发队列、任务级暂停/恢复、全局暂停/恢复、限速以及分片断点续传。
 */
abstract class BaseDownloadService(
    val scope: CoroutineScope,
) {

    /** 平台提供的下载状态通知器（系统通知/桌面通知）。 */
    protected abstract val notifier: DownloadNotifier

    /** 平台提供的下载根目录。 */
    protected abstract val downloadPathProvider: DownloadPathProvider

    private val lock = Any()
    private val controlMutex = Mutex()

    @Volatile
    private var settings = DownloadSettings()
    private val rateLimiter = DownloadRateLimiter()
    private var idCounter = 1L

    private val _downloadList = mutableListOf<BiliDownloadEntryAndPathInfo>()
    private val activeTasks = mutableMapOf<String, ActiveTask>()
    private val queuedTasks = ArrayDeque<QueuedTask>()
    private val pausedStates = mutableMapOf<Long, CurrentDownloadInfo>()

    private val playUrlCache = mutableMapOf<String, BiliDownloadMediaFileInfo>()
    private val playUrlPrefetching = mutableSetOf<String>()

    val downloadListFlow = MutableStateFlow<List<BiliDownloadEntryAndPathInfo>>(emptyList())
    val downloadListVersion = MutableStateFlow(0)
    val downloadStates = MutableStateFlow<Map<Long, CurrentDownloadInfo>>(emptyMap())
    val isReady = MutableStateFlow(false)

    /** 兼容旧调用方：最近一次有更新的活动任务。 */
    val curDownload = MutableStateFlow<CurrentDownloadInfo?>(null)

    /** 列表快照（线程安全）。 */
    val downloadList: List<BiliDownloadEntryAndPathInfo>
        get() = synchronized(lock) { snapshotListLocked() }

    private class QueuedTask(
        val pathInfo: BiliDownloadEntryAndPathInfo,
        val taskId: Long,
        val state: CurrentDownloadInfo,
    )

    private class ActiveTask(
        val pathInfo: BiliDownloadEntryAndPathInfo,
        val taskId: Long,
        val state: CurrentDownloadInfo,
    ) {
        var job: Job? = null
        var videoManager: DownloadManager? = null
        var audioManager: DownloadManager? = null

        @Volatile
        var cancelledByUser = false

        @Volatile
        var deleted = false

        @Volatile
        var videoDone = false

        @Volatile
        var audioDone = true

        /** 是否已经进入音频下载阶段（此时进度条只展示音频进度）。 */
        @Volatile
        var audioPhase = false

        @Volatile
        var videoSize = 0L

        @Volatile
        var audioSize = 0L

        @Volatile
        var videoProgress = 0L

        @Volatile
        var audioProgress = 0L

        /** 番剧/视频的总时长（毫秒），用于完成后写入 entry.json。 */
        var totalTimeMillis: Long = 0L
    }

    private class TaskFailureException(
        val failStatus: Int,
        cause: Throwable?,
    ) : Exception(cause?.message, cause)

    /**
     * 服务初始化入口，由子类在其生命周期/启动时调用一次。
     */
    fun initialize() {
        scope.launch {
            appDataStore.data
                .map { DownloadSettings.fromPreferences(it) }
                .distinctUntilChanged()
                .collect { newSettings ->
                    val old = settings
                    settings = newSettings
                    rateLimiter.bytesPerSecond = newSettings.speedLimitBytesPerSecond
                    if (newSettings.maxConcurrentTasks > old.maxConcurrentTasks) {
                        dispatch()
                    }
                }
        }
        scope.launch(Dispatchers.IO) {
            readDownloadList()
        }
    }

    fun readDownloadList() {
        val downloadDir = File(getDownloadPath())
        if (!downloadDir.exists()) {
            downloadDir.mkdirs()
        }
        val list = mutableListOf<BiliDownloadEntryAndPathInfo>()
        downloadDir.listFiles()
            ?.filter { it.isDirectory }
            ?.forEach {
                list.addAll(readDownloadDirectory(it))
            }
        // 按合集分组：合集之间按最新更新/创建时间降序排列，合集内保持分P/分集正序
        val grouped = list.groupBy { entry ->
            if (entry.entry.ep != null) {
                "ep_${entry.entry.season_id ?: entry.pageDirPath}"
            } else {
                "av_${entry.entry.avid ?: entry.pageDirPath}"
            }
        }
        val sorted = grouped.values
            .sortedByDescending { entries ->
                entries.maxOfOrNull { maxOf(it.entry.time_update_stamp, it.entry.time_create_stamp) } ?: 0L
            }
            .flatMap { entries -> entries.sortedWith(downloadEntryComparator) }
            .toMutableList()
        synchronized(lock) {
            _downloadList.clear()
            _downloadList.addAll(sorted)
            publishListLocked()
            publishStatesLocked()
            isReady.value = true
        }
    }

    fun readDownloadDirectory(dir: File): List<BiliDownloadEntryAndPathInfo> {
        if (!dir.exists() || !dir.isDirectory) {
            return emptyList()
        }
        return dir.listFiles()
            ?.filter { pageDir -> pageDir.isDirectory }
            ?.map { File(it.path, "entry.json") }
            ?.filter { it.exists() }
            ?.mapNotNull { file ->
                runCatching {
                    val entryJson = file.readText()
                    val entry = MiaoJson.fromJson<BiliDownloadEntryInfo>(entryJson)
                    BiliDownloadEntryAndPathInfo(
                        entry = entry,
                        entryDirPath = file.parent,
                        pageDirPath = file.parentFile.parent
                    )
                }.getOrNull()
            }
            ?.sortedWith(downloadEntryComparator)
            ?: emptyList()
    }

    fun isInWaitDownloadQueue(dirPath: String): Boolean {
        synchronized(lock) {
            return queuedTasks.any { it.pathInfo.entryDirPath == dirPath }
        }
    }

    /**
     * 创建任务。
     */
    fun createDownload(biliEntry: BiliDownloadEntryInfo) {
        val entryDir = getDownloadFileDir(biliEntry)
        val entryDirPath = entryDir.absolutePath
        val existingIncomplete = synchronized(lock) {
            _downloadList.firstOrNull {
                it.entryDirPath == entryDirPath && !it.entry.is_completed
            }
        }
        if (existingIncomplete != null) {
            // 同一分P已有未完成任务（等待中/暂停/失败/下载中），复用原任务，避免重复条目和覆盖断点
            enqueue(existingIncomplete)
            return
        }
        val entryJsonFile = File(entryDir, "entry.json")
        writeTextAtomic(entryJsonFile, MiaoJson.toJson(biliEntry))
        val biliDownInfo = BiliDownloadEntryAndPathInfo(
            entry = biliEntry,
            pageDirPath = entryDir.parentFile?.absolutePath ?: entryDir.absolutePath,
            entryDirPath = entryDirPath,
        )
        synchronized(lock) {
            val existingIndex = _downloadList.indexOfFirst { it.entryDirPath == biliDownInfo.entryDirPath }
            if (existingIndex >= 0) {
                _downloadList.removeAt(existingIndex)
            }
            val index = _downloadList.indexOfFirst {
                if (biliEntry.avid != null) {
                    biliEntry.avid == it.entry.avid
                } else {
                    biliEntry.season_id == it.entry.season_id
                }
            }
            if (index >= 0) {
                _downloadList.add(index, biliDownInfo)
            } else {
                _downloadList.add(biliDownInfo)
            }
            pausedStates.remove(biliEntry.key)
            publishListLocked()
            publishStatesLocked()
        }
        enqueue(biliDownInfo)
    }

    fun startDownload(entryDirPath: String) {
        val biliDownInfo = synchronized(lock) {
            _downloadList.find { it.entryDirPath == entryDirPath }
        } ?: return
        if (biliDownInfo.entry.is_completed) {
            return
        }
        enqueue(biliDownInfo)
    }

    private fun enqueue(pathInfo: BiliDownloadEntryAndPathInfo) {
        var added = false
        synchronized(lock) {
            if (pathInfo.entry.is_completed) { return }
            if (activeTasks.containsKey(pathInfo.entryDirPath)) { return }
            if (queuedTasks.any { it.pathInfo.entryDirPath == pathInfo.entryDirPath }) { return }
            val taskId = idCounter++
            val state = makeState(pathInfo, taskId)
            pausedStates.remove(pathInfo.entry.key)
            queuedTasks.add(QueuedTask(pathInfo, taskId, state))
            publishStatesLocked()
            added = true
        }
        if (added) {
            prefetchPlayUrl(pathInfo)
            dispatch()
        }
    }

    private fun makeState(pathInfo: BiliDownloadEntryAndPathInfo, taskId: Long): CurrentDownloadInfo {
        val biliEntry = pathInfo.entry
        return CurrentDownloadInfo(
            taskId = taskId,
            parentDirPath = pathInfo.pageDirPath,
            parentId = biliEntry.season_id ?: biliEntry.avid?.toString() ?: "",
            id = biliEntry.key,
            name = biliEntry.name,
            url = "",
            length = biliEntry.total_time_milli,
            size = biliEntry.total_bytes,
            progress = biliEntry.downloaded_bytes,
            status = CurrentDownloadInfo.STATUS_WAIT,
        )
    }

    private fun dispatch() {
        val toStart = mutableListOf<ActiveTask>()
        synchronized(lock) {
            val limit = settings.maxConcurrentTasks.coerceAtLeast(1)
            while (activeTasks.size < limit && queuedTasks.isNotEmpty()) {
                val queued = queuedTasks.removeFirst()
                if (queued.pathInfo.entry.is_completed) { continue }
                if (activeTasks.containsKey(queued.pathInfo.entryDirPath)) { continue }
                val task = ActiveTask(queued.pathInfo, queued.taskId, queued.state)
                activeTasks[queued.pathInfo.entryDirPath] = task
                toStart.add(task)
            }
            if (toStart.isNotEmpty()) {
                publishStatesLocked()
            }
        }
        if (toStart.isNotEmpty()) {
            updateNotification()
            toStart.forEach(::launchTask)
        }
    }

    private fun launchTask(task: ActiveTask) {
        task.job = scope.launch {
            var finalStatus: Int? = null
            var failure: Throwable? = null
            try {
                executeTask(task)
                finalStatus = CurrentDownloadInfo.STATUS_COMPLETED
            } catch (e: TaskFailureException) {
                finalStatus = e.failStatus
                failure = e.cause ?: e
            } catch (e: DownloadPausedException) {
                finalStatus = CurrentDownloadInfo.STATUS_PAUSE
                failure = e
            } catch (e: CancellationException) {
                finalStatus = CurrentDownloadInfo.STATUS_PAUSE
            } catch (e: Throwable) {
                finalStatus = CurrentDownloadInfo.STATUS_FAIL_DOWNLOAD
                failure = e
            } finally {
                withContext(NonCancellable) {
                    finalizeTask(task, finalStatus, failure)
                }
            }
        }
    }

    private suspend fun executeTask(task: ActiveTask) {
        val entry = task.pathInfo.entry
        val entryDir = File(task.pathInfo.entryDirPath)
        val videoDirName = entry.type_tag ?: entry.video_quality.toString()
        val videoDir = File(entryDir, videoDirName)
        entryDir.mkdirs()
        videoDir.mkdirs()

        // 弹幕失败不再阻塞视频下载
        val danmakuXMLFile = File(entryDir, "danmaku.xml")
        if (!danmakuXMLFile.exists()) {
            updateTaskStatus(task, CurrentDownloadInfo.STATUS_GET_DANMAKU)
            try {
                val res = MiaoHttp.request {
                    url = BiliPalyUrlHelper.danmakuXMLUrl(entry)
                }.awaitCall()
                val xmlBytes = CompressionTools.decompressXML(res.bytes())
                writeBytesAtomic(danmakuXMLFile, xmlBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 弹幕是附加内容，获取失败只记录日志，继续下载视频
                e.printStackTrace()
            }
        }

        updateTaskStatus(task, CurrentDownloadInfo.STATUS_GET_PLAYURL)
        val mediaFileInfo = try {
            takePrefetchedPlayUrl(task.pathInfo.entryDirPath)
                ?: retryWithBackoff(
                    maxRetry = settings.maxRetry,
                ) {
                    BiliPalyUrlHelper.playUrl(entry)
                }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw TaskFailureException(CurrentDownloadInfo.STATUS_FAIL_PLAYURL, e)
        }

        val mediaJsonFile = File(videoDir, "index.json")
        writeTextAtomic(mediaJsonFile, MiaoJson.toJson(mediaFileInfo))

        when (mediaFileInfo) {
            is BiliDownloadMediaFileInfo.Type1 -> {
                downloadType1(task, mediaFileInfo, videoDir)
            }
            is BiliDownloadMediaFileInfo.Type2 -> {
                downloadType2(task, mediaFileInfo, videoDir)
            }
            is BiliDownloadMediaFileInfo.None -> {
                throw TaskFailureException(
                    CurrentDownloadInfo.STATUS_FAIL_PLAYURL,
                    IOException(mediaFileInfo.message.ifBlank { "获取播放地址失败" }),
                )
            }
        }
    }

    private suspend fun downloadType1(
        task: ActiveTask,
        mediaFileInfo: BiliDownloadMediaFileInfo.Type1,
        videoDir: File,
    ) {
        val entry = task.pathInfo.entry
        val segment = mediaFileInfo.segment_list.firstOrNull()
            ?: throw TaskFailureException(
                CurrentDownloadInfo.STATUS_FAIL_PLAYURL,
                IOException("暂无可用视频分段"),
            )
        val header = mediaFileInfo.httpHeader()
        val state = task.state
        state.length = segment.duration
        state.status = CurrentDownloadInfo.STATUS_DOWNLOADING
        task.videoSize = segment.bytes
        task.audioSize = 0L
        task.audioDone = true
        synchronized(lock) { publishStatesLocked() }
        updateNotification()

        val videoInfo = CurrentDownloadInfo(
            taskId = task.taskId,
            parentDirPath = state.parentDirPath,
            parentId = state.parentId,
            id = entry.key,
            name = entry.name,
            url = segment.url,
            length = segment.duration,
            size = segment.bytes,
            progress = entry.downloaded_bytes,
            status = CurrentDownloadInfo.STATUS_DOWNLOADING,
            header = header,
        )
        val videoManager = DownloadManager(
            downloadInfo = videoInfo,
            urlCandidates = listOf(segment.url) + segment.backup_urls,
            settings = settings,
            rateLimiter = rateLimiter,
        )
        task.videoManager = videoManager
        try {
            videoManager.download(File(videoDir, "0.${mediaFileInfo.format}")) { info ->
                onManagerProgress(task, isVideo = true, info)
            }
            task.videoDone = true
        } catch (e: CancellationException) {
            throw e
        } catch (e: DownloadPausedException) {
            throw e
        } catch (e: Throwable) {
            throw TaskFailureException(CurrentDownloadInfo.STATUS_FAIL_DOWNLOAD, e)
        }
    }

    private suspend fun downloadType2(
        task: ActiveTask,
        mediaFileInfo: BiliDownloadMediaFileInfo.Type2,
        videoDir: File,
    ) {
        val entry = task.pathInfo.entry
        val videoFileInfo = mediaFileInfo.video.firstOrNull()
            ?: throw TaskFailureException(
                CurrentDownloadInfo.STATUS_FAIL_PLAYURL,
                IOException("暂无可用视频流"),
            )
        val audioFileInfo = mediaFileInfo.audio?.firstOrNull()
        val header = mediaFileInfo.httpHeader()
        task.totalTimeMillis = if (mediaFileInfo.duration > 0L) mediaFileInfo.duration * 1000L else 0L
        task.audioDone = audioFileInfo == null
        task.audioSize = audioFileInfo?.size ?: 0L

        val state = task.state
        state.length = mediaFileInfo.duration
        state.status = CurrentDownloadInfo.STATUS_DOWNLOADING
        synchronized(lock) {
            entry.page_data?.let {
                entry.page_data = it.copy(
                    height = videoFileInfo.height,
                    width = videoFileInfo.width,
                )
            }
            entry.ep?.let {
                entry.ep = it.copy(
                    height = videoFileInfo.height,
                    width = videoFileInfo.width,
                )
            }
            publishStatesLocked()
        }
        writeTextAtomic(File(task.pathInfo.entryDirPath, "entry.json"), MiaoJson.toJson(entry))
        updateNotification()

        val videoInfo = CurrentDownloadInfo(
            taskId = task.taskId,
            parentDirPath = state.parentDirPath,
            parentId = state.parentId,
            id = entry.key,
            name = entry.name,
            url = videoFileInfo.base_url,
            length = mediaFileInfo.duration,
            size = 0L,
            progress = 0L,
            status = CurrentDownloadInfo.STATUS_DOWNLOADING,
            header = header,
        )
        val videoManager = DownloadManager(
            downloadInfo = videoInfo,
            urlCandidates = listOf(videoFileInfo.base_url) + videoFileInfo.backup_url.orEmpty(),
            settings = settings,
            rateLimiter = rateLimiter,
        )
        task.videoManager = videoManager

        val audioManager = audioFileInfo?.let { audio ->
            val audioInfo = CurrentDownloadInfo(
                taskId = task.taskId,
                parentDirPath = state.parentDirPath,
                parentId = state.parentId,
                id = entry.key,
                name = entry.name,
                url = audio.base_url,
                length = mediaFileInfo.duration,
                size = audio.size,
                progress = 0L,
                status = CurrentDownloadInfo.STATUS_DOWNLOADING,
                header = header,
            )
            DownloadManager(
                downloadInfo = audioInfo,
                urlCandidates = listOf(audio.base_url) + audio.backup_url.orEmpty(),
                settings = settings,
                rateLimiter = rateLimiter,
            ).also { task.audioManager = it }
        }

        try {
            // 先下视频，进度条跑完后重置为音频进度再下载音频
            videoManager.download(File(videoDir, "video.m4s")) { info ->
                onManagerProgress(task, isVideo = true, info)
            }
            task.videoDone = true
            onPhaseFinished(task, isVideo = true)
            if (audioManager != null) {
                // 给 UI 一帧时间显示视频分量跑满，再重置为音频进度
                delay(150L)
                synchronized(lock) {
                    task.audioPhase = true
                    task.audioDone = false
                    task.audioProgress = 0L
                    task.state.size = task.audioSize
                    task.state.progress = 0L
                    task.state.status = CurrentDownloadInfo.STATUS_AUDIO_DOWNLOADING
                    publishStatesLocked()
                }
                updateNotification()
                audioManager.download(File(videoDir, "audio.m4s")) { info ->
                    onManagerProgress(task, isVideo = false, info)
                }
                task.audioDone = true
                onPhaseFinished(task, isVideo = false)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: DownloadPausedException) {
            throw e
        } catch (e: TaskFailureException) {
            throw e
        } catch (e: Throwable) {
            throw TaskFailureException(CurrentDownloadInfo.STATUS_FAIL_DOWNLOAD, e)
        }
    }

    private fun onManagerProgress(
        task: ActiveTask,
        isVideo: Boolean,
        info: CurrentDownloadInfo,
    ) {
        synchronized(lock) {
            if (task.deleted) return
            if (isVideo) {
                if (info.size > 0L) task.videoSize = info.size
                task.videoProgress = info.progress.coerceAtLeast(0L)
            } else {
                if (info.size > 0L) task.audioSize = info.size
                task.audioProgress = info.progress.coerceAtLeast(0L)
            }
            val totalSize = task.videoSize + task.audioSize
            // 进度条按阶段展示：视频阶段看视频进度，音频阶段看音频进度
            if (task.audioPhase) {
                task.state.size = task.audioSize
                task.state.progress = if (task.audioSize > 0L) {
                    task.audioProgress.coerceAtMost(task.audioSize)
                } else {
                    task.audioProgress
                }
            } else {
                task.state.size = task.videoSize
                task.state.progress = if (task.videoSize > 0L) {
                    task.videoProgress.coerceAtMost(task.videoSize)
                } else {
                    task.videoProgress
                }
            }
            if (task.state.status != CurrentDownloadInfo.STATUS_GET_DANMAKU &&
                task.state.status != CurrentDownloadInfo.STATUS_GET_PLAYURL
            ) {
                task.state.status = if (task.audioPhase) {
                    CurrentDownloadInfo.STATUS_AUDIO_DOWNLOADING
                } else {
                    CurrentDownloadInfo.STATUS_DOWNLOADING
                }
            }
            if (totalSize > 0L && task.pathInfo.entry.total_bytes != totalSize) {
                task.pathInfo.entry.total_bytes = totalSize
                publishListLocked()
            }
            publishStatesLocked()
        }
        updateNotification()
    }

    /**
     * 单个阶段（视频或音频）下载完成时把进度条补齐到 100%。
     */
    private fun onPhaseFinished(task: ActiveTask, isVideo: Boolean) {
        synchronized(lock) {
            if (task.deleted) return
            if (isVideo && task.videoSize > 0L) {
                task.videoProgress = task.videoSize
            }
            if (!isVideo && task.audioSize > 0L) {
                task.audioProgress = task.audioSize
            }
            if (isVideo) {
                task.state.size = task.videoSize
                task.state.progress = task.videoProgress
            } else {
                task.state.size = task.audioSize
                task.state.progress = task.audioProgress
            }
            publishStatesLocked()
        }
        updateNotification()
    }

    private fun updateTaskStatus(task: ActiveTask, status: Int) {
        synchronized(lock) {
            if (task.deleted) return
            task.state.status = status
            publishStatesLocked()
        }
        updateNotification()
    }

    private fun finalizeTask(
        task: ActiveTask,
        finalStatus: Int?,
        failure: Throwable?,
    ) {
        var completed = false
        var failed = false
        var completedInfo: CurrentDownloadInfo? = null
        val deleted = task.deleted
        val entry = task.pathInfo.entry
        synchronized(lock) {
            activeTasks.remove(task.pathInfo.entryDirPath)
            val totalSize = task.videoSize + task.audioSize
            val totalProgress = task.videoProgress + task.audioProgress
            task.state.size = if (totalSize > 0L) totalSize else task.state.size
            task.state.progress = if (totalSize > 0L) {
                totalProgress.coerceAtMost(totalSize)
            } else {
                totalProgress
            }
            when {
                deleted -> {
                    pausedStates.remove(entry.key)
                    publishStatesLocked()
                }
                finalStatus == CurrentDownloadInfo.STATUS_COMPLETED -> {
                    completed = true
                    entry.is_completed = true
                    entry.total_bytes = task.state.size
                    entry.downloaded_bytes = task.state.size
                    if (task.totalTimeMillis > 0L) {
                        entry.total_time_milli = task.totalTimeMillis
                    }
                    task.state.progress = task.state.size
                    task.state.status = CurrentDownloadInfo.STATUS_COMPLETED
                    completedInfo = task.state.copy()
                    pausedStates.remove(entry.key)
                    publishListLocked()
                    publishStatesLocked()
                }
                else -> {
                    val status = finalStatus ?: CurrentDownloadInfo.STATUS_PAUSE
                    task.state.status = status
                    if (status < 0) {
                        failed = true
                    }
                    if (task.state.size > 0L) {
                        entry.total_bytes = task.state.size
                    }
                    entry.downloaded_bytes = task.state.progress
                    pausedStates[entry.key] = task.state.copy()
                    publishStatesLocked()
                    publishListLocked()
                }
            }
        }
        if (!deleted) {
            runCatching {
                writeTextAtomic(
                    File(task.pathInfo.entryDirPath, "entry.json"),
                    MiaoJson.toJson(entry),
                )
            }
        }
        if (deleted) {
            // 删除流程会在任务结束后删除文件并更新列表
        } else if (failed) {
            failure?.printStackTrace()
            completedInfo = null
            notifier.showErrorStatusNotify(task.state.copy())
        } else if (completed) {
            completedInfo?.let { notifier.showCompletedStatusNotify(it) }
        }
        dispatch()
        updateNotification()
    }

    fun cancelDownload(taskId: Long) {
        var changed = false
        synchronized(lock) {
            val task = activeTasks.values.firstOrNull { it.taskId == taskId }
            if (task != null) {
                task.cancelledByUser = true
                task.videoManager?.cancel()
                task.audioManager?.cancel()
                task.job?.cancel()
                changed = true
            } else {
                val queued = queuedTasks.firstOrNull { it.taskId == taskId }
                if (queued != null) {
                    queuedTasks.remove(queued)
                    val paused = queued.state.copy(status = CurrentDownloadInfo.STATUS_PAUSE)
                    pausedStates[paused.id] = paused
                    publishStatesLocked()
                    changed = true
                }
            }
        }
        if (changed) {
            dispatch()
            updateNotification()
        }
    }

    /**
     * 暂停全部任务（包括等待队列）。
     */
    fun pauseAll() {
        scope.launch {
            pauseAllAndWait()
        }
    }

    /**
     * 暂停全部并等待所有活动任务退出，供 Android 前台服务超时等场景调用。
     */
    suspend fun pauseAllAndWait() {
        controlMutex.withLock {
            val tasks: List<ActiveTask>
            synchronized(lock) {
                queuedTasks.clear()
                tasks = activeTasks.values.toList()
                tasks.forEach {
                    it.cancelledByUser = true
                    it.videoManager?.cancel()
                    it.audioManager?.cancel()
                    it.job?.cancel()
                }
                publishStatesLocked()
            }
            tasks.forEach { it.job?.join() }
            synchronized(lock) {
                publishStatesLocked()
            }
            dispatch()
            updateNotification()
        }
    }

    /**
     * 继续全部未完成任务。
     */
    fun resumeAll() {
        scope.launch {
            // 服务可能刚从通知动作/系统重建中启动，先等待磁盘列表加载完成再继续任务
            withTimeoutOrNull(5_000L) {
                isReady.first { it }
            }
            controlMutex.withLock {
                val pending = synchronized(lock) {
                    _downloadList.filter { !it.entry.is_completed }
                }
                for (pathInfo in pending) {
                    synchronized(lock) {
                        val alreadyActive = activeTasks.containsKey(pathInfo.entryDirPath)
                        val alreadyQueued = queuedTasks.any {
                            it.pathInfo.entryDirPath == pathInfo.entryDirPath
                        }
                        if (!alreadyActive && !alreadyQueued) {
                            val taskId = idCounter++
                            val state = makeState(pathInfo, taskId)
                            pausedStates.remove(pathInfo.entry.key)
                            queuedTasks.add(QueuedTask(pathInfo, taskId, state))
                            publishStatesLocked()
                        }
                    }
                    prefetchPlayUrl(pathInfo)
                }
                dispatch()
                updateNotification()
            }
        }
    }

    /**
     * 删除当前任务。
     */
    fun deleteDownload(
        pageDirPath: String,
        entryDirPath: String,
    ) {
        var activeJob: Job? = null
        var key: Long? = null
        synchronized(lock) {
            queuedTasks.removeAll { it.pathInfo.entryDirPath == entryDirPath }
            val task = activeTasks[entryDirPath]
            val existing = _downloadList.find { it.entryDirPath == entryDirPath }
            key = existing?.entry?.key
            if (task != null) {
                task.deleted = true
                task.videoManager?.cancel()
                task.audioManager?.cancel()
                task.job?.cancel()
                activeJob = task.job
                publishStatesLocked()
            } else {
                _downloadList.removeAll { it.entryDirPath == entryDirPath }
                key?.let { pausedStates.remove(it) }
                publishListLocked()
                publishStatesLocked()
            }
        }
        if (activeJob != null) {
            scope.launch {
                activeJob?.join()
                deleteFiles(pageDirPath, entryDirPath)
                synchronized(lock) {
                    _downloadList.removeAll { it.entryDirPath == entryDirPath }
                    key?.let { pausedStates.remove(it) }
                    publishListLocked()
                    publishStatesLocked()
                }
                updateNotification()
                dispatch()
            }
        } else {
            deleteFiles(pageDirPath, entryDirPath)
            updateNotification()
            dispatch()
        }
    }

    private fun deleteFiles(pageDirPath: String, entryDirPath: String) {
        val downloadDir = File(pageDirPath)
        if (downloadDir.exists()) {
            val entryDir = File(entryDirPath)
            if (entryDir.exists()) {
                entryDir.deleteRecursively()
            }
            if (downloadDir.listFiles()?.isEmpty() == true) {
                downloadDir.delete()
            }
        }
    }

    private fun prefetchPlayUrl(pathInfo: BiliDownloadEntryAndPathInfo) {
        val key = pathInfo.entryDirPath
        synchronized(lock) {
            if (playUrlCache.containsKey(key) || playUrlPrefetching.contains(key)) {
                return
            }
            playUrlPrefetching.add(key)
        }
        scope.launch {
            try {
                val mediaFileInfo = BiliPalyUrlHelper.playUrl(pathInfo.entry)
                synchronized(lock) {
                    playUrlCache[key] = mediaFileInfo
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 预取失败不影响正常流程，真正开始下载时会重新请求
            } finally {
                synchronized(lock) {
                    playUrlPrefetching.remove(key)
                }
            }
        }
    }

    private fun takePrefetchedPlayUrl(entryDirPath: String): BiliDownloadMediaFileInfo? {
        synchronized(lock) {
            return playUrlCache.remove(entryDirPath)
        }
    }

    private fun publishListLocked() {
        downloadListFlow.value = snapshotListLocked()
        downloadListVersion.value = downloadListVersion.value + 1
    }

    /**
     * 生成不共享可变 entry 的列表快照。
     *
     * 否则旧快照里的 entry 会随内部状态一起被修改，StateFlow 的 equals 判定认为列表未变化，
     * 完成/失败等状态就不会及时推送到界面（表现为下载完成后仍显示“暂停中”）。
     */
    private fun snapshotListLocked(): List<BiliDownloadEntryAndPathInfo> =
        _downloadList.map { it.copy(entry = it.entry.copy()) }

    private fun publishStatesLocked() {
        val map = LinkedHashMap<Long, CurrentDownloadInfo>()
        for ((key, state) in pausedStates) {
            map[key] = state.copy()
        }
        for (queued in queuedTasks) {
            map[queued.state.id] = queued.state.copy()
        }
        for (task in activeTasks.values) {
            map[task.state.id] = task.state.copy()
        }
        downloadStates.value = map
        curDownload.value = activeTasks.values.lastOrNull()?.state?.copy()
    }

    private fun updateNotification() {
        val states = downloadStates.value.values.toList()
        val active = states.filter { it.status in ACTIVE_STATUSES }
        val hasUnfinished = downloadList.any { !it.entry.is_completed }
        notifier.notifyTasks(active, hasUnfinished)
    }

    private fun getDownloadFileDir(biliEntry: BiliDownloadEntryInfo): File {
        var dirName = ""
        var pageDirName = ""
        val ep = biliEntry.ep
        if (ep != null) {
            dirName = "s_" + biliEntry.season_id!!
            pageDirName = ep.episode_id.toString()
        }
        val page = biliEntry.page_data
        if (page != null) {
            dirName = biliEntry.avid!!.toString()
            pageDirName = "c_" + page.cid
        }
        val downloadDir = File(getDownloadPath(), dirName)
        if (!downloadDir.exists()) {
            downloadDir.mkdirs()
        }
        val pageDir = File(downloadDir, pageDirName)
        if (!pageDir.exists()) {
            pageDir.mkdirs()
        }
        return pageDir
    }

    fun getDownloadPath(): String = downloadPathProvider.downloadPath

    companion object {
        private val ACTIVE_STATUSES = setOf(
            CurrentDownloadInfo.STATUS_WAIT,
            CurrentDownloadInfo.STATUS_GET_DANMAKU,
            CurrentDownloadInfo.STATUS_GET_PLAYURL,
            CurrentDownloadInfo.STATUS_DOWNLOADING,
            CurrentDownloadInfo.STATUS_AUDIO_DOWNLOADING,
        )
    }
}

/**
 * 下载目录提供者。
 *
 * Android：使用应用专属存储下的 `download` 子目录。
 * 桌面端：使用平台数据目录下的 `download` 子目录。
 */
interface DownloadPathProvider {
    val downloadPath: String
}

/**
 * 下载状态通知器抽象，由平台实现（系统通知 / 桌面通知）。
 */
interface DownloadNotifier {
    /**
     * 活动任务集合变化或进度更新。
     *
     * @param active 正在排队/准备/下载的任务（含等待队列）
     * @param hasUnfinished 是否还有未完成的任务（含暂停/失败）
     */
    fun notifyTasks(active: List<CurrentDownloadInfo>, hasUnfinished: Boolean)

    /** 显示下载完成通知。 */
    fun showCompletedStatusNotify(info: CurrentDownloadInfo)

    /** 显示下载出错通知。 */
    fun showErrorStatusNotify(info: CurrentDownloadInfo)

    /** 取消进行中任务的显示。 */
    fun cancel()
}

/**
 * 无操作的通知器，桌面端可作为默认实现，
 * 状态仍可通过 [BaseDownloadService.downloadStates] StateFlow 获取。
 */
object NoopDownloadNotifier : DownloadNotifier {
    override fun notifyTasks(active: List<CurrentDownloadInfo>, hasUnfinished: Boolean) {}
    override fun showCompletedStatusNotify(info: CurrentDownloadInfo) {}
    override fun showErrorStatusNotify(info: CurrentDownloadInfo) {}
    override fun cancel() {}
}

/**
 * 统一下载分P/分集正序比较器：
 * - 视频分P：按 page_data.page 升序，其次按 cid 升序
 * - 番剧分集：按 ep.sort_index 升序（若两者都为 0 或相等），其次 ep.page 升序，
 *   其次 ep.index 自然序（数字/小数优先，非数字自然分段），最后 ep.episode_id 兜底
 */
internal val downloadEntryComparator: Comparator<BiliDownloadEntryAndPathInfo> = Comparator { a, b ->
    compareDownloadEntry(a.entry, b.entry)
}

internal fun compareDownloadEntry(a: BiliDownloadEntryInfo, b: BiliDownloadEntryInfo): Int {
    val pageA = a.page_data
    val pageB = b.page_data
    if (pageA != null && pageB != null) {
        val pageCmp = pageA.page.compareTo(pageB.page)
        if (pageCmp != 0) return pageCmp
        return pageA.cid.compareTo(pageB.cid)
    }

    val epA = a.ep
    val epB = b.ep
    if (epA != null && epB != null) {
        val sortIdxA = epA.sort_index
        val sortIdxB = epB.sort_index
        if (sortIdxA > 0 && sortIdxB > 0 && sortIdxA != sortIdxB) {
            return sortIdxA.compareTo(sortIdxB)
        }
        val epPageA = epA.page
        val epPageB = epB.page
        if (epPageA > 0 && epPageB > 0 && epPageA != epPageB) {
            return epPageA.compareTo(epPageB)
        }
        val indexCmp = compareNaturalIndex(epA.index, epB.index)
        if (indexCmp != 0) return indexCmp
        return epA.episode_id.compareTo(epB.episode_id)
    }

    return 0
}

/**
 * 自然序比较番剧集号（如 "1" < "2" < "10" < "12.5" < "PV" < "SP1" < "SP2"）。
 */
internal fun compareNaturalIndex(a: String, b: String): Int {
    val sa = a.trim()
    val sb = b.trim()
    if (sa == sb) return 0

    val numA = sa.toDoubleOrNull()
    val numB = sb.toDoubleOrNull()
    if (numA != null && numB != null) {
        return numA.compareTo(numB)
    }
    if (numA != null) return -1
    if (numB != null) return 1

    var i = 0
    var j = 0
    while (i < sa.length && j < sb.length) {
        val ca = sa[i]
        val cb = sb[j]
        if (ca.isDigit() && cb.isDigit()) {
            var iEnd = i
            while (iEnd < sa.length && sa[iEnd].isDigit()) iEnd++
            var jEnd = j
            while (jEnd < sb.length && sb[jEnd].isDigit()) jEnd++
            val partA = sa.substring(i, iEnd).trimStart('0')
            val partB = sb.substring(j, jEnd).trimStart('0')
            if (partA.length != partB.length) {
                return partA.length.compareTo(partB.length)
            }
            val numStrCmp = partA.compareTo(partB)
            if (numStrCmp != 0) return numStrCmp
            i = iEnd
            j = jEnd
        } else {
            val charCmp = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (charCmp != 0) return charCmp
            i++
            j++
        }
    }
    return sa.length.compareTo(sb.length)
}
