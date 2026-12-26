package cn.a10miaomiao.bilimiao.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** 重试退避上限，与 BBDownNext 的 RetryUtil 保持一致。 */
internal const val MAX_RETRY_BACKOFF_MILLIS = 16_000L

/** 第 attempt 次失败后的退避时间：2s、4s、8s……上限 16s。 */
internal fun retryBackoffMillis(attempt: Int): Long {
    val shift = (attempt + 1).coerceIn(0, 20)
    return minOf(1_000L shl shift, MAX_RETRY_BACKOFF_MILLIS)
}

/**
 * 带指数退避的重试。
 *
 * - [maxRetry] 为额外重试次数，总尝试次数为 maxRetry + 1；
 * - 取消异常直接上抛，不重试；
 * - [delayProvider] 可注入，测试中使用空实现避免真实等待。
 */
internal suspend fun <T> retryWithBackoff(
    maxRetry: Int,
    delayProvider: suspend (Long) -> Unit = { delay(it) },
    shouldRetry: (Throwable) -> Boolean = { true },
    block: suspend (attempt: Int) -> T,
): T {
    var lastError: Throwable? = null
    val retries = maxRetry.coerceAtLeast(0)
    for (attempt in 0..retries) {
        try {
            return block(attempt)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            lastError = e
            if (!shouldRetry(e) || attempt >= retries) break
            delayProvider(retryBackoffMillis(attempt))
        }
    }
    throw lastError ?: IllegalStateException("重试失败")
}
