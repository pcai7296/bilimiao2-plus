package com.a10miaomiao.bilimiao.comm.datastore

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

expect val appDataStore: DataStore<Preferences>

inline fun SettingPreferences.launch(
    scope: CoroutineScope,
    context: CoroutineContext = EmptyCoroutineContext,
    start: CoroutineStart = CoroutineStart.DEFAULT,
    crossinline block: suspend SettingPreferences.() -> Unit
) = scope.launch(context, start) {
    block()
}

suspend fun SettingPreferences.editPreferences(
    transform: suspend SettingPreferences.(MutablePreferences) -> Unit
) {
    appDataStore.edit {
        transform(it)
    }
}

suspend fun SettingPreferences.readPreferences(
    block: suspend SettingPreferences.(Preferences) -> Unit
) {
    val preferences = appDataStore.data.first()
    block(preferences)
}

suspend fun <T> SettingPreferences.mapPreferences(
    block: suspend SettingPreferences.(Preferences) -> T
): T {
    val preferences = appDataStore.data.first()
    return block(preferences)
}

object SettingPreferences {

    /**
     * General
     */
    val IsBestRegion = booleanPreferencesKey("is_best_region")
    val IsLockScreenOrientationPortrait = booleanPreferencesKey("is_lock_screen_orientation_portrait")
    val IsAutoCheckVersion = booleanPreferencesKey("is_auto_check_version")
    val IgnoreUpdateVersionCode = longPreferencesKey("ignore_update_version_code")

    /**
     * Home
     */
    val HomeRecommendShow = booleanPreferencesKey("home_recommend_show")
    val HomePopularShow = booleanPreferencesKey("home_popular_show")
    val HomePopularCarryToken = booleanPreferencesKey("home_popular_carry_token")
    val HomeRecommendListStyle = intPreferencesKey("home_recommend_list_style")
    val HomeEntryView = intPreferencesKey("home_entry_view")

    /**
     * Theme
     */
    val ThemeColor = longPreferencesKey("theme_color")
    val ThemeType = intPreferencesKey("theme_type")
    val ThemeDarkMode = intPreferencesKey("theme_dark_mode")
    val ThemeAppBarType = intPreferencesKey("theme_app_bar_type")

    /**
     * Player
     */
    // 视频解码器（编码流）选择：自动 / AVC / HEVC / AV1，取值见 SettingConstants
    val PlayerDecoder = intPreferencesKey("player_decoder")
    val PlayerQuality = intPreferencesKey("player_quality")
    val PlayerSpeed = floatPreferencesKey("player_speed")
    val PlayerScreenType = intPreferencesKey("player_screen_type")
    val PlayerFnval = intPreferencesKey("player_fnval")
    val PlayerBackground = booleanPreferencesKey("player_background")
    val PlayerProxy = stringPreferencesKey("player_proxy")
    val PlayerSmartSourceMode = intPreferencesKey("player_smart_source_mode")
    // 各条线路的实测速度分（JSON：{更新时间, {host: Mbps}}），见 SmartSourceSelector
    val PlayerSourceHostScores = stringPreferencesKey("player_source_host_scores")
    // 「区域限制」里手动指定的 upos 视频服务器 host
    val PlayerUposHost = stringPreferencesKey("player_upos_host")
    val PlayerOpenMode = intPreferencesKey("player_open_mode")
    val PlayerOrder = intPreferencesKey("player_order")
    val PlayerOrderRandom = booleanPreferencesKey("player_order_random")
    val PlayerNotification = booleanPreferencesKey("player_notification")
    // 播放器全屏形态：安卓端为屏幕方向，桌面端为铺满屏幕/铺满窗口（两端取值域不重叠）
    val PlayerFullMode = intPreferencesKey("player_full_mode")
    val PlayerBottomProgressBarShow = intPreferencesKey("player_bottom_progress_bar_show")
    val PlayerSpeedValues = stringSetPreferencesKey("player_speed_values")
    val PlayerAudioFocus = booleanPreferencesKey("player_audio_focus")
    val PlayerSubtitleShow = booleanPreferencesKey("player_subtitle_show")
    val PlayerAiSubtitleShow = booleanPreferencesKey("player_ai_subtitle_show")
    // 播放器按钮显隐（关闭入口开关后，对应按钮不再渲染）
    val PlayerDanmakuButtonShow = booleanPreferencesKey("player_danmaku_button_show")
    val PlayerSubtitleButtonShow = booleanPreferencesKey("player_subtitle_button_show")
    val PlayerGestureLockButtonShow = booleanPreferencesKey("player_gesture_lock_button_show")
    // CC 字幕字号（sp）
    val PlayerSubtitleFontSize = intPreferencesKey("player_subtitle_font_size")
    // CC 字幕距画面底部的距离（dp），仅控制器隐藏时生效（控制器显示时字幕避让到底栏上方）
    val PlayerSubtitleBottomMargin = intPreferencesKey("player_subtitle_bottom_margin")
    // CC 字幕字号单位：0 = 固定值（sp），1 = 按画面短边 min(宽, 高) 百分比，取值见 SettingConstants
    val PlayerSubtitleFontSizeUnitMode = intPreferencesKey("player_subtitle_font_size_unit_mode")
    // CC 字幕字号相对画面短边 min(宽, 高) 的比例（0.045 表示 4.5%），仅字号单位为百分比时生效
    val PlayerSubtitleFontSizePercent = floatPreferencesKey("player_subtitle_font_size_percent")
    // CC 字幕距底部距离单位：0 = 固定值（dp），1 = 按画面高度百分比，取值见 SettingConstants
    val PlayerSubtitleBottomMarginUnitMode = intPreferencesKey("player_subtitle_bottom_margin_unit_mode")
    // CC 字幕距底部距离相对画面高度的比例（0.035 表示 3.5%），仅距底单位使用百分比时生效
    val PlayerSubtitleBottomMarginPercent = floatPreferencesKey("player_subtitle_bottom_margin_percent")
    val PlayerSmallShowArea = intPreferencesKey("player_small_show_area")
    val PlayerHoldShowArea = intPreferencesKey("player_hold_show_area")
    val PlayerSmallDraggable = booleanPreferencesKey("player_small_draggable")
    val PlayerAutoStopDuration = intPreferencesKey("player_auto_stop_duration")
    // 自由悬浮播放窗口的几何状态（px，按设备密度存储，恢复时由布局再 clamp）
    val PlayerFloatingWidthPx = floatPreferencesKey("player_floating_width_px")
    val PlayerFloatingHeightPx = floatPreferencesKey("player_floating_height_px")
    val PlayerFloatingOffsetXPx = floatPreferencesKey("player_floating_offset_x_px")
    val PlayerFloatingOffsetYPx = floatPreferencesKey("player_floating_offset_y_px")

