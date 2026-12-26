package com.a10miaomiao.bilimiao.comm.datastore

import androidx.datastore.preferences.core.Preferences

/**
 * 下载相关的用户设置。
 *
 * 设置键定义在 [SettingPreferences]，默认值与取值范围定义在 [SettingConstants]。
 */
data class DownloadSettings(
    val maxConcurrentTasks: Int = SettingConstants.DOWNLOAD_MAX_CONCURRENT_TASKS_DEFAULT,
    val connectionsPerTask: Int = SettingConstants.DOWNLOAD_CONNECTIONS_DEFAULT,
    val chunksPerConnection: Int = SettingConstants.DOWNLOAD_CHUNKS_PER_CONNECTION_DEFAULT,
    val maxRetry: Int = SettingConstants.DOWNLOAD_MAX_RETRY_DEFAULT,
    val speedLimitKbps: Int = SettingConstants.DOWNLOAD_SPEED_LIMIT_DEFAULT,
) {
    /** 限速值（字节/秒），0 表示不限速。 */
    val speedLimitBytesPerSecond: Long
        get() = if (speedLimitKbps <= 0) 0L else speedLimitKbps.toLong() * 1024L

    /** 规范化取值，防止损坏的偏好值导致异常。 */
    fun normalized(): DownloadSettings = copy(
        maxConcurrentTasks = maxConcurrentTasks.coerceIn(
            SettingConstants.DOWNLOAD_MAX_CONCURRENT_TASKS_MIN,
            SettingConstants.DOWNLOAD_MAX_CONCURRENT_TASKS_MAX,
        ),
        connectionsPerTask = connectionsPerTask.coerceIn(
            SettingConstants.DOWNLOAD_CONNECTIONS_MIN,
            SettingConstants.DOWNLOAD_CONNECTIONS_MAX,
        ),
        chunksPerConnection = chunksPerConnection.coerceIn(
            SettingConstants.DOWNLOAD_CHUNKS_PER_CONNECTION_MIN,
            SettingConstants.DOWNLOAD_CHUNKS_PER_CONNECTION_MAX,
        ),
        maxRetry = maxRetry.coerceIn(
            SettingConstants.DOWNLOAD_MAX_RETRY_MIN,
            SettingConstants.DOWNLOAD_MAX_RETRY_MAX,
        ),
        speedLimitKbps = speedLimitKbps.coerceIn(0, SettingConstants.DOWNLOAD_SPEED_LIMIT_MAX),
    )

    companion object {
        fun fromPreferences(preferences: Preferences): DownloadSettings = DownloadSettings(
            maxConcurrentTasks = preferences[SettingPreferences.DownloadMaxConcurrentTasks]
                ?: SettingConstants.DOWNLOAD_MAX_CONCURRENT_TASKS_DEFAULT,
            connectionsPerTask = preferences[SettingPreferences.DownloadConnectionsPerTask]
                ?: SettingConstants.DOWNLOAD_CONNECTIONS_DEFAULT,
            chunksPerConnection = preferences[SettingPreferences.DownloadChunksPerConnection]
                ?: SettingConstants.DOWNLOAD_CHUNKS_PER_CONNECTION_DEFAULT,
            maxRetry = preferences[SettingPreferences.DownloadMaxRetry]
                ?: SettingConstants.DOWNLOAD_MAX_RETRY_DEFAULT,
            speedLimitKbps = preferences[SettingPreferences.DownloadSpeedLimitKbps]
                ?: SettingConstants.DOWNLOAD_SPEED_LIMIT_DEFAULT,
        ).normalized()
    }
}
