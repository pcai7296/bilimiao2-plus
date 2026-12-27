package com.a10miaomiao.bilimiao.comm.delegate.player.entity

/**
 * 视频分段章节（来自 B 站 x/player/v2 的 view_points）。
 *
 * @param title 章节标题
 * @param fromSeconds 起始秒数
 * @param toSeconds 结束秒数
 */
data class PlayerChapter(
    val title: String,
    val fromSeconds: Long,
    val toSeconds: Long,
) {
    val startMillis: Long get() = fromSeconds.coerceAtLeast(0L) * 1000L
    val endMillis: Long get() = toSeconds.coerceAtLeast(0L) * 1000L
    val durationMillis: Long get() = (toSeconds - fromSeconds).coerceAtLeast(0L) * 1000L
}
