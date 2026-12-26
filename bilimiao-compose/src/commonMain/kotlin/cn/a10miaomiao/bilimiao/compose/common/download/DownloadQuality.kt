package cn.a10miaomiao.bilimiao.compose.common.download

import com.a10miaomiao.bilimiao.comm.apis.PlayerAPI
import com.a10miaomiao.bilimiao.comm.datastore.SettingConstants
import com.a10miaomiao.bilimiao.comm.datastore.SettingPreferences
import com.a10miaomiao.bilimiao.comm.datastore.mapPreferences
import com.a10miaomiao.bilimiao.comm.network.BiliApiService
import com.a10miaomiao.bilimiao.comm.platform.PlatformProviders
import kotlinx.coroutines.CancellationException

/** 下载画质档位。 */
data class DownloadQualityOption(
    val quality: Int,
    val description: String,
)

/** 一次画质解析结果。 */
data class ResolvedDownloadQuality(
    val quality: Int,
    val description: String,
    val options: List<DownloadQualityOption>,
    /** 请求的默认画质不可用时的原画质，可用于提示用户已自动回退。 */
    val fallbackFrom: Int? = null,
)

/**
 * 下载画质解析与探测。
 *
 * 说明：B站的 `accept_quality` 只表示视频理论上支持的档位，未登录/非大会员并不一定能真正拿到；
 * 真正可用的档位以 playurl 返回的 DASH 流列表为准。这里统一用 DASH 流列表做登录态探测，
 * 以避免退出登录后仍选中了不可下载的高画质。
 */
object DownloadQualityResolver {
    const val AUTO_QUALITY = 0

    /**
     * 设置页探测画质使用的公开 8K 视频：BV1iG4y1H7EN。
     * 用固定高规格视频探测，才能覆盖账号被允许的最高档位。
     */
    private const val PROBE_AID = "816322998"
    private const val PROBE_CID = "853528916"
    private const val MAX_QUALITY = 127

    /** 未登录免费上限：1080P（TV 接口匿名可拿到 1080P）。 */
    private const val FREE_MAX_QUALITY = 80

    private val QUALITY_LABELS = linkedMapOf(
        127 to "8K 超高清",
        126 to "杜比视界",
        125 to "HDR 真彩",
        120 to "4K 超高清",
        116 to "1080P 60帧",
        112 to "1080P 高码率",
        80 to "1080P 高清",
        74 to "720P 60帧",
        64 to "720P 准高清",
        32 to "480P 标清",
        16 to "360P 流畅",
        6 to "240P 极速",
    )

    private val STATIC_QUALITIES = listOf(127, 126, 125, 120, 116, 112, 80, 74, 64, 32, 16, 6)

    fun autoOption(): DownloadQualityOption =
        DownloadQualityOption(AUTO_QUALITY, "自动（最高可用）")

    fun labelOf(quality: Int): String =
        if (quality == AUTO_QUALITY) autoOption().description
        else QUALITY_LABELS[quality] ?: "画质 $quality"

    /** 画质探测失败时的通用档位列表。 */
    fun staticOptions(): List<DownloadQualityOption> =
        listOf(autoOption()) + STATIC_QUALITIES.map {
            DownloadQualityOption(it, labelOf(it))
        }

    suspend fun getPreferredQuality(): Int = SettingPreferences.mapPreferences {
        it[SettingPreferences.DownloadDefaultQuality]
            ?: SettingConstants.DOWNLOAD_DEFAULT_QUALITY_DEFAULT
    }

    /**
     * 用当前登录态探测账号可下载的画质档位。
     */
    suspend fun probeLoginQualities(): List<DownloadQualityOption> =
        mergeOptions(fetchVideoPlayurls(PROBE_AID, PROBE_CID))

    suspend fun resolveVideoQuality(
        aid: String,
        cid: String,
        preferredQuality: Int,
    ): ResolvedDownloadQuality {
        val results = fetchVideoPlayurls(aid, cid)
        val options = mergeOptions(results)
        return resolveFromOptions(
            options = options,
            preferredQuality = preferredQuality,
            fallbackQualities = results.mapNotNull { it.quality.takeIf { q -> q > 0 } },
        )
    }

    suspend fun resolveBangumiQuality(
        epId: String,
        cid: String,
        preferredQuality: Int,
    ): ResolvedDownloadQuality {
        val res = BiliApiService.playerAPI.getBangumiUrl(
            epid = epId,
            cid = cid,
            qn = MAX_QUALITY,
            fnval = 4048,
        )
        return resolveFrom(res, preferredQuality)
    }

