package cn.a10miaomiao.bilimiao.compose.common.download

import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.CurrentDownloadInfo
import kotlinx.coroutines.flow.StateFlow

interface DownloadManager {
    val downloadList: List<BiliDownloadEntryAndPathInfo>
    val downloadListFlow: StateFlow<List<BiliDownloadEntryAndPathInfo>>
    val downloadStates: StateFlow<Map<Long, CurrentDownloadInfo>>
    val isReady: StateFlow<Boolean>

    fun getDownloadPath(): String
    fun refresh()
    fun createDownload(biliEntry: BiliDownloadEntryInfo)
    fun startDownload(entryDirPath: String)
    fun cancelDownload(taskId: Long)
    fun pauseAll()
    fun resumeAll()
    fun deleteDownload(pageDirPath: String, entryDirPath: String)
}
