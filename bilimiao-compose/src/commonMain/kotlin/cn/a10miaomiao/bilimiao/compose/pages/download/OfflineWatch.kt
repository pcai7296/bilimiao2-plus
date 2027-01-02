package cn.a10miaomiao.bilimiao.compose.pages.download

import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchProgress
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchStatus

/**
 * 合集维度的离线观看情况。
 *
 * 状态由合集内所有离线视频聚合得出（90% 完播阈值按单个视频判断）：
 * - 合集内全部视频都看完 → 看完；
 * - 有任意观看进度 → 正在看；
 * - 否则 → 未观看（下载完成的初始状态）。
 */
data class OfflineWatchInfo(
    val status: OfflineWatchStatus = OfflineWatchStatus.UNWATCHED,
    val watchedMs: Long = 0L,
    val totalMs: Long = 0L,
) {
    val progress: Float
        get() = when {
            totalMs > 0L -> (watchedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
            status == OfflineWatchStatus.FINISHED -> 1f
            else -> 0f
        }
}

fun DownloadInfo.watchInfo(
    progressMap: Map<String, OfflineWatchProgress>,
): OfflineWatchInfo {
    var totalMs = 0L
    var watchedMs = 0L
    var anyProgress = false
    var allFinished = items.isNotEmpty()

    items.forEach { item ->
        val saved = progressMap[item.dir_path]
        val duration = item.total_time_milli.takeIf { it > 0L }
            ?: saved?.durationMs
            ?: 0L
        val itemStatus = saved?.status ?: OfflineWatchStatus.UNWATCHED
        val itemWatched = when (itemStatus) {
            OfflineWatchStatus.FINISHED -> if (duration > 0L) duration else (saved?.positionMs ?: 0L)
            OfflineWatchStatus.WATCHING -> {
                val position = saved?.positionMs ?: 0L
                if (duration > 0L) position.coerceIn(0L, duration) else position.coerceAtLeast(0L)
            }
            OfflineWatchStatus.UNWATCHED -> 0L
        }
        totalMs += duration
        watchedMs += itemWatched
        if (itemStatus != OfflineWatchStatus.FINISHED) {
            allFinished = false
        }
        if (itemStatus != OfflineWatchStatus.UNWATCHED) {
            anyProgress = true
        }
    }

    // 兼容历史数据/异常数据：合集条目为空时退回按合集目录判断
    if (items.isEmpty()) {
        val saved = progressMap[dir_path]
        val status = saved?.status ?: OfflineWatchStatus.UNWATCHED
        return OfflineWatchInfo(
            status = status,
            watchedMs = saved?.positionMs ?: 0L,
            totalMs = saved?.durationMs ?: 0L,
        )
    }

    val status = when {
        allFinished -> OfflineWatchStatus.FINISHED
        anyProgress -> OfflineWatchStatus.WATCHING
        else -> OfflineWatchStatus.UNWATCHED
    }
    return OfflineWatchInfo(
        status = status,
        watchedMs = watchedMs,
        totalMs = totalMs,
    )
}
