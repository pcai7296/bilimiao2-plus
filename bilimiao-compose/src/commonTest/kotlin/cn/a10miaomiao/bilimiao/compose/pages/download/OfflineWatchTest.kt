package cn.a10miaomiao.bilimiao.compose.pages.download

import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchProgress
import cn.a10miaomiao.bilimiao.compose.common.download.OfflineWatchStatus
import kotlin.test.Test
import kotlin.test.assertEquals

class OfflineWatchTest {

    private fun item(dirPath: String, durationMs: Long) = DownloadItemInfo(
        dir_path = dirPath,
        media_type = 2,
        has_dash_audio = true,
        is_completed = true,
        total_bytes = 0L,
        downloaded_bytes = 0L,
        title = dirPath,
        cover = "",
        id = 1L,
        type = DownloadType.VIDEO,
        index_title = "",
        cid = 1L,
        epid = 0L,
        total_time_milli = durationMs,
    )

    private fun group(vararg items: DownloadItemInfo) = DownloadInfo(
        dir_path = "group",
        media_type = 2,
        has_dash_audio = true,
        is_completed = true,
        total_bytes = 0L,
        downloaded_bytes = 0L,
        title = "合集",
        cover = "",
        id = 1L,
        cid = 1L,
        type = DownloadType.VIDEO,
        items = items.toMutableList(),
    )

    private fun progress(
        positionMs: Long,
        durationMs: Long,
        finished: Boolean = false,
    ) = OfflineWatchProgress(
        positionMs = positionMs,
        durationMs = durationMs,
        finished = finished,
    )

    @Test
    fun completedDownloadStartsUnwatched() {
        val info = group(item("a", 1000L)).watchInfo(emptyMap())
        assertEquals(OfflineWatchStatus.UNWATCHED, info.status)
        assertEquals(0L, info.watchedMs)
        assertEquals(1000L, info.totalMs)
    }

    @Test
    fun ninetyPercentCountsAsFinished() {
        assertEquals(OfflineWatchStatus.WATCHING, progress(899L, 1000L).status)
        assertEquals(OfflineWatchStatus.FINISHED, progress(900L, 1000L).status)
    }

    @Test
    fun finishedStaysFinishedAfterRewatch() {
        assertEquals(
            OfflineWatchStatus.FINISHED,
            progress(100L, 1000L, finished = true).status,
        )
    }

    @Test
    fun groupIsWatchingUntilEveryItemFinished() {
        val items = mapOf(
            "a" to progress(1000L, 1000L),
            "b" to progress(100L, 1000L),
        )
        assertEquals(
            OfflineWatchStatus.WATCHING,
            group(item("a", 1000L), item("b", 1000L)).watchInfo(items).status,
        )
        val finished = mapOf(
            "a" to progress(950L, 1000L),
            "b" to progress(900L, 1000L),
        )
        assertEquals(
            OfflineWatchStatus.FINISHED,
            group(item("a", 1000L), item("b", 1000L)).watchInfo(finished).status,
        )
    }
}
