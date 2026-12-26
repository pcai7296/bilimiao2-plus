package cn.a10miaomiao.bilimiao.compose.pages.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.a10miaomiao.bilimiao.compose.base.ComposePage
import cn.a10miaomiao.bilimiao.compose.common.diViewModel
import cn.a10miaomiao.bilimiao.compose.common.download.DownloadQualityOption
import cn.a10miaomiao.bilimiao.compose.common.download.DownloadQualityResolver
import cn.a10miaomiao.bilimiao.compose.common.localContentInsets
import cn.a10miaomiao.bilimiao.compose.common.mypage.PageConfig
import cn.a10miaomiao.bilimiao.compose.common.preference.ProvidePreferenceLocals
import cn.a10miaomiao.bilimiao.compose.common.preference.listPreference
import cn.a10miaomiao.bilimiao.compose.common.preference.preferenceCategory
import cn.a10miaomiao.bilimiao.compose.common.preference.rememberPreferenceFlow
import com.a10miaomiao.bilimiao.comm.datastore.SettingConstants
import com.a10miaomiao.bilimiao.comm.datastore.SettingPreferences
import com.a10miaomiao.bilimiao.comm.datastore.appDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
class DownloadSettingPage : ComposePage {

    @Composable
    override fun Content() {
        val viewModel: DownloadSettingPageViewModel = diViewModel { DownloadSettingPageViewModel() }
        DownloadSettingPageContent(viewModel)
    }
}

internal class DownloadSettingPageViewModel : ViewModel() {

    val qualityOptions = MutableStateFlow(emptyList<DownloadQualityOption>())
    val qualityLoading = MutableStateFlow(true)
    val qualityProbeFailed = MutableStateFlow(false)

    init {
        loadQualityOptions()
    }

    /**
     * 按当前登录态探测账号实际可下载的画质档位。
     */
    fun loadQualityOptions() {
        qualityLoading.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val probed = DownloadQualityResolver.probeLoginQualities()
                if (probed.isNotEmpty()) {
                    qualityOptions.value = listOf(DownloadQualityResolver.autoOption()) + probed
                    qualityProbeFailed.value = false
                } else {
                    qualityOptions.value = DownloadQualityResolver.staticOptions()
                    qualityProbeFailed.value = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                qualityOptions.value = DownloadQualityResolver.staticOptions()
                qualityProbeFailed.value = true
            } finally {
                qualityLoading.value = false
            }
        }
    }

    fun qualityText(quality: Int): String {
        if (quality == DownloadQualityResolver.AUTO_QUALITY) {
            return DownloadQualityResolver.autoOption().description
        }
        val option = qualityOptions.value.firstOrNull { it.quality == quality }
        if (option != null) return option.description
        return "${DownloadQualityResolver.labelOf(quality)}（当前不可用，下载时回退最高可用）"
    }
}

@Composable
private fun DownloadSettingPageContent(viewModel: DownloadSettingPageViewModel) {
    PageConfig(title = "下载设置")
    val windowInsets = localContentInsets()
    val dataStore = remember { appDataStore }
    val qualityOptions by viewModel.qualityOptions.collectAsState()
    val qualityProbeFailed by viewModel.qualityProbeFailed.collectAsState()

    ProvidePreferenceLocals(
        flow = rememberPreferenceFlow(dataStore)
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = windowInsets.leftDp.dp,
                    end = windowInsets.rightDp.dp,
                )
        ) {
            item("top") {
                Spacer(modifier = Modifier.height(windowInsets.topDp.dp))
            }
            preferenceCategory(
                key = "download_quality",
                title = { Text("下载画质") }
            )
            if (qualityOptions.isEmpty()) {
                item("quality_loading") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                        )
                        Text("正在探测当前账号可下载的画质档位…")
                    }
                }
            } else {
                listPreference(
                    key = SettingPreferences.DownloadDefaultQuality.name,
                    title = { Text("默认画质") },
                    summary = { value -> Text(viewModel.qualityText(value)) },
                    defaultValue = SettingConstants.DOWNLOAD_DEFAULT_QUALITY_DEFAULT,
                    values = qualityOptions.map { it.quality },
                    valueToText = { AnnotatedString(viewModel.qualityText(it)) },
                )
                item("quality_hint") {
                    Text(
                        text = if (qualityProbeFailed) {
                            "画质探测失败，已显示通用档位；下载时会按当前登录状态自动回退最高可用画质"
                        } else {
                            "档位由当前登录账号探测；退出登录或档位不可用时自动回退最高可用（免登录最高）画质"
                        },
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                        color = androidx.compose.material3.MaterialTheme.colorScheme.outline,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
            preferenceCategory(
                key = "download_queue",
                title = { Text("下载队列") }
            )
            listPreference(
                key = SettingPreferences.DownloadMaxConcurrentTasks.name,
                title = { Text("同时下载任务数") },
                summary = { Text("同时进行的视频/番剧任务数量") },
                defaultValue = SettingConstants.DOWNLOAD_MAX_CONCURRENT_TASKS_DEFAULT,
                values = listOf(1, 2, 3, 4),
                valueToText = { AnnotatedString("$it 个") },
            )
            listPreference(
                key = SettingPreferences.DownloadConnectionsPerTask.name,
                title = { Text("每任务连接数") },
                summary = { Text("单个文件同时下载的连接数，速度与流量消耗随之增加") },
                defaultValue = SettingConstants.DOWNLOAD_CONNECTIONS_DEFAULT,
                values = listOf(1, 2, 4, 6, 8, 12, 16),
                valueToText = { AnnotatedString("$it 个") },
            )
            listPreference(
                key = SettingPreferences.DownloadChunksPerConnection.name,
                title = { Text("每连接分片数") },
                summary = { Text("总片数 = 连接数 × 分片数，单片最小 8MB") },
                defaultValue = SettingConstants.DOWNLOAD_CHUNKS_PER_CONNECTION_DEFAULT,
                values = listOf(1, 2, 4, 8),
                valueToText = { AnnotatedString("$it 片") },
            )
            listPreference(
                key = SettingPreferences.DownloadMaxRetry.name,
                title = { Text("失败重试次数") },
                summary = { Text("主线路失败后轮换备用线路并指数退避重试") },
                defaultValue = SettingConstants.DOWNLOAD_MAX_RETRY_DEFAULT,
                values = listOf(0, 1, 2, 3, 5, 8, 10),
                valueToText = { AnnotatedString("$it 次") },
            )

            preferenceCategory(
                key = "download_speed",
                title = { Text("下载限速") }
            )
            listPreference(
                key = SettingPreferences.DownloadSpeedLimitKbps.name,
                title = { Text("下载限速") },
                summary = { Text("所有下载任务共享，0 表示不限速") },
                defaultValue = SettingConstants.DOWNLOAD_SPEED_LIMIT_DEFAULT,
                values = listOf(0, 256, 512, 1024, 2048, 4096, 8192, 16384),
                valueToText = {
                    if (it == 0) {
                        AnnotatedString("不限速")
                    } else if (it >= 1024) {
                        AnnotatedString("${it / 1024} MB/s")
                    } else {
                        AnnotatedString("$it KB/s")
                    }
                },
            )
            item("bottom") {
                Spacer(modifier = Modifier.height(windowInsets.bottom))
            }
        }
    }
}
