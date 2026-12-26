package cn.a10miaomiao.bilimiao.download

import cn.a10miaomiao.bilimiao.download.entry.CurrentDownloadInfo
import com.a10miaomiao.bilimiao.comm.datastore.DownloadSettings
import com.a10miaomiao.bilimiao.comm.datastore.SettingConstants
import com.a10miaomiao.bilimiao.comm.miao.MiaoJson
import com.a10miaomiao.bilimiao.comm.utils.UrlUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

/** 文件下载被用户暂停/取消。 */
class DownloadPausedException : IOException("下载已暂停")

/** 远端文件在下载过程中发生变化（大小、ETag 或 Range 行为改变），需要从头重下。 */
private class ResourceChangedException(message: String) : IOException(message)

private data class RemoteInfo(
    val supportsRange: Boolean,
    val totalSize: Long,
    val etag: String?,
    val lastModified: String?,
)

private data class ContentRange(
    val start: Long,
    val end: Long,
    val total: Long,
)

private val defaultHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .dispatcher(Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 32
        })
        .build()
}

/** CMCC 的 CDN 节点不支持 Range/多线程分片，需要强制单连接。 */
internal fun shouldForceSingleConnection(urls: List<String>): Boolean =
    urls.any { it.contains("-cmcc-", ignoreCase = true) }

/**
 * 单文件下载引擎。
 *
 * 从 BBDownNext 迁移的能力：
 * - 主线路失败后按候选 URL 轮换（备用线路）；
 * - 指数退避重试（2/4/8… 秒，上限 16 秒）；
 * - 基于 Range 的分片并发下载与断点续传；
 * - 续传请求携带 If-Range，远端文件变化时整体重下；
 * - 旧版单连接下载留下的半截文件可以继续续传；
 * - 全局限速。
 */
