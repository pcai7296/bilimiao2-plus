package cn.a10miaomiao.bilimiao.download

import kotlinx.serialization.Serializable

/**
 * 分片下载的断点续传元数据，保存在 `<目标文件>.download.json`。
 */
@Serializable
internal data class DownloadResumeInfo(
    val totalSize: Long,
    val etag: String? = null,
    val lastModified: String? = null,
    val segments: List<DownloadSegmentProgress> = emptyList(),
)

@Serializable
internal data class DownloadSegmentProgress(
    val start: Long,
    val end: Long,
    val downloaded: Long = 0L,
) {
    val length: Long get() = end - start + 1

    val isComplete: Boolean get() = downloaded >= length
}