    /**
     * 列表过滤
     */
    // 视频时长过滤（分钟，0 表示不限制）
    val FilterDurationMinMinutes = intPreferencesKey("filter_duration_min_minutes")
    val FilterDurationMaxMinutes = intPreferencesKey("filter_duration_max_minutes")

    /**
     * Download
     */
    // 同时下载的任务数
    val DownloadMaxConcurrentTasks = intPreferencesKey("download_max_concurrent_tasks")
    // 每个文件的最大连接数（并行分片数上限）
    val DownloadConnectionsPerTask = intPreferencesKey("download_connections_per_task")
    // 每个连接分到的分片数，总片数 = 连接数 * 每连接分片数
    val DownloadChunksPerConnection = intPreferencesKey("download_chunks_per_connection")
    // 失败后的额外重试次数
    val DownloadMaxRetry = intPreferencesKey("download_max_retry")
    // 限速（KB/s），0 表示不限速
    val DownloadSpeedLimitKbps = intPreferencesKey("download_speed_limit_kbps")
    // 默认下载画质（B站 qn 值），0 表示自动选择最高可用画质
    val DownloadDefaultQuality = intPreferencesKey("download_default_quality")

    /**
     * Danmaku
     */
    val DanmakuEnable = booleanPreferencesKey("danmaku_enable")
    val DanmakuSysFont = booleanPreferencesKey("danmaku_sys_font")
    val DanmakuTimeSync = booleanPreferencesKey("danmaku_time_sync")
    val DanmakuDefault = Danmaku("default")
    val DanmakuSmallMode = Danmaku("small")
    val DanmakuFullMode = Danmaku("full")
    val DanmakuPipMode = Danmaku("pip")

    class Danmaku(val name: String) {
        val enable = booleanPreferencesKey("${name}_danmaku_enable")
        val show = booleanPreferencesKey("${name}_danmaku_show")
        val r2lShow = booleanPreferencesKey("${name}_danmaku_r2l_show")
        val ftShow = booleanPreferencesKey("${name}_danmaku_ft_show")
        val fbShow = booleanPreferencesKey("${name}_danmaku_fb_show")
        val specialShow = booleanPreferencesKey("${name}_danmaku_special_show")
        val fontSize = floatPreferencesKey("${name}_danmaku_fontsize")
        val opacity = floatPreferencesKey("${name}_danmaku_opacity")
        val speed = floatPreferencesKey("${name}_danmaku_speed")
        val maxLines = intPreferencesKey("${name}_danmaku_max_lines")
        val r2lMaxLine = intPreferencesKey("${name}_danmaku_r2l_max_line")
        val ftMaxLine = intPreferencesKey("${name}_danmaku_ft_max_line")
        val fbMaxLine = intPreferencesKey("${name}_danmaku_fb_max_line")
    }
}
