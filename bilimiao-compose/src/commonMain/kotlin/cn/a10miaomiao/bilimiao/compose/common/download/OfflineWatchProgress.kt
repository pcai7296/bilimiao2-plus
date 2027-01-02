package cn.a10miaomiao.bilimiao.compose.common.download

import com.a10miaomiao.bilimiao.comm.miao.MiaoJson
import com.a10miaomiao.bilimiao.comm.platform.PlatformProviders
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlin.time.Clock

/**
 * 离线视频观看状态。
 *
 * 下载完成的离线视频初始为 [UNWATCHED]，播放产生进度后变为 [WATCHING]，
 * 播放进度达到时长 90% 后变为 [FINISHED]（一旦看完保持看完，不因回看而退回）。
 */
enum class OfflineWatchStatus(val label: String) {
    UNWATCHED("未观看"),
    WATCHING("正在看"),
    FINISHED("看完"),
}

/**
 * 单个离线视频文件的观看进度（以 entryDirPath 为 key 持久化）。
 */
@Serializable
data class OfflineWatchProgress(
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val finished: Boolean = false,
    val updatedAtMs: Long = 0L,
) {
    val status: OfflineWatchStatus
        get() = when {
            finished || (durationMs > 0L && positionMs * 10L >= durationMs * 9L) ->
                OfflineWatchStatus.FINISHED
            positionMs > 0L -> OfflineWatchStatus.WATCHING
            else -> OfflineWatchStatus.UNWATCHED
        }
}

/**
 * 离线视频观看进度仓库（进程内单例 + 文件持久化）。
 *
 * 数据保存在应用私有目录 `offline_watch_progress.json`，key 为下载条目的
 * entryDirPath。播放器每次上报进度都会更新内存中的 StateFlow，列表与统计页
 * 订阅后实时刷新。
 */
object OfflineWatchProgressStore {

    /** 完播率阈值：观看进度达到总时长的 90% 即视为看完 */
    const val FINISH_RATIO = 0.9

    private const val FILE_NAME = "offline_watch_progress.json"
    private const val PROGRESS_SAVE_INTERVAL_MS = 5_000L

    private val _progress = MutableStateFlow<Map<String, OfflineWatchProgress>>(emptyMap())
    val progress: StateFlow<Map<String, OfflineWatchProgress>> = _progress.asStateFlow()

    init {
        load()
    }

    private fun load() {
        try {
            val text = PlatformProviders.context.readFileText(FILE_NAME) ?: return
            if (text.isBlank()) return
            _progress.value = MiaoJson.fromJson<Map<String, OfflineWatchProgress>>(text)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun persist(value: Map<String, OfflineWatchProgress>) {
        try {
            PlatformProviders.context.writeFileText(FILE_NAME, MiaoJson.toJson(value))
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    fun get(key: String): OfflineWatchProgress? = _progress.value[key]

    /**
     * 保存播放进度。
     *
     * - 时长未知时使用已持久化的时长兜底；
     * - 位置不超过时长；
     * - 达到 90% 后标记看完，且看完状态不会因为回看/重播被清除。
     */
    fun saveProgress(key: String, positionMs: Long, durationMs: Long) {
        val old = _progress.value[key]
        val duration = maxOf(durationMs, old?.durationMs ?: 0L)
        val position = positionMs
            .coerceAtLeast(0L)
            .let { if (duration > 0L) it.coerceAtMost(duration) else it }
        val reachedEnd = duration > 0L && position * 10L >= duration * 9L
        val finished = old?.finished == true || reachedEnd
        val value = OfflineWatchProgress(
            positionMs = position,
            durationMs = duration,
            finished = finished,
            updatedAtMs = Clock.System.now().toEpochMilliseconds(),
        )
        if (old == value) return
        _progress.update { it + (key to value) }
        persist(_progress.value)
    }

    /** 删除不再存在的离线视频进度（删除下载时调用） */
    fun remove(keys: Collection<String>) {
        if (keys.isEmpty()) return
        val keySet = keys.toSet()
        val current = _progress.value
        if (current.keys.none { it in keySet }) return
        _progress.update { map -> map.filterKeys { it !in keySet } }
        persist(_progress.value)
    }

    /**
     * 是否需要节流写入：未看完时两次落盘至少间隔 5 秒，保证播放期间
     * 「每 10 秒至少保存一次」的要求，同时避免 200ms 进度轮询频繁写盘。
     */
    fun shouldSave(nowMs: Long, lastSaveMs: Long): Boolean {
        return lastSaveMs <= 0L || nowMs - lastSaveMs >= PROGRESS_SAVE_INTERVAL_MS
    }
}
