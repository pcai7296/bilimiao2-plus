package cn.a10miaomiao.bilimiao.compose.pages.download

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import cn.a10miaomiao.bilimiao.compose.base.ComposePage
import cn.a10miaomiao.bilimiao.compose.common.diViewModel
import cn.a10miaomiao.bilimiao.compose.common.download.DownloadManager
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchProgress
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchProgressStore
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchStatus
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryAndPathInfo
import cn.a10miaomiao.bilimiao.compose.common.localContentInsets
import cn.a10miaomiao.bilimiao.compose.common.mypage.PageConfig
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance
import kotlin.math.roundToInt

@Serializable
class DownloadStatisticsPage : ComposePage {

    @Composable
    override fun Content() {
        val viewModel: DownloadStatisticsViewModel = diViewModel { DownloadStatisticsViewModel(it) }
        DownloadStatisticsContent(viewModel)
    }
}

internal class DownloadStatisticsViewModel(
    override val di: DI,
) : ViewModel(), DIAware {

    private val downloadManager by instance<DownloadManager>()

    val downloadList: StateFlow<List<BiliDownloadEntryAndPathInfo>>
        get() = downloadManager.downloadListFlow
    val offlineProgress: StateFlow<Map<String, OfflineWatchProgress>>
        get() = OfflineWatchProgressStore.progress

    init {
        downloadManager.refresh()
    }
}

private data class OfflineStatBar(
    val title: String,
    val totalMs: Long,
    val watchedMs: Long,
    val status: OfflineWatchStatus,
) {
    val progress: Float
        get() = if (totalMs > 0L) {
            (watchedMs.toFloat() / totalMs.toFloat()).coerceIn(0f, 1f)
        } else if (status == OfflineWatchStatus.FINISHED) {
            1f
        } else {
            0f
        }
}

private data class OfflineStatistics(
    val collectionCount: Int = 0,
    val videoCount: Int = 0,
    val totalDurationMs: Long = 0L,
    val watchedDurationMs: Long = 0L,
    val unwatchedCount: Int = 0,
    val watchingCount: Int = 0,
    val finishedCount: Int = 0,
    val unwatchedDurationMs: Long = 0L,
    val watchingDurationMs: Long = 0L,
    val finishedDurationMs: Long = 0L,
    val bars: List<OfflineStatBar> = emptyList(),
)

private fun buildOfflineStatistics(
    list: List<BiliDownloadEntryAndPathInfo>,
    progress: Map<String, OfflineWatchProgress>,
): OfflineStatistics {
    val completedGroups = buildDownloadGroups(list).filter { it.is_completed }
    var totalDurationMs = 0L
    var watchedDurationMs = 0L
    var unwatchedCount = 0
    var watchingCount = 0
    var finishedCount = 0
    var unwatchedDurationMs = 0L
    var watchingDurationMs = 0L
    var finishedDurationMs = 0L
    var videoCount = 0
    val bars = mutableListOf<OfflineStatBar>()

    completedGroups.forEach { group ->
        val info = group.watchInfo(progress)
        totalDurationMs += info.totalMs
        watchedDurationMs += info.watchedMs
        videoCount += group.items.size
        when (info.status) {
            OfflineWatchStatus.UNWATCHED -> {
                unwatchedCount++
                unwatchedDurationMs += info.totalMs
            }
            OfflineWatchStatus.WATCHING -> {
                watchingCount++
                watchingDurationMs += info.totalMs
            }
            OfflineWatchStatus.FINISHED -> {
                finishedCount++
                finishedDurationMs += info.totalMs
            }
        }
        bars.add(
            OfflineStatBar(
                title = group.title,
                totalMs = info.totalMs,
                watchedMs = info.watchedMs,
                status = info.status,
            )
        )
    }

    return OfflineStatistics(
        collectionCount = completedGroups.size,
        videoCount = videoCount,
        totalDurationMs = totalDurationMs,
        watchedDurationMs = watchedDurationMs.coerceAtMost(totalDurationMs),
        unwatchedCount = unwatchedCount,
        watchingCount = watchingCount,
        finishedCount = finishedCount,
        unwatchedDurationMs = unwatchedDurationMs,
        watchingDurationMs = watchingDurationMs,
        finishedDurationMs = finishedDurationMs,
        bars = bars.sortedByDescending { it.totalMs },
    )
}

