package cn.a10miaomiao.bilimiao.compose.pages.setting

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import cn.a10miaomiao.bilimiao.compose.base.ComposePage
import cn.a10miaomiao.bilimiao.compose.common.localContentInsets
import cn.a10miaomiao.bilimiao.compose.common.mypage.PageConfig
import cn.a10miaomiao.bilimiao.compose.common.preference.ProvidePreferenceLocals
import cn.a10miaomiao.bilimiao.compose.common.preference.listPreference
import cn.a10miaomiao.bilimiao.compose.common.preference.preferenceCategory
import cn.a10miaomiao.bilimiao.compose.common.preference.rememberPreferenceFlow
import com.a10miaomiao.bilimiao.comm.datastore.SettingConstants
import com.a10miaomiao.bilimiao.comm.datastore.SettingPreferences
import com.a10miaomiao.bilimiao.comm.datastore.appDataStore
import kotlinx.serialization.Serializable

@Serializable
class DownloadSettingPage : ComposePage {

    @Composable
    override fun Content() {
        DownloadSettingPageContent()
    }
}

@Composable
private fun DownloadSettingPageContent() {
    PageConfig(title = "下载设置")
    val windowInsets = localContentInsets()
    val dataStore = remember { appDataStore }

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
