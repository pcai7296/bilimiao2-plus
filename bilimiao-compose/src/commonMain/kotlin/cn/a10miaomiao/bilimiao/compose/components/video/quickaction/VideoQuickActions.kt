package cn.a10miaomiao.bilimiao.compose.components.video.quickaction

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.graphics.vector.ImageVector
import bilibili.app.archive.v1.Arc
import bilibili.app.archive.v1.Page
import bilibili.app.view.v1.ViewGRPC
import bilibili.app.view.v1.ViewReply
import bilibili.app.view.v1.ViewReq
import cn.a10miaomiao.bilimiao.compose.common.download.DownloadManager
import cn.a10miaomiao.bilimiao.compose.pages.video.components.VideoAddFavoriteDialog
import cn.a10miaomiao.bilimiao.compose.pages.video.components.VideoAddFavoriteDialogState
import cn.a10miaomiao.bilimiao.compose.pages.video.components.VideoDownloadDialog
import cn.a10miaomiao.bilimiao.compose.pages.video.components.VideoDownloadDialogState
import com.a10miaomiao.bilimiao.comm.entity.MessageInfo
import com.a10miaomiao.bilimiao.comm.network.BiliApiService
import com.a10miaomiao.bilimiao.comm.network.BiliGRPCHttp
import com.a10miaomiao.bilimiao.comm.network.MiaoHttp.Companion.json
import com.a10miaomiao.bilimiao.comm.store.UserLibraryStore
import com.a10miaomiao.bilimiao.comm.store.UserStore
import com.a10miaomiao.bilimiao.comm.toast.GlobalToaster
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.kodein.di.compose.rememberInstance

/**
 * 视频流长按轮盘里的快捷动作。
 *
 * 每个动作都复用视频详情页的同一套实现/弹层：
 * - 下载：调用 [VideoDownloadDialogState.show]，单P直接使用默认画质下载，多P弹出分P/画质选择；
 * - 收藏：弹出详情页同款收藏夹选择弹层；
 * - 加入稍后再看：调用详情页「添加至稍后再看」同一个接口，并同步本地稍后再看列表。
 */
enum class VideoQuickAction(val label: String) {
    DOWNLOAD("下载"),
    FAVORITE("收藏"),
    WATCH_LATER("加入稍后再看"),
}

val VideoQuickAction.icon: ImageVector
    get() = when (this) {
        VideoQuickAction.DOWNLOAD -> Icons.Filled.Download
        VideoQuickAction.FAVORITE -> Icons.Filled.Star
        VideoQuickAction.WATCH_LATER -> Icons.Filled.Schedule
    }

/**
 * 轮盘动作作用的目标视频。
 *
 * @param aid 已知的 avid（推荐/热门卡片的 args 中带有），未知时通过 [id] 请求详情解析
 * @param id 视频的 BV 号 / av 号 / aid 字符串
 * @param title 视频标题（用于稍后再看本地列表与收藏/下载失败提示）
 * @param cover 封面（用于稍后再看本地列表）
 */
data class VideoQuickTarget(
    val aid: Long? = null,
    val id: String = "",
    val title: String = "",
    val cover: String = "",
)

