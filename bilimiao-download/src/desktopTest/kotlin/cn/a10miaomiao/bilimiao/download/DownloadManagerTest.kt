package cn.a10miaomiao.bilimiao.download

import cn.a10miaomiao.bilimiao.download.entry.CurrentDownloadInfo
import com.a10miaomiao.bilimiao.comm.datastore.DownloadSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

class DownloadManagerTest {

    @Rule
    @JvmField
    val temp = TemporaryFolder()

    private fun makeInfo(
        url: String,
        size: Long,
        header: Map<String, String> = emptyMap(),
    ) = CurrentDownloadInfo(
        taskId = 1L,
        parentDirPath = "/tmp/parent",
        parentId = "1",
        id = 1L,
        name = "test",
        url = url,
        size = size,
        header = header,
    )

    private fun downloadSettings(
        maxRetry: Int = SettingDefaults.maxRetry,
        connections: Int = 4,
        chunksPerConnection: Int = 4,
    ) = DownloadSettings(
        maxConcurrentTasks = 1,
        connectionsPerTask = connections,
        chunksPerConnection = chunksPerConnection,
        maxRetry = maxRetry,
        speedLimitKbps = 0,
    )

    private object SettingDefaults {
        const val maxRetry = 3
    }

    @Test
    fun existingCompleteFileIsSkipped() {
        val data = ByteArray(100) { it.toByte() }
        val file = temp.newFile("video.m4s").apply { writeBytes(data) }
        val server = MockWebServer()
        server.dispatcher = RangeDispatcher(data)
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, data.size.toLong()),
                urlCandidates = listOf(url),
                settings = downloadSettings(),
                delayProvider = {},
            )
            runBlocking { manager.download(file) {} }
            assertEquals(0, server.requestCount)
            assertArrayEquals(data, file.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun legacyPartialFileResumesWithRangeAndIfRange() {
        val data = ByteArray(4096) { (it * 7).toByte() }
        val partialLength = 1000
        val file = temp.newFile("video.m4s").apply {
            writeBytes(data.copyOfRange(0, partialLength))
        }
        val server = MockWebServer()
        server.dispatcher = RangeDispatcher(data, etag = "\"v1\"")
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, data.size.toLong()),
                urlCandidates = listOf(url),
                settings = downloadSettings(connections = 1, chunksPerConnection = 1),
                delayProvider = {},
            )
            runBlocking { manager.download(file) {} }
            assertArrayEquals(data, file.readBytes())

            val probe = server.takeRequest(1, TimeUnit.SECONDS)
            assertNotNull(probe)
            assertEquals("bytes=0-0", probe!!.getHeader("Range"))

            val resume = server.takeRequest(1, TimeUnit.SECONDS)
            assertNotNull(resume)
            assertEquals("bytes=$partialLength-${data.size - 1}", resume!!.getHeader("Range"))
            assertEquals("\"v1\"", resume.getHeader("If-Range"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun multiThreadDownloadProducesCompleteFile() {
        val data = ByteArray(64 * 1024) { (it % 251).toByte() }
        val file = File(temp.root, "video.m4s")
        val server = MockWebServer()
        server.dispatcher = RangeDispatcher(data)
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, data.size.toLong()),
                urlCandidates = listOf(url),
                settings = downloadSettings(connections = 4, chunksPerConnection = 4),
                delayProvider = {},
                minChunkSizeBytes = 1024L,
            )
            runBlocking { manager.download(file) {} }
            assertArrayEquals(data, file.readBytes())
            // 探测请求 + 多个分片请求
            assertTrue("分片下载应发出多个请求", server.requestCount > 4)
            assertFalse(
                File(file.parentFile, "video.m4s.download.json").exists(),
            )
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun noContentLengthFallsBackToSingleStream() {
        val data = "0123456789".repeat(100).toByteArray()
        val file = File(temp.root, "video.m4s")
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(200)
                    .setChunkedBody(String(data, Charsets.UTF_8), 128)
        }
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, 0L),
                urlCandidates = listOf(url),
                settings = downloadSettings(connections = 4, chunksPerConnection = 4),
                delayProvider = {},
                minChunkSizeBytes = 1024L,
            )
            runBlocking { manager.download(file) {} }
            assertArrayEquals(data, file.readBytes())
            assertEquals(data.size.toLong(), manager.downloadInfo.size)
            assertEquals(data.size.toLong(), manager.downloadInfo.progress)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun staleResumeMetadataRedownloadsFresh() {
        val data = ByteArray(512) { (it % 97).toByte() }
        val file = temp.newFile("video.m4s").apply {
            writeBytes(ByteArray(512) { 42 })
        }
        // 与远端大小不一致的旧断点元数据
        File(file.parentFile, "video.m4s.download.json").writeText(
            """{"totalSize":100,"segments":[{"start":0,"end":99,"downloaded":50}]}"""
        )
        val server = MockWebServer()
        server.dispatcher = RangeDispatcher(data)
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, 0L),
                urlCandidates = listOf(url),
                settings = downloadSettings(connections = 1, chunksPerConnection = 1),
                delayProvider = {},
                minChunkSizeBytes = 64L,
            )
            runBlocking { manager.download(file) {} }
            assertArrayEquals(data, file.readBytes())
            assertTrue(server.requestCount > 0)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun backupUrlIsUsedWhenPrimaryFails() {
        val data = ByteArray(2048) { (it % 31).toByte() }
        val primary = MockWebServer()
        primary.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(503)
        }
        val backup = MockWebServer()
        backup.dispatcher = RangeDispatcher(data)
        primary.start()
        backup.start()
        try {
            val primaryUrl = primary.url("/video").toString()
            val backupUrl = backup.url("/video").toString()
            val delays = mutableListOf<Long>()
            val manager = DownloadManager(
                downloadInfo = makeInfo(primaryUrl, data.size.toLong()),
                urlCandidates = listOf(primaryUrl, backupUrl),
                settings = downloadSettings(maxRetry = 1, connections = 1, chunksPerConnection = 1),
                delayProvider = { delays.add(it) },
            )
            val file = File(temp.root, "video.m4s")
            runBlocking { manager.download(file) {} }
            assertArrayEquals(data, file.readBytes())
            assertTrue(primary.requestCount > 0)
            assertTrue(backup.requestCount > 0)
            assertTrue(delays.isNotEmpty())
        } finally {
            primary.shutdown()
            backup.shutdown()
        }
    }

    @Test
    fun retriesExhaustedPropagateErrorAfterBackoff() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }
        server.start()
        try {
            val url = server.url("/video").toString()
            val delays = mutableListOf<Long>()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, 100L),
                urlCandidates = listOf(url),
                settings = downloadSettings(maxRetry = 2),
                delayProvider = { delays.add(it) },
            )
            val file = File(temp.root, "video.m4s")
            var failed = false
            runBlocking {
                try {
                    manager.download(file) {}
                } catch (e: IOException) {
                    failed = true
                }
            }
            assertTrue(failed)
            assertEquals(listOf(2000L, 4000L), delays)
            assertEquals(3, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cancelDuringRequestFailsAsPaused() {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setHeadersDelay(5, TimeUnit.SECONDS)
                    .setResponseCode(200)
                    .setBody("data")
        }
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, 100L),
                urlCandidates = listOf(url),
                settings = downloadSettings(),
                delayProvider = {},
            )
            val file = File(temp.root, "video.m4s")
            var paused = false
            runBlocking {
                val job = launch(Dispatchers.Default) {
                    try {
                        manager.download(file) {}
                    } catch (e: DownloadPausedException) {
                        paused = true
                    }
                }
                assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
                manager.cancel()
                withTimeout(5000) { job.join() }
            }
            assertTrue(paused)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ifRangeResponse200RestartsDownload() {
        val oldData = ByteArray(256) { 1 }
        val newData = ByteArray(256) { (it % 200).toByte() }
        val file = temp.newFile("video.m4s").apply {
            writeBytes(oldData.copyOfRange(0, 32))
        }
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range == "bytes=0-0") {
                    return rangeResponse(newData, 0, 0, etag = "\"v1\"")
                }
                if (request.getHeader("If-Range") != null) {
                    // 服务端发现资源已变化：忽略 Range 返回 200 全量
                    return MockResponse()
                        .setResponseCode(200)
                        .setHeader("ETag", "\"v1\"")
                        .setBody(Buffer().write(newData))
                }
                val matcher = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range ?: "")
                    ?: return MockResponse().setResponseCode(400)
                val start = matcher.groupValues[1].toLong()
                val end = matcher.groupValues[2].toLong()
                return rangeResponse(newData, start, end, etag = "\"v1\"")
            }
        }
        server.start()
        try {
            val url = server.url("/video").toString()
            val manager = DownloadManager(
                downloadInfo = makeInfo(url, newData.size.toLong()),
                urlCandidates = listOf(url),
                settings = downloadSettings(connections = 1, chunksPerConnection = 1),
                delayProvider = {},
            )
            runBlocking { manager.download(file) {} }
            assertArrayEquals(newData, file.readBytes())
            var sawIfRange = false
            while (true) {
                val request = server.takeRequest(100, TimeUnit.MILLISECONDS) ?: break
                if (request.getHeader("If-Range") != null) sawIfRange = true
            }
            assertTrue("应发送 If-Range 请求", sawIfRange)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun cmccHostForcesSingleConnection() {
        assertTrue(
            shouldForceSingleConnection(
                listOf("https://upos-sz-mirror-cmcc-cdn.bilivideo.com/foo.m4s")
            )
        )
        assertFalse(
            shouldForceSingleConnection(
                listOf("https://upos-sz-mirrorcos.bilivideo.com/foo.m4s")
            )
        )
    }

    @Test
    fun retryBackoffUsesExponentialWithCap() {
        assertEquals(2000L, retryBackoffMillis(0))
        assertEquals(4000L, retryBackoffMillis(1))
        assertEquals(8000L, retryBackoffMillis(2))
        assertEquals(16000L, retryBackoffMillis(3))
        assertEquals(16000L, retryBackoffMillis(10))
    }

    @Test
    fun retryWithBackoffRespectsBudget() {
        runBlocking {
            val delays = mutableListOf<Long>()
            var attempts = 0
            val result = retryWithBackoff(
                maxRetry = 2,
                delayProvider = { delays.add(it) },
            ) {
                attempts++
                if (attempts < 3) throw IOException("fail")
                "ok"
            }
            assertEquals("ok", result)
            assertEquals(3, attempts)
            assertEquals(listOf(2000L, 4000L), delays)
        }
    }

    @Test
    fun rateLimiterThrottlesByBytes() {
        runBlocking {
            var nowNanos = 0L
            val delays = mutableListOf<Long>()
            val limiter = DownloadRateLimiter(
                initialBytesPerSecond = 1000L,
                nanoTime = { nowNanos },
                delayFn = {
                    delays.add(it)
                    nowNanos += it * 1_000_000L
                },
            )
            limiter.throttle(500)
            limiter.throttle(500)
            limiter.throttle(500)
            assertEquals(listOf(500L, 500L), delays)
        }
    }

    private fun rangeResponse(
        data: ByteArray,
        start: Long,
        end: Long,
        etag: String? = null,
    ): MockResponse {
        if (start >= data.size) {
            return MockResponse()
                .setResponseCode(416)
                .setHeader("Content-Range", "bytes */${data.size}")
        }
        val endInclusive = minOf(end, data.size - 1L).toInt()
        val slice = data.copyOfRange(start.toInt(), endInclusive + 1)
        val builder = MockResponse()
            .setResponseCode(206)
            .setHeader("Content-Range", "bytes $start-$endInclusive/${data.size}")
            .setBody(Buffer().write(slice))
        if (etag != null) builder.setHeader("ETag", etag)
        return builder
    }

    private inner class RangeDispatcher(
        private val data: ByteArray,
        private val etag: String? = "\"etag\"",
    ) : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            val range = request.getHeader("Range")
            if (range != null) {
                val matcher = Regex("bytes=(\\d+)-(\\d+)").matchEntire(range)
                    ?: return MockResponse().setResponseCode(400)
                return rangeResponse(
                    data = data,
                    start = matcher.groupValues[1].toLong(),
                    end = matcher.groupValues[2].toLong(),
                    etag = etag,
                )
            }
            val builder = MockResponse()
                .setResponseCode(200)
                .setBody(Buffer().write(data))
            if (etag != null) builder.setHeader("ETag", etag)
            return builder
        }
    }
}
