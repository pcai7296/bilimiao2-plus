package cn.a10miaomiao.bilimiao.compose.pages.download

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.a10miaomiao.bilimiao.compose.base.ComposePage
import cn.a10miaomiao.bilimiao.compose.common.diViewModel
import cn.a10miaomiao.bilimiao.compose.common.download.DownloadManager
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchProgress
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchProgressStore
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchStatus
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.CurrentDownloadInfo
import cn.a10miaomiao.bilimiao.compose.common.localContentInsets
import cn.a10miaomiao.bilimiao.compose.common.mypage.PageConfig
import cn.a10miaomiao.bilimiao.compose.common.mypage.PageListener
import cn.a10miaomiao.bilimiao.compose.common.navigation.PageNavigation
import cn.a10miaomiao.bilimiao.compose.pages.bangumi.BangumiDetailPage
import cn.a10miaomiao.bilimiao.compose.pages.download.components.DownloadListItem
import cn.a10miaomiao.bilimiao.compose.pages.video.VideoDetailPage
import com.a10miaomiao.bilimiao.comm.mypage.myMenu
import com.a10miaomiao.bilimiao.comm.toast.GlobalToaster
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance

/**
 * 按 (类型, id) 聚合下载条目为合集卡片。
 *
 * 先聚合全部条目再排序，避免同一合集的分P在下载列表中不相邻时被拆成多张卡片。
 * 离线列表与离线统计页共用这一份聚合逻辑，保证数量、时长口径一致。
 */
internal fun buildDownloadGroups(
    list: List<BiliDownloadEntryAndPathInfo>,
): List<DownloadInfo> {
    val groupMap = LinkedHashMap<Pair<DownloadType, Long>, MutableList<BiliDownloadEntryAndPathInfo>>()
    list.forEach { entryInfo ->
        val item = entryInfo.toDownloadItemInfo()
        val key = item.type to item.id
        groupMap.getOrPut(key) { mutableListOf() }.add(entryInfo)
    }

    return groupMap.values.mapNotNull { entries ->
        if (entries.isEmpty()) return@mapNotNull null
        val firstEntry = entries[0]
        val items = entries
            .map { it.toDownloadItemInfo() }
            .sortedWith(downloadItemComparator)
            .toMutableList()
        val firstItem = items[0]
        val totalBytes = items.sumOf { it.total_bytes }
        val downloadedBytes = items.sumOf { it.downloaded_bytes }
        val isCompleted = items.all { it.is_completed }
        val latestUpdate = items.maxOfOrNull { it.time_update_stamp } ?: 0L
        DownloadInfo(
            dir_path = firstEntry.pageDirPath,
            media_type = firstEntry.entry.media_type,
            has_dash_audio = firstEntry.entry.has_dash_audio,
            is_completed = isCompleted,
            total_bytes = totalBytes,
            downloaded_bytes = downloadedBytes,
            title = firstEntry.entry.title,
            cover = firstEntry.entry.cover,
            cid = firstItem.cid,
            id = firstItem.id,
            type = firstItem.type,
            items = items,
            time_update_stamp = latestUpdate,
            bvid = firstEntry.entry.bvid,
        )
    }.sortedByDescending { it.time_update_stamp }
}

@Serializable
class DownloadListPage : ComposePage {

    @Composable
    override fun Content() {
        val viewModel: DownloadListPageViewModel = diViewModel { DownloadListPageViewModel(it) }
        val platformContext = cn.a10miaomiao.bilimiao.compose.platform.LocalPlatformContext.current
        LaunchedEffect(Unit) {
            viewModel.openUrl = { platformContext.openUrl(it) }
            viewModel.copyToClipboard = { platformContext.copyToClipboard(it) }
        }
        DownloadListPageContent(viewModel)
    }

}