    private fun resolveFrom(
        res: PlayerAPI.PlayurlData,
        preferredQuality: Int,
    ): ResolvedDownloadQuality {
        return resolveFromOptions(
            options = buildOptions(res),
            preferredQuality = preferredQuality,
            fallbackQualities = listOfNotNull(res.quality.takeIf { it > 0 }),
        )
    }

    private fun resolveFromOptions(
        options: List<DownloadQualityOption>,
        preferredQuality: Int,
        fallbackQualities: List<Int>,
    ): ResolvedDownloadQuality {
        val available = options.map { it.quality }
        val selected = when {
            preferredQuality > AUTO_QUALITY && preferredQuality in available -> preferredQuality
            available.isNotEmpty() -> available.first()
            fallbackQualities.isNotEmpty() -> fallbackQualities.first()
            else -> 64
        }
        val description = options.firstOrNull { it.quality == selected }?.description
            ?: labelOf(selected)
        return ResolvedDownloadQuality(
            quality = selected,
            description = description,
            options = options,
            fallbackFrom = if (preferredQuality > AUTO_QUALITY && selected != preferredQuality) {
                preferredQuality
            } else {
                null
            },
        )
    }

    /**
     * APP 接口负责账号登录态下的高档位，TV 接口负责免登录时的 1080P 上限。
     * 两者合并取并集，任一失败不影响另一个；都失败才抛错。
     */
    private suspend fun fetchVideoPlayurls(
        aid: String,
        cid: String,
    ): List<PlayerAPI.PlayurlData> {
        val results = mutableListOf<PlayerAPI.PlayurlData>()
        var lastError: Throwable? = null
        try {
            results.add(
                BiliApiService.playerAPI.getVideoPalyUrl(
                    avid = aid,
                    cid = cid,
                    quality = MAX_QUALITY,
                    fnval = 4048,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
        }
        try {
            results.add(
                BiliApiService.playerAPI.getVideoTvPlayUrl(
                    avid = aid,
                    cid = cid,
                    quality = MAX_QUALITY,
                    fnval = 4048,
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            lastError = e
        }
        if (results.isEmpty()) {
            throw lastError ?: IllegalStateException("获取可用画质失败")
        }
        return results
    }

    private fun mergeOptions(results: List<PlayerAPI.PlayurlData>): List<DownloadQualityOption> {
        val descriptions = mutableMapOf<Int, String>()
        results.forEach { descriptions.putAll(buildDescriptionMap(it)) }
        val actual = results
            .flatMap { actualDashQualities(it) }
            .distinct()
            .sortedDescending()
        val fallback = results
            .flatMap { res -> res.accept_quality.filter { it > 0 } }
            .distinct()
            .sortedDescending()
        val rawQualities = when {
            actual.isNotEmpty() -> actual
            fallback.isNotEmpty() -> fallback
            else -> results.mapNotNull { it.quality.takeIf { q -> q > 0 } }
        }
        return freeCapQualities(rawQualities).map {
            DownloadQualityOption(it, descriptions[it] ?: labelOf(it))
        }
    }

    private fun actualDashQualities(res: PlayerAPI.PlayurlData): List<Int> =
        res.dash?.video
            ?.map { it.id }
            ?.filter { it > 0 }
            ?.distinct()
            ?.sortedDescending()
            .orEmpty()

    private fun buildOptions(res: PlayerAPI.PlayurlData): List<DownloadQualityOption> {
        val descriptions = buildDescriptionMap(res)
        val actual = actualDashQualities(res)
        val qualities = if (actual.isNotEmpty()) {
            actual
        } else {
            res.accept_quality
                .filter { it > 0 }
                .distinct()
                .sortedDescending()
                .ifEmpty { listOfNotNull(res.quality.takeIf { it > 0 }) }
        }
        return freeCapQualities(qualities).map {
            DownloadQualityOption(it, descriptions[it] ?: labelOf(it))
        }
    }

    private fun isLoggedIn(): Boolean {
        val cookie = PlatformProviders.cookieProvider.getCookie("https://api.bilibili.com/")
        return cookie.contains("SESSDATA=", ignoreCase = true)
    }

    private fun freeCapQualities(qualities: List<Int>): List<Int> {
        if (isLoggedIn()) return qualities
        return qualities.filter { it <= FREE_MAX_QUALITY }
    }

    private fun buildDescriptionMap(res: PlayerAPI.PlayurlData): Map<Int, String> {
        val result = mutableMapOf<Int, String>()
        res.accept_quality.zip(res.accept_description).forEach { (quality, description) ->
            if (quality > 0 && description.isNotBlank()) {
                result[quality] = description
            }
        }
        res.support_formats.forEach { format ->
            val description = format.new_description
                .ifBlank { format.display_desc }
                .ifBlank { format.format }
            if (format.quality > 0 && description.isNotBlank()) {
                result[format.quality] = description
            }
        }
        return result
    }
}
