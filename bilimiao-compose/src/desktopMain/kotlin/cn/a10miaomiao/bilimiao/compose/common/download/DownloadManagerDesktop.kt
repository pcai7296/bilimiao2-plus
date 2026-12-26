package cn.a10miaomiao.bilimiao.compose.common.download

import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.CurrentDownloadInfo
import cn.a10miaomiao.bilimiao.download.DownloadServiceDesktop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * 桌面端下载管理实现：桥接到 [DownloadServiceDesktop]。
 */
class DownloadManagerDesktop : DownloadManager {

    private val service: DownloadServiceDesktop get() = DownloadServiceDesktop.instance

    private val _downloadListFlow = MutableStateFlow(emptyList<BiliDownloadEntryAndPathInfo>())
    private val _downloadStates = MutableStateFlow<Map<Long, CurrentDownloadInfo>>(emptyMap())
    private val _isReady = MutableStateFlow(false)

    init {
        val svc = DownloadServiceDesktop.instance
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch {
            svc.isReady.collect { ready ->
                if (ready) {
                    _downloadListFlow.value = svc.downloadListFlow.value.map { it.toCommon() }
                    _downloadStates.value = svc.downloadStates.value.mapValues { it.value.toCommon() }
                }
                _isReady.value = ready
            }
        }
        scope.launch {
            svc.downloadListFlow.collect { list ->
                if (svc.isReady.value) {
                    _downloadListFlow.value = list.map { it.toCommon() }
                }
            }
        }
        scope.launch {
            svc.downloadStates.collect { states ->
                if (svc.isReady.value) {
                    _downloadStates.value = states.mapValues { it.value.toCommon() }
                }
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

    override fun getDownloadPath(): String = service.getDownloadPath()

    override fun refresh() {
        // 桌面端服务常驻当前进程，无需刷新
    }

    override fun createDownload(biliEntry: BiliDownloadEntryInfo) {
        service.createDownload(biliEntry.toOriginal())
    }

    override fun startDownload(entryDirPath: String) {
        service.startDownload(entryDirPath)
    }

    override fun cancelDownload(taskId: Long) {
        service.cancelDownload(taskId)
    }

    override fun pauseAll() {
        service.pauseAll()
    }

    override fun resumeAll() {
        service.resumeAll()
    }

    override fun deleteDownload(pageDirPath: String, entryDirPath: String) {
        service.deleteDownload(pageDirPath, entryDirPath)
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
