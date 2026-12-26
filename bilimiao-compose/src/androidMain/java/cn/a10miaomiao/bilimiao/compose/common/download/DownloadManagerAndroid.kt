package cn.a10miaomiao.bilimiao.compose.common.download

import android.content.Context
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.CurrentDownloadInfo
import cn.a10miaomiao.bilimiao.download.DownloadService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class DownloadManagerAndroid private constructor(
    context: Context,
) : DownloadManager {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opMutex = Mutex()

    private val _downloadListFlow = MutableStateFlow(emptyList<BiliDownloadEntryAndPathInfo>())
    private val _downloadStates = MutableStateFlow<Map<Long, CurrentDownloadInfo>>(emptyMap())
    private val _isReady = MutableStateFlow(false)

    init {
        // 确保服务已启动
        DownloadService.startService(appContext)
        // 服务可能被系统回收后重建，这里持续跟踪当前实例并重新绑定状态流
        scope.launch {
            var bound: DownloadService? = null
            var bridgeJobs: List<Job> = emptyList()
            while (isActive) {
                val svc = DownloadService.instance
                if (svc !== bound) {
                    bridgeJobs.forEach { it.cancel() }
                    bound = svc
                    if (svc == null) {
                        _isReady.value = false
                    } else {
                        bridgeJobs = listOf(
                            launch {
                                svc.isReady.collect { ready ->
                                    if (ready) {
                                        _downloadListFlow.value =
                                            svc.downloadListFlow.value.map { it.toCommon() }
                                        _downloadStates.value =
                                            svc.downloadStates.value.mapValues { it.value.toCommon() }
                                    }
                                    _isReady.value = ready
                                }
                            },
                            launch {
                                svc.downloadListFlow.collect { list ->
                                    if (svc.isReady.value) {
                                        _downloadListFlow.value = list.map { it.toCommon() }
                                    }
                                }
                            },
                            launch {
                                svc.downloadStates.collect { states ->
                                    if (svc.isReady.value) {
                                        _downloadStates.value =
                                            states.mapValues { it.value.toCommon() }
                                    }
                                }
                            },
                        )
                    }
                }
                delay(300)
            }
        }
    }

    override val downloadList: List<BiliDownloadEntryAndPathInfo>
        get() = _downloadListFlow.value

    override val downloadListFlow: StateFlow<List<BiliDownloadEntryAndPathInfo>>
        get() = _downloadListFlow

    override val downloadStates: StateFlow<Map<Long, CurrentDownloadInfo>>
        get() = _downloadStates

    override val isReady: StateFlow<Boolean>
        get() = _isReady

    override fun getDownloadPath(): String = DownloadService.instance?.getDownloadPath() ?: ""

    override fun refresh() {
        scope.launch {
            if (DownloadService.instance == null) {
                DownloadService.startService(appContext)
            }
        }
    }

    override fun createDownload(biliEntry: BiliDownloadEntryInfo) {
        runWithService { it.createDownload(biliEntry.toOriginal()) }
    }

    override fun startDownload(entryDirPath: String) {
        runWithService { it.startDownload(entryDirPath) }
    }

    override fun cancelDownload(taskId: Long) {
        runWithService { it.cancelDownload(taskId) }
    }

    override fun pauseAll() {
        runWithService { it.pauseAll() }
    }

    override fun resumeAll() {
        runWithService { it.resumeAll() }
    }

    override fun deleteDownload(pageDirPath: String, entryDirPath: String) {
        runWithService { it.deleteDownload(pageDirPath, entryDirPath) }
    }

    private fun runWithService(action: (DownloadService) -> Unit) {
        scope.launch {
            opMutex.withLock {
                val svc = awaitService() ?: return@withLock
                action(svc)
            }
        }
    }

    private suspend fun awaitService(): DownloadService? {
        val svc = DownloadService.instance ?: run {
            DownloadService.startService(appContext)
            withTimeoutOrNull(10_000) {
                while (isActive) {
                    DownloadService.instance?.let { return@withTimeoutOrNull it }
                    delay(50)
                }
                null
            }
        } ?: return null
        withTimeoutOrNull(5_000) {
            svc.isReady.first { it }
        }
        return svc
    }

    companion object {
        @Volatile
        private var shared: DownloadManagerAndroid? = null

        /**
         * 进程内共用同一个下载管理器。
         *
         * 下载状态需要跨 Activity 重建保持，同时避免每次重建都新起一条服务绑定/轮询协程。
         */
        fun get(context: Context): DownloadManagerAndroid {
            return shared ?: synchronized(this) {
                shared ?: DownloadManagerAndroid(context.applicationContext).also { shared = it }
            }
        }
    }
}

// ---- bilimiao-download 类型 → common 类型 ----

private fun cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryAndPathInfo.toCommon()
    = BiliDownloadEntryAndPathInfo(pageDirPath, entryDirPath, entry.toCommon())

private fun cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.toCommon()
    = BiliDownloadEntryInfo(
        media_type, has_dash_audio, is_completed, total_bytes, downloaded_bytes,
        title, type_tag, cover, video_quality, prefered_video_quality,
        quality_pithy_description, guessed_total_bytes, total_time_milli,
        danmaku_count, time_update_stamp, time_create_stamp, can_play_in_advance,
        interrupt_transform_temp_file, avid, spid, bvid, owner_id,
        page_data?.toCommon(), season_id, source?.toCommon(), ep?.toCommon(),
    )

private fun cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.PageInfo.toCommon()
    = BiliDownloadEntryInfo.PageInfo(cid, page, from, part, vid, has_alias, tid, width, height, rotate, download_title, download_subtitle)

private fun cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.SourceInfo.toCommon()
    = BiliDownloadEntryInfo.SourceInfo(av_id, cid)

private fun cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.EpInfo.toCommon()
    = BiliDownloadEntryInfo.EpInfo(av_id, page, danmaku, cover, episode_id, index, index_title, from, season_type, width, height, rotate, link, bvid, sort_index)

private fun cn.a10miaomiao.bilimiao.download.entry.CurrentDownloadInfo.toCommon()
    = CurrentDownloadInfo(taskId, parentDirPath, parentId, id, name, url, length, size, progress, status, header)

// ---- common 类型 → bilimiao-download 类型 ----

private fun BiliDownloadEntryInfo.toOriginal()
    = cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo(
        media_type, has_dash_audio, is_completed, total_bytes, downloaded_bytes,
        title, type_tag, cover, video_quality, prefered_video_quality,
        quality_pithy_description, guessed_total_bytes, total_time_milli,
        danmaku_count, time_update_stamp, time_create_stamp, can_play_in_advance,
        interrupt_transform_temp_file, avid, spid, bvid, owner_id,
        page_data?.let { cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.PageInfo(it.cid, it.page, it.from, it.part, it.vid, it.has_alias, it.tid, it.width, it.height, it.rotate, it.download_title, it.download_subtitle) },
        season_id,
        source?.let { cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.SourceInfo(it.av_id, it.cid) },
        ep?.let { cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo.EpInfo(it.av_id, it.page, it.danmaku, it.cover, it.episode_id, it.index, it.index_title, it.from, it.season_type, it.width, it.height, it.rotate, it.link, it.bvid, it.sort_index) },
    )
