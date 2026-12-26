package cn.a10miaomiao.bilimiao.download

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 全局限速器（令牌桶/漏桶的简化实现）。
 *
 * 所有下载任务共享同一个实例；[bytesPerSecond] 为 0 时不限速，
 * 运行中修改限速立即生效。
 */
class DownloadRateLimiter(
    initialBytesPerSecond: Long = 0L,
    private val nanoTime: () -> Long = { System.nanoTime() },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
) {
    @Volatile
    var bytesPerSecond: Long = initialBytesPerSecond

    private val mutex = Mutex()
    private var nextAvailableNanos = 0L

    suspend fun throttle(bytes: Int) {
        if (bytes <= 0) return
        if (bytesPerSecond <= 0L) return
        mutex.withLock {
            val rate = bytesPerSecond
            if (rate <= 0L) return
            val now = nanoTime()
            val waitNanos = (nextAvailableNanos - now).coerceAtLeast(0L)
            if (waitNanos > 0L) {
                delayFn((waitNanos + 999_999L) / 1_000_000L)
            }
            val after = nanoTime()
            val costNanos = (bytes.toLong() * 1_000_000_000L / rate).coerceAtLeast(1L)
            nextAvailableNanos = maxOf(nextAvailableNanos, after) + costNanos
        }
    }

    fun reset() {
        nextAvailableNanos = 0L
    }
}
