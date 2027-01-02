package cn.a10miaomiao.bilimiao.compose.common.download

import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadEntryInfo
import cn.a10miaomiao.bilimiao.compose.common.download.entry.BiliDownloadMediaFileInfo
import com.a10miaomiao.bilimiao.comm.delegate.player.BasePlayerSource
import com.a10miaomiao.bilimiao.comm.delegate.player.LocalDanmakuSource
import com.a10miaomiao.bilimiao.comm.delegate.player.PlayerSession
import com.a10miaomiao.bilimiao.comm.delegate.player.entity.PlayerSourceIds
import com.a10miaomiao.bilimiao.comm.delegate.player.entity.PlayerSourceInfo
import com.a10miaomiao.bilimiao.comm.delegate.player.entity.SubtitleSourceInfo
import com.a10miaomiao.bilimiao.comm.miao.MiaoJson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlin.time.Clock

open class LocalPlayerSource(
    val entryDirPath: String,
    override val id: String,
    override val title: String,
    override val coverUrl: String,
): BasePlayerSource(), LocalDanmakuSource {

    override val ownerId: String
        get() = ""

    override val ownerName: String
        get() = "本地视频"

    private val entry = getEntryFileInfo()

    /** 上次落盘时间与位置，用于限制写盘频率（仍保证每 10 秒至少保存一次） */
    private var lastSaveAtMs = 0L
    private var lastSavedPositionMs = -1L

    override suspend fun getPlayerUrl(quality: Int, fnval: Int): PlayerSourceInfo {
        val duration = entry.total_time_milli
        val acceptList = listOf(
            PlayerSourceInfo.AcceptInfo(0, "本地")
        )
        val emptyPlayerSourceInfo = PlayerSourceInfo().also {
            it.url = ""
            it.quality = -1
            it.acceptList = acceptList
            it.duration = duration
        }.withResumeInfo(duration)

        val videoDirPath = "$entryDirPath/${entry.type_tag}"
        if (!localDirExists(videoDirPath)) {
            return emptyPlayerSourceInfo
        }
        val videoIndexJsonPath = "$videoDirPath/index.json"
        if (!localFileExists(videoIndexJsonPath)) {
            return emptyPlayerSourceInfo
        }
        val videoIndexJson = localReadText(videoIndexJsonPath)
        if (entry.media_type == 1) {
            val mediaInfo = MiaoJson.fromJson<BiliDownloadMediaFileInfo.Type1>(videoIndexJson)
            val videoFilePath = "$videoDirPath/0.${mediaInfo.format}"
            if (localFileExists(videoFilePath)) {
                val url = localPathToFileUri(videoFilePath)
                return PlayerSourceInfo().also {
                    it.url = url
                    it.quality = 0
                    it.acceptList = acceptList
                    it.duration = duration
                }.withResumeInfo(duration)
            } else {
                return emptyPlayerSourceInfo
            }
        } else {
            val mediaInfo = MiaoJson.fromJson<BiliDownloadMediaFileInfo.Type2>(videoIndexJson)
            val videoFilePath = "$videoDirPath/video.m4s"
            val audioFilePath = "$videoDirPath/audio.m4s"
            val url = localPathToFileUri(videoFilePath)
            if (localFileExists(audioFilePath)) {
                val audioUrl = localPathToFileUri(audioFilePath)
                val mergingUrl = "[local-merging]\n$url\n$audioUrl"
                return PlayerSourceInfo().also {
                    it.height = mediaInfo.video[0].height
                    it.width = mediaInfo.video[0].width
                    it.url = mergingUrl
                    it.quality = 0
                    it.acceptList = acceptList
                    it.duration = duration
                }.withResumeInfo(duration)
            } else {
                return PlayerSourceInfo().also {
                    it.height = mediaInfo.video[0].height
                    it.width = mediaInfo.video[0].width
                    it.url = url
                    it.quality = 0
                    it.acceptList = acceptList
                    it.duration = duration
                }.withResumeInfo(duration)
            }
        }
    }

    /**
     * 写入上次观看位置，供 PlayerDelegateImpl 自动续播。
     * 已看完的视频不续播（从 0 重新开始），看完状态仍保留在离线列表中。
     */
    private fun PlayerSourceInfo.withResumeInfo(durationMs: Long): PlayerSourceInfo {
        val saved = OfflineWatchProgressStore.get(entryDirPath) ?: return this
        if (saved.finished) return this
        val position = saved.positionMs
        if (position > 0L && (durationMs <= 0L || position < durationMs - 10_000L)) {
            lastPlayCid = id
            lastPlayTime = position
        }
        return this
    }

    override fun getSourceIds(): PlayerSourceIds {
        return PlayerSourceIds(
            cid = id,
            sid = entry.season_id ?: "",
            epid = entry.ep?.episode_id?.toString() ?: "",
            aid = entry.avid?.toString() ?: "",
        )
    }

    override suspend fun getSubtitles(): List<SubtitleSourceInfo> = emptyList()

    override suspend fun getLocalDanmakuXmlBytes(): ByteArray? {
        val danmakuPath = "$entryDirPath/danmaku.xml"
        if (!localFileExists(danmakuPath)) return null
        return runCatching { localReadBytes(danmakuPath) }.getOrNull()
    }

    /**
     * 离线观看进度保存。
     *
     * PlayerSession 每约 5 秒调用一次 historyReport（位置 % 5000 落在前 1 秒内时，
     * 每次会连续调用若干次），这里再做一次时间节流，保证「每 10 秒至少保存一次」，
     * 同时不因 200ms 轮询而频繁写盘。达到 90% 时立即写入并标记看完。
     */
    override suspend fun historyReport(progress: Long) {
        val now = Clock.System.now().toEpochMilliseconds()
        val positionMs = progress.coerceAtLeast(0L) * 1000L
        val durationMs = entry.total_time_milli.takeIf { it > 0L }
            ?: PlayerSession.shared.playbackState.value.duration.takeIf { it > 0L }
            ?: OfflineWatchProgressStore.get(entryDirPath)?.durationMs
            ?: 0L
        val old = OfflineWatchProgressStore.get(entryDirPath)
        val reachedEnd = durationMs > 0L && positionMs * 10L >= durationMs * 9L
        val newlyFinished = reachedEnd && old?.finished != true
        val positionChanged = positionMs != lastSavedPositionMs
        if (!newlyFinished) {
            if (!positionChanged) return
            if (!OfflineWatchProgressStore.shouldSave(now, lastSaveAtMs)) return
        }
        lastSaveAtMs = now
        lastSavedPositionMs = positionMs
        withContext(Dispatchers.IO) {
            OfflineWatchProgressStore.saveProgress(entryDirPath, positionMs, durationMs)
        }
    }

    private fun getEntryFileInfo(): BiliDownloadEntryInfo {
        val entryJsonPath = "$entryDirPath/entry.json"
        return MiaoJson.fromJson(localReadText(entryJsonPath))
    }
}

expect fun createLocalPlayerSource(
    entryDirPath: String,
    id: String,
    title: String,
    coverUrl: String,
): BasePlayerSource
