package cn.a10miaomiao.bilimiao.compose.pages.filter.content

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cn.a10miaomiao.bilimiao.compose.common.preference.ProvidePreferenceLocals
import cn.a10miaomiao.bilimiao.compose.common.preference.rememberPreferenceFlow
import cn.a10miaomiao.bilimiao.compose.components.preference.sliderIntPreference
import com.a10miaomiao.bilimiao.comm.datastore.SettingPreferences
import com.a10miaomiao.bilimiao.comm.datastore.appDataStore

/**
 * 视频时长过滤设置（单位分钟，0 表示不限制）。
 */
@Composable
fun FilterDurationContent() {
    val dataStore = remember { appDataStore }
    ProvidePreferenceLocals(
        flow = rememberPreferenceFlow(dataStore)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize()
        ) {
            item(key = "filter_duration_tip") {
                Text(
                    text = "时长过滤作用于首页推荐/热门、排行榜、时光机和搜索结果；设为 0 表示不限制。",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
            sliderIntPreference(
                // 可接受的最短时长：小于该值的视频会被屏蔽
                key = SettingPreferences.FilterDurationMinMinutes.name,
                defaultValue = 0,
                title = {
                    Text("屏蔽时长小于")
                },
                valueRange = 0..180,
                valueSteps = 179,
                summary = {
                    Text("例如设为 5，则 5 分钟以内的短视频会被隐藏")
                },
                valueText = {
                    if (it == 0) {
                        Text("不限制")
                    } else {
                        Text("${it} 分钟")
                    }
                }
            )
            sliderIntPreference(
                // 可接受的最长时长：大于该值的视频会被屏蔽
                key = SettingPreferences.FilterDurationMaxMinutes.name,
                defaultValue = 0,
                title = {
                    Text("屏蔽时长大于")
                },
                valueRange = 0..180,
                valueSteps = 179,
                summary = {
                    Text("例如设为 30，则 30 分钟以上的长视频会被隐藏")
                },
                valueText = {
                    if (it == 0) {
                        Text("不限制")
                    } else {
                        Text("${it} 分钟")
                    }
                }
            )
        }
    }
}
