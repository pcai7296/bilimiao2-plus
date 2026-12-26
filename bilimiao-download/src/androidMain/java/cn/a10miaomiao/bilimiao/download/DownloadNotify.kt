package cn.a10miaomiao.bilimiao.download

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import android.content.pm.ServiceInfo
import cn.a10miaomiao.bilimiao.download.entry.CurrentDownloadInfo

/**
 * Android 下载通知与前台服务控制。
 *
 * - 有活动任务时以前台服务（dataSync）形式运行，通知显示汇总进度与「暂停全部」；
 * - 全部暂停但仍有未完成任务时，保留一个可「继续全部」的普通通知；
 * - 全部完成后移除控制通知。
 */
class DownloadNotify(
    private val service: DownloadService,
) : DownloadNotifier {

    private val handler = Handler(Looper.getMainLooper())
    private val notificationManager =
        service.getSystemService(android.content.Context.NOTIFICATION_SERVICE) as NotificationManager

    private val channelId = "cn.a10miaomiao.bilimiao.download.DownloadNotify.control"
    private var isForeground = false

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "下载",
                NotificationManager.IMPORTANCE_DEFAULT,
            )
            channel.description = "下载进度与暂停/继续控制"
            notificationManager.createNotificationChannel(channel)
        }
    }

    override fun notifyTasks(active: List<CurrentDownloadInfo>, hasUnfinished: Boolean) {
        val activeSnapshot = active.map { it.copy() }
        handler.post {
            if (activeSnapshot.isNotEmpty()) {
                val notification = buildProgressNotification(activeSnapshot)
                if (!isForeground) {
                    try {
                        ServiceCompat.startForeground(
                            service,
                            CONTROL_NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
                        )
                        isForeground = true
                    } catch (e: Exception) {
                        // 例如后台启动前台服务受限，此时仍尽量显示普通通知，避免服务崩溃
                        e.printStackTrace()
                        notificationManager.notify(CONTROL_NOTIFICATION_ID, notification)
                    }
                } else {
                    notificationManager.notify(CONTROL_NOTIFICATION_ID, notification)
                }
            } else {
                if (isForeground) {
                    ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
                    isForeground = false
                }
                if (hasUnfinished) {
                    notificationManager.notify(CONTROL_NOTIFICATION_ID, buildPausedNotification())
                } else {
                    notificationManager.cancel(CONTROL_NOTIFICATION_ID)
                }
            }
        }
    }

    override fun showCompletedStatusNotify(info: CurrentDownloadInfo) {
        val snapshot = info.copy()
        handler.post {
            val builder = baseNotification(
                title = snapshot.name,
                text = "下载完成",
                detailPath = snapshot.parentDirPath,
            ).setSmallIcon(R.drawable.ic_baseline_file_download_done_24)
                .setAutoCancel(true)
            notificationManager.notify(taskNotificationId(snapshot.taskId), builder.build())
        }
    }

    override fun showErrorStatusNotify(info: CurrentDownloadInfo) {
        val snapshot = info.copy()
        handler.post {
            val builder = baseNotification(
                title = snapshot.name,
                text = "下载出错",
                detailPath = snapshot.parentDirPath,
            ).setSmallIcon(R.drawable.ic_baseline_error_24)
                .setAutoCancel(true)
            notificationManager.notify(taskNotificationId(snapshot.taskId), builder.build())
        }
    }

    override fun cancel() {
        handler.post {
            if (isForeground) {
                ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
                isForeground = false
            }
            notificationManager.cancel(CONTROL_NOTIFICATION_ID)
        }
    }

    private fun buildProgressNotification(active: List<CurrentDownloadInfo>): android.app.Notification {
        val totalSize = active.sumOf { it.size }
        val totalProgress = active.sumOf { it.progress }
        val permille = if (totalSize > 0L) {
            ((totalProgress.coerceAtLeast(0L) * 1000L) / totalSize).toInt().coerceIn(0, 1000)
        } else {
            0
        }
        val percentText = if (totalSize > 0L) {
            "${permille / 10}.${permille % 10}%"
        } else {
            "准备中"
        }
        val title = if (active.size == 1) {
            active[0].name
        } else {
            "正在下载 ${active.size} 个任务"
        }
        val text = if (active.size == 1) {
            active[0].statusText
        } else {
            "总进度 $percentText"
        }
        val builder = baseNotification(
            title = title,
            text = text,
            detailPath = active[0].parentDirPath,
        ).setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(1000, permille, totalSize <= 0L)
            .addAction(
                android.R.drawable.ic_media_pause,
                "暂停全部",
                serviceActionIntent(DownloadService.ACTION_PAUSE_ALL),
            )
        return builder.build()
    }

    private fun buildPausedNotification(): android.app.Notification {
        return baseNotification(
            title = "下载已暂停",
            text = "点击继续全部任务，或打开下载列表查看",
            detailPath = null,
        ).setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setOngoing(false)
            .addAction(
                android.R.drawable.ic_media_play,
                "继续全部",
                serviceActionIntent(DownloadService.ACTION_RESUME_ALL),
            )
            .build()
    }

    private fun baseNotification(
        title: String,
        text: String,
        detailPath: String?,
    ): NotificationCompat.Builder {
        val pageUrl = if (detailPath.isNullOrBlank()) {
            "download/list"
        } else {
            "download/detail?path=$detailPath"
        }
        val uri = Uri.parse("bilimiao://compose?url=${Uri.encode(pageUrl)}")
        val intent = Intent(Intent.ACTION_VIEW).apply { data = uri }
        val pendingIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.getActivity(service, 0, intent, PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getActivity(service, 0, intent, 0)
        }
        return NotificationCompat.Builder(service, channelId)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
    }

    private fun serviceActionIntent(action: String): PendingIntent {
        val intent = Intent(service, DownloadService::class.java).setAction(action)
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val requestCode = action.hashCode()
        return PendingIntent.getService(service, requestCode, intent, flags)
    }

    private fun taskNotificationId(taskId: Long): Int {
        return CONTROL_NOTIFICATION_ID + 1 + (taskId % 1000L).toInt()
    }

    companion object {
        const val CONTROL_NOTIFICATION_ID = 10000
    }
}