class DownloadManager(
    val downloadInfo: CurrentDownloadInfo,
    urlCandidates: List<String> = listOf(downloadInfo.url),
    settings: DownloadSettings = DownloadSettings(),
    private val rateLimiter: DownloadRateLimiter? = null,
    private val client: OkHttpClient = defaultHttpClient,
    private val delayProvider: suspend (Long) -> Unit = { delay(it) },
    private val minChunkSizeBytes: Long = SettingConstants.DOWNLOAD_MIN_CHUNK_BYTES,
) {
    private val settings: DownloadSettings = settings.normalized()

    private val urls: List<String> = (urlCandidates + downloadInfo.url)
        .map(::normalizeUrl)
        .filter { it.isNotBlank() }
        .distinct()

    @Volatile
    private var cancelled = false

    private val callLock = Any()
    private val activeCalls = mutableSetOf<Call>()

    private val metaLock = Any()
    private var resumeInfo: DownloadResumeInfo? = null
    private var lastNotifyTime = 0L
    private var lastMetaSaveTime = 0L

    private val forceSingleConnection = shouldForceSingleConnection(urls)

    /** 立即中断当前下载（协程本身由调用方管理）。 */
    fun cancel() {
        cancelled = true
        synchronized(callLock) {
            activeCalls.toList().forEach { runCatching { it.cancel() } }
        }
    }

    /**
     * 下载到 [file]。暂停会抛出 [DownloadPausedException]；
     * 其他失败抛出异常，调用方负责把任务标记为失败。
     */
    suspend fun download(
        file: File,
        onProgress: (CurrentDownloadInfo) -> Unit = {},
    ) {
        cancelled = false
        file.parentFile?.mkdirs()
        val sidecar = File(file.parentFile, "${file.name}.download.json")
        var restarts = 0
        while (true) {
            try {
                downloadOnce(file, sidecar, onProgress)
                return
            } catch (e: ResourceChangedException) {
                checkCancelled()
                if (++restarts > 1) {
                    throw IOException("下载内容在传输过程中发生变化，请重试", e)
                }
                synchronized(metaLock) {
                    resumeInfo = null
                    lastMetaSaveTime = 0L
                }
                runCatching { sidecar.delete() }
                runCatching { file.delete() }
            }
        }
    }

    private suspend fun downloadOnce(
        file: File,
        sidecar: File,
        onProgress: (CurrentDownloadInfo) -> Unit,
    ) {
        var resume = loadResume(sidecar)

        // 已下载完整：直接完成，避免无意义地重新请求
        if (resume != null) {
            if (file.exists() && resume.totalSize > 0 &&
                file.length() == resume.totalSize &&
                resume.segments.isNotEmpty() &&
                resume.segments.all { it.isComplete }
            ) {
                resumeInfo = resume
                setProgress(resume.totalSize, resume.totalSize, force = true, onProgress)
                runCatching { sidecar.delete() }
                return
            }
            if (!file.exists() || file.length() == 0L) {
                runCatching { sidecar.delete() }
                resume = null
            }
        }

        // 兼容旧版本：本地文件长度等于期望大小时直接认为完成
        if (resume == null && file.exists() && downloadInfo.size > 0 && file.length() == downloadInfo.size) {
            setProgress(downloadInfo.size, downloadInfo.size, force = true, onProgress)
            return
        }

        // 本地文件超长，按损坏处理
        if (file.exists() && downloadInfo.size > 0 && file.length() > downloadInfo.size) {
            runCatching { file.delete() }
            runCatching { sidecar.delete() }
            resume = null
        }

        val remote = probeRemote()
        val total = if (remote.totalSize > 0) remote.totalSize else downloadInfo.size.coerceAtLeast(0L)
        val validator = remote.etag ?: remote.lastModified

        // 远端大小/校验标识变化，旧断点不可信
        if (resume != null) {
            val sizeChanged = total > 0 && resume.totalSize != total
            val validatorChanged = (resume.etag != null && remote.etag != null && resume.etag != remote.etag) ||
                (resume.lastModified != null && remote.lastModified != null &&
                    resume.lastModified != remote.lastModified)
            if (sizeChanged || validatorChanged) {
                runCatching { sidecar.delete() }
                runCatching { file.delete() }
                resume = null
            }
        }

        if (total > 0 && file.exists() && resume == null && file.length() == total) {
            setProgress(total, total, force = true, onProgress)
            return
        }
        if (total > 0 && file.exists() && file.length() > total) {
            runCatching { file.delete() }
            runCatching { sidecar.delete() }
            resume = null
        }

        if (total <= 0) {
            downloadSingleStream(
                file = file,
                expectedSize = 0L,
                onProgress = onProgress,
                sidecar = sidecar,
            )
            return
        }

        // 服务端不支持 Range：只能整文件重下
        if (!remote.supportsRange) {
            runCatching { sidecar.delete() }
            downloadSingleStream(
                file = file,
                expectedSize = total,
                onProgress = onProgress,
                sidecar = sidecar,
            )
            return
        }

        if (resume == null) {
            val localLength = if (file.exists()) file.length() else 0L
            resume = if (localLength > 0L && localLength < total) {
                // 旧版单连接下载留下的半截文件：沿用单分片从已有长度继续
                DownloadResumeInfo(
                    totalSize = total,
                    etag = remote.etag,
                    lastModified = remote.lastModified,
                    segments = listOf(
                        DownloadSegmentProgress(0L, total - 1L, localLength),
                    ),
                )
            } else {
                if (localLength > 0L) {
                    runCatching { file.delete() }
                }
                val segments = planSegments(total)
                DownloadResumeInfo(
                    totalSize = total,
                    etag = remote.etag,
                    lastModified = remote.lastModified,
                    segments = segments,
                )
            }
        } else {
            val prepared = prepareResume(file, total, resume)
            if (prepared == null) {
                runCatching { sidecar.delete() }
                runCatching { file.delete() }
                resume = DownloadResumeInfo(
                    totalSize = total,
                    etag = remote.etag,
                    lastModified = remote.lastModified,
                    segments = planSegments(total),
                )
            } else {
                resume = prepared
                if (resume.etag == null && resume.lastModified == null) {
                    resume = resume.copy(etag = remote.etag, lastModified = remote.lastModified)
                }
            }
        }

        synchronized(metaLock) {
            resumeInfo = resume
            lastMetaSaveTime = 0L
            lastNotifyTime = 0L
            downloadInfo.size = total
            downloadInfo.progress = resume.segments.sumOf { it.downloaded }
        }
        persistSidecar(sidecar, force = true)
        if (!sidecar.exists()) {
            throw IOException("无法写入断点续传元数据：${sidecar.name}")
        }

        // 单分片不预分配（文件长度就是进度）；多分片需要预分配，按偏移写入
        if (resume.segments.size > 1) {
            RandomAccessFile(file, "rw").use { it.setLength(total) }
        } else if (!file.exists()) {
            runCatching { file.createNewFile() }
        }

        emitProgress(force = true, onProgress)

        val parallel = if (forceSingleConnection || resume.segments.size <= 1) {
            1
        } else {
            settings.connectionsPerTask.coerceAtMost(resume.segments.size)
        }
        val semaphore = Semaphore(parallel.coerceAtLeast(1))

        var completed = false
        try {
            coroutineScope {
                resume.segments.forEachIndexed { index, _ ->
                    launch(Dispatchers.IO) {
                        semaphore.withPermit {
                            downloadSegment(index, file, sidecar, validator, onProgress)
                        }
                    }
                }
            }
            val current = synchronized(metaLock) { resumeInfo } ?: resume
            if (current.segments.any { !it.isComplete }) {
                throw IOException("下载未完成：仍有分片未下载完整")
            }
            if (file.length() != total) {
                throw IOException("下载文件长度不一致：expected $total, got ${file.length()}")
            }
            completed = true
            setProgress(total, total, force = true, onProgress)
            runCatching { sidecar.delete() }
            synchronized(metaLock) { resumeInfo = null }
        } finally {
            if (!completed) {
                persistSidecar(sidecar, force = true)
            }
        }
    }

    private suspend fun probeRemote(): RemoteInfo =
        executeWithRetry(attemptOffset = 0) { url ->
            checkCancelled()
            val request = Request.Builder()
                .url(url)
                .apply {
                    for ((key, value) in downloadInfo.header) {
                        addHeader(key, value)
                    }
                    addHeader("Range", "bytes=0-0")
                }
                .build()
            val call = client.newCall(request)
            registerCall(call)
            try {
                call.execute().use { response ->
                    when {
                        response.code == 206 -> {
                            val range = parseContentRange(response.header("Content-Range"))
                                ?: throw IOException("206 响应缺少合法的 Content-Range")
                            if (range.start != 0L) {
                                throw IOException("探测响应区间异常：${response.header("Content-Range")}")
                            }
                            RemoteInfo(
                                supportsRange = true,
                                totalSize = range.total,
                                etag = response.header("ETag"),
                                lastModified = response.header("Last-Modified"),
                            )
                        }
                        response.code == 200 -> {
                            val length = response.body?.contentLength() ?: -1L
                            RemoteInfo(
                                supportsRange = false,
                                totalSize = if (length > 0L) length else 0L,
                                etag = response.header("ETag"),
                                lastModified = response.header("Last-Modified"),
                            )
                        }
                        response.code == 416 -> RemoteInfo(
                            supportsRange = true,
                            totalSize = 0L,
                            etag = response.header("ETag"),
                            lastModified = response.header("Last-Modified"),
                        )
                        response.isSuccessful -> {
                            val length = response.body?.contentLength() ?: -1L
                            RemoteInfo(
                                supportsRange = false,
                                totalSize = if (length > 0L) length else 0L,
                                etag = response.header("ETag"),
                                lastModified = response.header("Last-Modified"),
                            )
                        }
                        else -> throw IOException("HTTP ${response.code} ${response.message}")
                    }
                }
            } finally {
                unregisterCall(call)
            }
        }

    /**
     * 无 Range 支持或总大小未知时的单流下载。
     *
     * 由于无法校验断点，每次失败/恢复都从头重下；下载完成后才写入目标文件。
     */
    private suspend fun downloadSingleStream(
        file: File,
        expectedSize: Long,
        onProgress: (CurrentDownloadInfo) -> Unit,
        sidecar: File,
    ) {
        runCatching { sidecar.delete() }
        runCatching { file.delete() }
        synchronized(metaLock) {
            resumeInfo = null
            downloadInfo.size = expectedSize
            downloadInfo.progress = 0L
            lastNotifyTime = 0L
        }
        executeWithRetry(attemptOffset = 0) { url ->
            checkCancelled()
            runCatching { file.delete() }
            val request = Request.Builder()
                .url(url)
                .apply {
                    for ((key, value) in downloadInfo.header) {
                        addHeader(key, value)
                    }
                }
                .build()
            val call = client.newCall(request)
            registerCall(call)
            try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code} ${response.message}")
                    }
                    val bodyLength = response.body?.contentLength() ?: -1L
                    val expected = if (expectedSize > 0L) expectedSize else bodyLength
                    if (expected > 0L) {
                        synchronized(metaLock) { downloadInfo.size = expected }
                    }
                    var downloaded = 0L
                    BufferedInputStream(response.body?.byteStream() ?: throw IOException("Empty response body")).use { input ->
                        FileOutputStream(file, false).use { output ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                checkCancelled()
                                val len = input.read(buffer)
                                if (len == -1) break
                                output.write(buffer, 0, len)
                                downloaded += len
                                setProgress(expected.takeIf { it > 0L } ?: 0L, downloaded, false, onProgress)
                                rateLimiter?.throttle(len)
                                checkCancelled()
                            }
                        }
                    }
                    if (expected > 0L && downloaded != expected) {
                        throw IOException("下载不完整：expected $expected, got $downloaded")
                    }
                    synchronized(metaLock) {
                        if (downloadInfo.size <= 0L) {
                            downloadInfo.size = downloaded
                        }
                        downloadInfo.progress = downloaded
                    }
                    if (expectedSize <= 0L && bodyLength <= 0L) {
                        synchronized(metaLock) { downloadInfo.size = downloaded }
                    }
                }
            } finally {
                unregisterCall(call)
            }
        }
        val finalSize = synchronized(metaLock) { downloadInfo.size }
        setProgress(size = finalSize, progress = finalSize, force = true, onProgress)
    }

    private suspend fun downloadSegment(
        index: Int,
        file: File,
        sidecar: File,
        validator: String?,
        onProgress: (CurrentDownloadInfo) -> Unit,
    ) {
        executeWithRetry(attemptOffset = index) { url ->
            checkCancelled()
            val segment = synchronized(metaLock) {
                resumeInfo?.segments?.getOrNull(index)
                    ?: throw IOException("分片信息丢失")
            }
            if (segment.isComplete) return@executeWithRetry
            val start = segment.start + segment.downloaded
            val request = Request.Builder()
                .url(url)
                .apply {
                    for ((key, value) in downloadInfo.header) {
                        addHeader(key, value)
                    }
                    addHeader("Range", "bytes=$start-${segment.end}")
                    if (segment.downloaded > 0L && validator != null) {
                        addHeader("If-Range", validator)
                    }
                }
                .build()
            val call = client.newCall(request)
            registerCall(call)
            try {
                call.execute().use { response ->
                    when (response.code) {
                        206 -> Unit
                        200 -> {
                            // Range 请求得到 200：服务端忽略 Range，或远端文件已变化
                            throw ResourceChangedException("服务器返回 200，远端文件可能已变化")
                        }
                        416 -> throw ResourceChangedException("Range 越界，远端文件可能已变化")
                        else -> throw IOException("HTTP ${response.code} ${response.message}")
                    }
                    val range = parseContentRange(response.header("Content-Range"))
                        ?: throw IOException("206 响应缺少合法的 Content-Range")
                    val expectedTotal = synchronized(metaLock) { resumeInfo?.totalSize ?: 0L }
                    if (range.start != start) {
                        throw ResourceChangedException("Content-Range 起点与请求不一致")
                    }
                    if (expectedTotal > 0L && range.total > 0L && range.total != expectedTotal) {
                        throw ResourceChangedException("远端文件大小发生变化")
                    }

                    val body = response.body ?: throw IOException("Empty response body")
                    var downloaded = segment.downloaded
                    val expectedBytes = segment.length - segment.downloaded
                    var written = 0L
                    RandomAccessFile(file, "rw").use { raf ->
                        raf.seek(start)
                        BufferedInputStream(body.byteStream()).use { input ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                checkCancelled()
                                val len = input.read(buffer)
                                if (len == -1) break
                                raf.write(buffer, 0, len)
                                written += len
                                downloaded += len
                                if (downloaded > segment.length) {
                                    throw IOException("写入超过分片长度")
                                }
                                updateSegmentProgress(index, downloaded, sidecar, onProgress)
                                rateLimiter?.throttle(len)
                                checkCancelled()
                            }
                        }
                    }
                    if (written != expectedBytes) {
                        throw IOException("分片不完整：expected $expectedBytes, got $written")
                    }
                }
            } finally {
                unregisterCall(call)
            }
        }
    }

    private suspend fun <T> executeWithRetry(
        attemptOffset: Int,
        block: suspend (String) -> T,
    ): T {
        if (urls.isEmpty()) throw IOException("无可用的下载地址")
        val retries = settings.maxRetry
        var lastError: Throwable? = null
        for (attempt in 0..retries) {
            checkCancelled()
            val url = urls[(attempt + attemptOffset) % urls.size]
            try {
                return block(url)
            } catch (e: DownloadPausedException) {
                throw e
            } catch (e: ResourceChangedException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                lastError = e
                if (cancelled) throw DownloadPausedException()
                if (attempt >= retries) break
                delayProvider(retryBackoffMillis(attempt))
            }
        }
        throw lastError ?: IOException("下载失败")
    }

    private fun updateSegmentProgress(
        index: Int,
        downloaded: Long,
        sidecar: File,
        onProgress: (CurrentDownloadInfo) -> Unit,
    ) {
        var changed = false
        synchronized(metaLock) {
            val info = resumeInfo ?: return
            val segments = info.segments.toMutableList()
            val old = segments[index]
            if (old.downloaded == downloaded) return
            segments[index] = old.copy(downloaded = downloaded)
            resumeInfo = info.copy(segments = segments)
            downloadInfo.progress = segments.sumOf { it.downloaded }
            changed = true
            persistSidecarLocked(sidecar, force = false)
        }
        if (changed) emitProgress(force = false, onProgress)
    }

    private fun setProgress(
        size: Long,
        progress: Long,
        force: Boolean,
        onProgress: (CurrentDownloadInfo) -> Unit,
    ) {
        synchronized(metaLock) {
            if (size > 0L) downloadInfo.size = size
            downloadInfo.progress = progress
        }
        emitProgress(force, onProgress)
    }

    private fun emitProgress(
        force: Boolean,
        onProgress: (CurrentDownloadInfo) -> Unit,
    ) {
        val snapshot: CurrentDownloadInfo
        synchronized(metaLock) {
            val now = System.currentTimeMillis()
            if (!force && now - lastNotifyTime < 200L) return
            lastNotifyTime = now
            snapshot = downloadInfo.copy()
        }
        onProgress(snapshot)
    }

    private fun persistSidecar(sidecar: File, force: Boolean) {
        synchronized(metaLock) {
            persistSidecarLocked(sidecar, force)
        }
    }

    private fun persistSidecarLocked(sidecar: File, force: Boolean) {
        val info = resumeInfo ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastMetaSaveTime < 500L) return
        lastMetaSaveTime = now
        runCatching {
            writeTextAtomic(sidecar, MiaoJson.toJson(info))
        }
    }

    private fun loadResume(sidecar: File): DownloadResumeInfo? = runCatching {
        if (!sidecar.exists()) return null
        val text = sidecar.readText()
        if (text.isBlank()) return null
        MiaoJson.fromJson<DownloadResumeInfo>(text)
    }.getOrNull()

    /**
     * 校验已有断点；返回修正后的元数据，损坏/不匹配时返回 null。
     */
    private fun prepareResume(
        file: File,
        total: Long,
        resume: DownloadResumeInfo,
    ): DownloadResumeInfo? {
        if (resume.totalSize != total || resume.segments.isEmpty()) return null
        var expectedStart = 0L
        for (segment in resume.segments) {
            if (segment.start != expectedStart) return null
            if (segment.start < 0L || segment.end >= total) return null
            if (segment.downloaded < 0L || segment.downloaded > segment.length) return null
            expectedStart = segment.end + 1L
        }
        if (expectedStart != total) return null
        if (!file.exists()) return null
        val fileLength = file.length()
        if (fileLength > total) return null
        if (resume.segments.size == 1) {
            val segment = resume.segments[0]
            val downloaded = fileLength.coerceAtMost(segment.length)
            return resume.copy(
                segments = listOf(segment.copy(downloaded = downloaded)),
            )
        }
        val maxProgress = resume.segments.maxOf { it.start + it.downloaded }
        if (maxProgress > fileLength) return null
        if (fileLength < total) {
            runCatching {
                RandomAccessFile(file, "rw").use { it.setLength(total) }
            }.getOrElse { return null }
        }
        return resume
    }

    private fun planSegments(total: Long): List<DownloadSegmentProgress> {
        val parallel = settings.connectionsPerTask.coerceAtLeast(1)
        val chunksPerConnection = settings.chunksPerConnection.coerceAtLeast(1)
        val minChunk = minChunkSizeBytes.coerceAtLeast(1L)
        val maxBySize = ((total + minChunk - 1L) / minChunk).coerceAtLeast(1L)
        val desired = parallel.toLong() * chunksPerConnection.toLong()
        val count = minOf(desired, maxBySize, 128L).toInt().coerceAtLeast(1)
        val segments = ArrayList<DownloadSegmentProgress>(count)
        val base = total / count
        val remainder = total % count
        var cursor = 0L
        for (i in 0 until count) {
            val length = base + if (i < remainder) 1L else 0L
            if (length <= 0L) continue
            segments.add(DownloadSegmentProgress(cursor, cursor + length - 1L, 0L))
            cursor += length
        }
        return segments.ifEmpty {
            listOf(DownloadSegmentProgress(0L, total - 1L, 0L))
        }
    }

    private fun parseContentRange(header: String?): ContentRange? {
        if (header == null) return null
        val match = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val totalText = match.groupValues[3]
        val total = if (totalText == "*") 0L else totalText.toLongOrNull() ?: return null
        return ContentRange(start, end, total)
    }

    private fun registerCall(call: Call) {
        synchronized(callLock) {
            if (cancelled) {
                call.cancel()
                throw DownloadPausedException()
            }
            activeCalls.add(call)
        }
    }

    private fun unregisterCall(call: Call) {
        synchronized(callLock) {
            activeCalls.remove(call)
        }
    }

    private fun checkCancelled() {
        if (cancelled) throw DownloadPausedException()
    }

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        // 本地回环地址用于调试/测试（MockWebServer），不要强制升级为 https
        val isLoopback = trimmed.startsWith("http://127.0.0.1") ||
            trimmed.startsWith("http://localhost") ||
            trimmed.startsWith("http://[::1]")
        return if (isLoopback) trimmed else UrlUtil.autoHttps(trimmed)
    }

    companion object {
        private val CONTENT_RANGE_REGEX = Regex("bytes\\s+(\\d+)-(\\d+)/(\\d+|\\*)")
    }
}