internal class DownloadListPageViewModel(
    override val di: DI,
) : ViewModel(), DIAware {

    private val downloadManager by instance<DownloadManager>()
    private val pageNavigation by instance<PageNavigation>()

    var openUrl: (String) -> Unit = {}
    var copyToClipboard: (String) -> Unit = {}

    val downloadList: StateFlow<List<BiliDownloadEntryAndPathInfo>>
        get() = downloadManager.downloadListFlow
    val downloadStates: StateFlow<Map<Long, CurrentDownloadInfo>>
        get() = downloadManager.downloadStates
    val offlineProgress: StateFlow<Map<String, OfflineWatchProgress>>
        get() = OfflineWatchProgressStore.progress
    val isReady: StateFlow<Boolean>
        get() = downloadManager.isReady
    private val _status = MutableStateFlow(0)
    val status: StateFlow<Int> = _status
    var downloadPath = ""

    init {
        downloadManager.refresh()
        viewModelScope.launch {
            downloadManager.isReady.collect { ready ->
                if (ready) {
                    downloadPath = downloadManager.getDownloadPath()
                }
            }
        }
    }

    /**
     * 先按 (type, id) 完整聚合全部合集并排序（避免不相邻分P拆成多张卡片），
     * 再按状态筛选，保证总数、下载中数、已完成数口径一致。
     */
    fun groupDownloadList(
        list: List<BiliDownloadEntryAndPathInfo>,
    ): List<DownloadInfo> = buildDownloadGroups(list)

    fun filterGroupedList(
        grouped: List<DownloadInfo>,
        status: Int,
        progress: Map<String, OfflineWatchProgress>,
    ): List<DownloadInfo> = when (status) {
        1 -> grouped.filter { !it.is_completed }
        2 -> grouped.filter {
            it.is_completed && it.watchInfo(progress).status == OfflineWatchStatus.UNWATCHED
        }
        3 -> grouped.filter {
            it.is_completed && it.watchInfo(progress).status == OfflineWatchStatus.WATCHING
        }
        4 -> grouped.filter {
            it.is_completed && it.watchInfo(progress).status == OfflineWatchStatus.FINISHED
        }
        else -> grouped
    }

    fun toDetailPage(item: DownloadInfo) {
        pageNavigation.navigate(
            DownloadDetailPage(
                path = item.dir_path
            )
        )
    }

    fun openOriginPage(item: DownloadInfo) {
        when (item.type) {
            DownloadType.BANGUMI -> {
                pageNavigation.navigate(BangumiDetailPage(id = item.id.toString()))
            }
            DownloadType.VIDEO -> {
                val targetId = item.bvid?.takeIf { it.isNotBlank() } ?: item.id.toString()
                pageNavigation.navigate(VideoDetailPage(id = targetId))
            }
        }
    }

    fun deleteGroup(info: DownloadInfo) {
        OfflineWatchProgressStore.remove(info.items.map { it.dir_path })
        info.items.forEach { item ->
            downloadManager.deleteDownload(info.dir_path, item.dir_path)
        }
        GlobalToaster.show("已删除：${info.title}")
    }

    fun openStatisticsPage() {
        pageNavigation.navigate(DownloadStatisticsPage())
    }

    fun pauseAll() {
        downloadManager.pauseAll()
    }

    fun resumeAll() {
        downloadManager.resumeAll()
    }

    fun setStatus(value: Int) {
        _status.value = value
    }

    fun openBiliDownOutGithubWebsite() {
        openUrl("https://github.com/10miaomiao/bili-down-out")
    }

    fun copyDownloadPathToClipboard() {
        copyToClipboard(downloadPath)
        GlobalToaster.show("已复制路径到剪切板")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DownloadListPageContent(
    viewModel: DownloadListPageViewModel
) {
    val pageConfigId = PageConfig(
        title = "下载列表",
        menu = remember {
            myMenu {
                myItem {
                    key = 0
                    iconVector = Icons.Default.Lightbulb
                    title = "提示"
                }
                myItem {
                    key = 1
                    iconVector = Icons.Default.BarChart
                    title = "统计"
                }
            }
        }
    )
    val windowInsets = localContentInsets()

    val status by viewModel.status.collectAsState()
    val downloadList by viewModel.downloadList.collectAsState()
    val downloadStates by viewModel.downloadStates.collectAsState()
    val offlineProgress by viewModel.offlineProgress.collectAsState()
    val groupedList = remember(downloadList) {
        viewModel.groupDownloadList(downloadList)
    }
    val list = remember(groupedList, status, offlineProgress) {
        viewModel.filterGroupedList(groupedList, status, offlineProgress)
    }
    val downloadingCount = remember(groupedList) { groupedList.count { !it.is_completed } }
    val unwatchedCount = remember(groupedList, offlineProgress) {
        groupedList.count {
            it.is_completed && it.watchInfo(offlineProgress).status == OfflineWatchStatus.UNWATCHED
        }
    }
    val watchingCount = remember(groupedList, offlineProgress) {
        groupedList.count {
            it.is_completed && it.watchInfo(offlineProgress).status == OfflineWatchStatus.WATCHING
        }
    }
    val finishedCount = remember(groupedList, offlineProgress) {
        groupedList.count {
            it.is_completed && it.watchInfo(offlineProgress).status == OfflineWatchStatus.FINISHED
        }
    }
    val totalSizeText = remember(groupedList) {
        formatFileSize(groupedList.sumOf { it.total_bytes })
    }
    val hasUnfinished = remember(groupedList) { groupedList.any { !it.is_completed } }
    val activeTaskCount = remember(downloadStates) {
        downloadStates.values.count {
            it.status == CurrentDownloadInfo.STATUS_WAIT || it.status in 100 until 200
        }
    }

    var showHelpDialog by remember { mutableStateOf(false) }
    var pendingDeleteGroup by remember { mutableStateOf<DownloadInfo?>(null) }

    PageListener(
        pageConfigId,
        onMenuItemClick = { menuItem ->
            when (menuItem.key) {
                0 -> showHelpDialog = true
                1 -> viewModel.openStatisticsPage()
            }
        }
    )

    if (showHelpDialog) {
        val downloadPath = viewModel.downloadPath
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = { Text(text = "下载路径") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(text = "视频下载文件夹为：$downloadPath")
                    Text(text = "目录结构与B站官方客户端保持一致，可与B站官方客户端相互复制缓存文件")
                    Text(text = "如需导出视频文件可使用 BiliDownOut 导出")
                }
            },
            confirmButton = {
                Row {
                    TextButton(
                        onClick = {
                            viewModel.openBiliDownOutGithubWebsite()
                            showHelpDialog = false
                        },
                    ) {
                        Text("下载BiliDownOut")
                    }
                    TextButton(
                        onClick = {
                            viewModel.copyDownloadPathToClipboard()
                            showHelpDialog = false
                        },
                    ) {
                        Text("复制路径")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showHelpDialog = false },
                ) {
                    Text("取消")
                }
            }
        )
    }

    pendingDeleteGroup?.let { group ->
        AlertDialog(
            onDismissRequest = { pendingDeleteGroup = null },
            title = { Text(text = "删除合集") },
            text = {
                Text(text = "确定要删除「${group.title}」的全部 ${group.items.size} 个本地缓存吗？此操作无法撤销。")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteGroup(group)
                        pendingDeleteGroup = null
                    }
                ) {
                    Text(
                        text = "删除",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteGroup = null }) {
                    Text("取消")
                }
            }
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = windowInsets.leftDp.dp, end = windowInsets.rightDp.dp)
    ) {
        item(key = "top_inset") {
            Spacer(modifier = Modifier.height(windowInsets.topDp.dp))
        }
        item(key = "filter_bar") {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = status == 0,
                        onClick = { viewModel.setStatus(0) },
                        label = { Text(text = "全部 (${groupedList.size})") }
                    )
                    FilterChip(
                        selected = status == 1,
                        onClick = { viewModel.setStatus(1) },
                        label = { Text(text = "下载中 ($downloadingCount)") }
                    )
                    FilterChip(
                        selected = status == 2,
                        onClick = { viewModel.setStatus(2) },
                        label = { Text(text = "未观看 ($unwatchedCount)") }
                    )
                    FilterChip(
                        selected = status == 3,
                        onClick = { viewModel.setStatus(3) },
                        label = { Text(text = "正在看 ($watchingCount)") }
                    )
                    FilterChip(
                        selected = status == 4,
                        onClick = { viewModel.setStatus(4) },
                        label = { Text(text = "看完 ($finishedCount)") }
                    )
                }
                if (totalSizeText.isNotBlank()) {
                    Text(
                        text = totalSizeText,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    )
                }
            }
        }
        if (hasUnfinished || activeTaskCount > 0) {
            item(key = "download_actions") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = viewModel::pauseAll,
                        enabled = activeTaskCount > 0,
                    ) {
                        Text("暂停全部")
                    }
                    TextButton(
                        onClick = viewModel::resumeAll,
                        enabled = hasUnfinished,
                    ) {
                        Text("继续全部")
                    }
                    if (activeTaskCount > 0) {
                        Spacer(modifier = Modifier.weight(1f))
                        Text(
                            text = "$activeTaskCount 个任务下载中",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
        if (list.isEmpty()) {
            item(key = "empty_state") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 80.dp, horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Download,
                            contentDescription = null,
                            modifier = Modifier.size(48.dp),
                            tint = MaterialTheme.colorScheme.outline.copy(alpha = 0.6f),
                        )
                        Text(
                            text = when (status) {
                                1 -> "没有正在下载的任务"
                                2 -> "没有未观看的离线视频"
                                3 -> "没有正在看的离线视频"
                                4 -> "没有看完的离线视频"
                                else -> "暂无下载任务"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        } else {
            items(
                items = list,
                key = { "${it.type.name}_${it.id}_${it.dir_path}" },
            ) { item ->
                val groupState = downloadStates.values
                    .filter { it.parentId == item.id.toString() && it.status != CurrentDownloadInfo.STATUS_COMPLETED }
                    .sortedByDescending { it.status in 100 until 200 }
                    .firstOrNull()
                DownloadListItem(
                    curDownload = groupState,
                    item = item,
                    watchInfo = if (item.is_completed) {
                        item.watchInfo(offlineProgress)
                    } else {
                        null
                    },
                    onClick = {
                        viewModel.toDetailPage(item)
                    },
                    onOpenOriginClick = {
                        viewModel.openOriginPage(item)
                    },
                    onDeleteClick = {
                        pendingDeleteGroup = item
                    },
                )
            }
        }
        item(key = "bottom_inset") {
            Spacer(modifier = Modifier.height(windowInsets.bottom))
        }
    }
}