@Composable
internal fun DownloadStatisticsContent(
    viewModel: DownloadStatisticsViewModel,
) {
    PageConfig(title = "离线统计")

    val windowInsets = localContentInsets()
    val downloadList by viewModel.downloadList.collectAsState()
    val offlineProgress by viewModel.offlineProgress.collectAsState()
    val stats = remember(downloadList, offlineProgress) {
        buildOfflineStatistics(downloadList, offlineProgress)
    }

    val colors = MaterialTheme.colorScheme
    val statusColors = mapOf(
        OfflineWatchStatus.UNWATCHED to colors.outline,
        OfflineWatchStatus.WATCHING to colors.tertiary,
        OfflineWatchStatus.FINISHED to colors.primary,
    )
    val totalDuration = stats.totalDurationMs
    val watchedDuration = stats.watchedDurationMs.coerceIn(0L, totalDuration.coerceAtLeast(0L))
    val watchRatio = if (totalDuration > 0L) {
        (watchedDuration.toFloat() / totalDuration.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = windowInsets.leftDp.dp, end = windowInsets.rightDp.dp)
    ) {
        item(key = "top_inset") {
            Spacer(modifier = Modifier.height(windowInsets.topDp.dp))
        }
        if (stats.collectionCount == 0) {
            item(key = "empty") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 100.dp, horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "暂无离线视频",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "下载完成的离线视频会在这里统计总时长与观看进度",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        } else {
            item(key = "summary") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatSummaryCard(
                            modifier = Modifier.weight(1f),
                            title = "离线合集",
                            value = "${stats.collectionCount} 个",
                        )
                        StatSummaryCard(
                            modifier = Modifier.weight(1f),
                            title = "离线视频",
                            value = "${stats.videoCount} 个",
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StatSummaryCard(
                            modifier = Modifier.weight(1f),
                            title = "视频总时长",
                            value = formatWatchDuration(totalDuration),
                        )
                        StatSummaryCard(
                            modifier = Modifier.weight(1f),
                            title = "已看时长",
                            value = formatWatchDuration(watchedDuration),
                            valueColor = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }

            item(key = "progress_chart") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "观看进度",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            Box(
                                modifier = Modifier.size(150.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                val trackColor = MaterialTheme.colorScheme.surfaceVariant
                                val progressColor = MaterialTheme.colorScheme.primary
                                Canvas(modifier = Modifier.fillMaxSize()) {
                                    val stroke = 16.dp.toPx()
                                    val inset = stroke / 2f
                                    val arcSize = Size(size.width - stroke, size.height - stroke)
                                    drawArc(
                                        color = trackColor,
                                        startAngle = -90f,
                                        sweepAngle = 360f,
                                        useCenter = false,
                                        topLeft = Offset(inset, inset),
                                        size = arcSize,
                                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                                    )
                                    if (watchRatio > 0f) {
                                        drawArc(
                                            color = progressColor,
                                            startAngle = -90f,
                                            sweepAngle = 360f * watchRatio,
                                            useCenter = false,
                                            topLeft = Offset(inset, inset),
                                            size = arcSize,
                                            style = Stroke(width = stroke, cap = StrokeCap.Round),
                                        )
                                    }
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text(
                                        text = "${(watchRatio * 100f).roundToInt()}%",
                                        style = MaterialTheme.typography.headlineSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "已看",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                ChartLegendRow(
                                    color = MaterialTheme.colorScheme.primary,
                                    label = "已看时长",
                                    value = formatWatchDuration(watchedDuration),
                                )
                                ChartLegendRow(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    label = "未看时长",
                                    value = formatWatchDuration((totalDuration - watchedDuration).coerceAtLeast(0L)),
                                )
                            }
                        }
                    }
                }
            }

            item(key = "status_chart") {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = "观看状态分布",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            fontWeight = FontWeight.SemiBold,
                        )
                        val totalCount = stats.unwatchedCount + stats.watchingCount + stats.finishedCount
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(14.dp)
                                .clip(RoundedCornerShape(7.dp)),
                        ) {
                            if (totalCount > 0) {
                                listOf(
                                    Triple(stats.unwatchedCount, statusColors.getValue(OfflineWatchStatus.UNWATCHED), "未观看"),
                                    Triple(stats.watchingCount, statusColors.getValue(OfflineWatchStatus.WATCHING), "正在看"),
                                    Triple(stats.finishedCount, statusColors.getValue(OfflineWatchStatus.FINISHED), "看完"),
                                ).forEach { (count, color, _) ->
                                    if (count > 0) {
                                        Box(
                                            modifier = Modifier
                                                .weight(count.toFloat())
                                                .fillMaxSize()
                                                .background(color),
                                        )
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(MaterialTheme.colorScheme.surfaceVariant),
                                )
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            StatusStatTile(
                                modifier = Modifier.weight(1f),
                                color = statusColors.getValue(OfflineWatchStatus.UNWATCHED),
                                label = OfflineWatchStatus.UNWATCHED.label,
                                count = stats.unwatchedCount,
                                durationMs = stats.unwatchedDurationMs,
                            )
                            StatusStatTile(
                                modifier = Modifier.weight(1f),
                                color = statusColors.getValue(OfflineWatchStatus.WATCHING),
                                label = OfflineWatchStatus.WATCHING.label,
                                count = stats.watchingCount,
                                durationMs = stats.watchingDurationMs,
                            )
                            StatusStatTile(
                                modifier = Modifier.weight(1f),
                                color = statusColors.getValue(OfflineWatchStatus.FINISHED),
                                label = OfflineWatchStatus.FINISHED.label,
                                count = stats.finishedCount,
                                durationMs = stats.finishedDurationMs,
                            )
                        }
                    }
                }
            }

            item(key = "bar_title") {
                Text(
                    text = "各合集观看进度",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            val bars = stats.bars.take(10)
            items(bars.size, key = { bars[it].title + "_" + it }) { index ->
                val bar = bars[index]
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = bar.title,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "${bar.status.label} ${(bar.progress * 100f).roundToInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColors.getValue(bar.status),
                        )
                    }
                    LinearProgressIndicator(
                        progress = { bar.progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = statusColors.getValue(bar.status),
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        drawStopIndicator = {},
                    )
                    Text(
                        text = "已看 ${formatWatchDuration(bar.watchedMs)} / 共 ${formatWatchDuration(bar.totalMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            item(key = "note") {
                Text(
                    text = "离线播放时约每 5 秒保存一次进度，观看达到 90% 即记为看完。\n统计范围：已下载完成的离线视频。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
        item(key = "bottom_inset") {
            Spacer(modifier = Modifier.height(windowInsets.bottom))
        }
    }
}

@Composable
private fun StatSummaryCard(
    title: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                color = valueColor,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ChartLegendRow(
    color: Color,
    label: String,
    value: String,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(color),
        )
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusStatTile(
    color: Color,
    label: String,
    count: Int,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            text = "$count 个",
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
        )
        Text(
            text = formatWatchDuration(durationMs),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 统计页的时长文案（比列表里的 mm:ss 更易读）。
 */
internal fun formatWatchDuration(millis: Long): String {
    if (millis <= 0L) return "0 分钟"
    val totalSeconds = millis / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds / 60L) % 60L
    val seconds = totalSeconds % 60L
    return when {
        hours > 0L -> "${hours}小时${minutes}分"
        minutes > 0L -> "${minutes}分${if (seconds > 0L) "${seconds}秒" else ""}"
        else -> "${seconds}秒"
    }
}