@Stable
class VideoQuickActionState(
    private val scope: CoroutineScope,
    private val downloadManager: DownloadManager,
    private val userStore: UserStore,
    private val userLibraryStore: UserLibraryStore,
) {
    val downloadDialogState = VideoDownloadDialogState(scope)
    val favoriteDialogState = VideoAddFavoriteDialogState(scope, onChanged = {})

    fun perform(action: VideoQuickAction, target: VideoQuickTarget) {
        when (action) {
            VideoQuickAction.DOWNLOAD -> requestDownload(target)
            VideoQuickAction.FAVORITE -> requestFavorite(target)
            VideoQuickAction.WATCH_LATER -> requestWatchLater(target)
        }
    }

    private fun requestDownload(target: VideoQuickTarget) {
        scope.launch {
            val detail = withContext(Dispatchers.IO) { resolveDetail(target) }
            if (detail == null) {
                withContext(Dispatchers.Main) {
                    GlobalToaster.show("获取视频信息失败，请稍后重试")
                }
                return@launch
            }
            val arc = detail.arcData()
            val pages = detail.pageList()
            if (arc == null || pages.isEmpty()) {
                withContext(Dispatchers.Main) {
                    GlobalToaster.show("获取视频分P信息失败，请稍后重试")
                }
                return@launch
            }
            val bvid = detail.videoBvid().ifBlank { target.id }
            withContext(Dispatchers.Main) {
                // 与详情页「下载」按钮完全一致：单P直接按默认画质创建下载，多P弹出选择弹层
                downloadDialogState.show(
                    manager = downloadManager,
                    bvid = bvid,
                    videoArc = arc,
                    videoPages = pages,
                )
            }
        }
    }

    private fun requestFavorite(target: VideoQuickTarget) {
        if (!userStore.isLogin()) {
            GlobalToaster.show("请先登录")
            return
        }
        val aid = target.aid?.takeIf { it > 0L }
        if (aid != null) {
            favoriteDialogState.show(aid.toString())
            return
        }
        scope.launch {
            val detail = withContext(Dispatchers.IO) { resolveDetail(target) }
            val arc = detail?.arcData()
            if (arc == null) {
                withContext(Dispatchers.Main) {
                    GlobalToaster.show("获取视频信息失败，请稍后重试")
                }
                return@launch
            }
            withContext(Dispatchers.Main) {
                favoriteDialogState.show(arc.aid.toString())
            }
        }
    }

    private fun requestWatchLater(target: VideoQuickTarget) {
        if (!userStore.isLogin()) {
            GlobalToaster.show("请先登录")
            return
        }
        scope.launch {
            try {
                val aid = target.aid?.takeIf { it > 0L }
                    ?: withContext(Dispatchers.IO) { resolveDetail(target) }
                        ?.arcData()?.aid
                if (aid == null) {
                    withContext(Dispatchers.Main) {
                        GlobalToaster.show("获取视频信息失败，请稍后重试")
                    }
                    return@launch
                }
                val res = withContext(Dispatchers.IO) {
                    BiliApiService.userApi
                        .videoToviewAdd(aid.toString())
                        .awaitCall()
                        .json<MessageInfo>()
                }
                withContext(Dispatchers.Main) {
                    if (res.code == 0) {
                        GlobalToaster.show("已加入稍后再看")
                        userLibraryStore.appendWatchLater(
                            UserLibraryStore.WatchLaterInfo(
                                aid = aid,
                                title = target.title,
                                cover = target.cover,
                            )
                        )
                    } else {
                        GlobalToaster.show(res.message)
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                withContext(Dispatchers.Main) {
                    GlobalToaster.show("加入稍后再看失败，请稍后重试")
                }
            }
        }
    }

    private suspend fun resolveDetail(target: VideoQuickTarget): ViewReply? {
        val req = buildViewReq(target) ?: return null
        return try {
            BiliGRPCHttp.request {
                ViewGRPC.view(req)
            }.awaitCall()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    private fun buildViewReq(target: VideoQuickTarget): ViewReq? {
        val id = target.id.trim()
        if (id.startsWith("BV", ignoreCase = true)) {
            return ViewReq(bvid = id)
        }
        if (id.startsWith("av", ignoreCase = true)) {
            id.drop(2).toLongOrNull()?.let { return ViewReq(aid = it) }
        }
        id.toLongOrNull()?.let { return ViewReq(aid = it) }
        val aid = target.aid?.takeIf { it > 0L }
        if (aid != null) {
            return ViewReq(aid = aid)
        }
        return null
    }
}

// 详情页 ViewReply 的访问辅助（与 VideoDetailViewModel 中的实现保持一致）
private fun ViewReply.arcData(): Arc? = arc ?: activitySeason?.arc

private fun ViewReply.pageList(): List<Page> =
    (activitySeason?.pages ?: pages).mapNotNull { it.page }

private fun ViewReply.videoBvid(): String = activitySeason?.bvid ?: bvid

@Composable
fun rememberVideoQuickActionState(): VideoQuickActionState {
    val downloadManager: DownloadManager by rememberInstance()
    val userStore: UserStore by rememberInstance()
    val userLibraryStore: UserLibraryStore by rememberInstance()
    val scope = rememberCoroutineScope()
    return remember(downloadManager, userStore, userLibraryStore, scope) {
        VideoQuickActionState(
            scope = scope,
            downloadManager = downloadManager,
            userStore = userStore,
            userLibraryStore = userLibraryStore,
        )
    }
}

/**
 * 轮盘动作触发的弹层宿主（下载分P/画质选择、收藏夹选择），放在视频流页面根部即可。
 */
@Composable
fun VideoQuickActionsHost(state: VideoQuickActionState) {
    VideoDownloadDialog(state = state.downloadDialogState)
    VideoAddFavoriteDialog(state = state.favoriteDialogState)
}
