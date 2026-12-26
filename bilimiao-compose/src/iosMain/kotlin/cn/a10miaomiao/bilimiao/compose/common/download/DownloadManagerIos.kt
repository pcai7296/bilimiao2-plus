package cn.a10miaomiao.bilimiao.compose.common.download

import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.CurrentDownloadInfo
import com.a10miaomiao.bilimiao.comm.platform.PlatformProviders
import com.a10miaomiao.bilimiao.comm.toast.GlobalToaster
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class DownloadManagerIos : DownloadManager {
    private val _downloadList = MutableStateFlow(emptyList<BiliDownloadEntryAndPathInfo>())
    private val _downloadStates = MutableStateFlow<Map<Long, CurrentDownloadInfo>>(emptyMap())
    private val _isReady = MutableStateFlow(false)

    override val downloadList: List<BiliDownloadEntryAndPathInfo>
        get() = _downloadList.value

    override val downloadListFlow: StateFlow<List<BiliDownloadEntryAndPathInfo>>
        get() = _downloadList

    override val downloadStates: StateFlow<Map<Long, CurrentDownloadInfo>>
        get() = _downloadStates

    override val isReady: StateFlow<Boolean>
        get() = _isReady

    override fun getDownloadPath(): String = "${PlatformProviders.context.filesDirPath}/download"

    override fun refresh() {}

    override fun createDownload(biliEntry: BiliDownloadEntryInfo) {
        GlobalToaster.show("iOS 端离线下载功能开发中")
    }

    override fun startDownload(entryDirPath: String) {}

    override fun cancelDownload(taskId: Long) {}

    override fun pauseAll() {}

    override fun resumeAll() {}

    override fun deleteDownload(pageDirPath: String, entryDirPath: String) {}
}
