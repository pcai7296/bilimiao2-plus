package cn.a10miaomiao.bilimiao.download

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import kotlin.coroutines.CoroutineContext

class DownloadService : Service(), CoroutineScope {
    companion object {
        const val ACTION_PAUSE_ALL = "cn.a10miaomiao.bilimiao.download.action.PAUSE_ALL"
        const val ACTION_RESUME_ALL = "cn.a10miaomiao.bilimiao.download.action.RESUME_ALL"

        @Volatile
        private var _instance: DownloadService? = null

        val instance get() = _instance

        fun startService(context: Context): Boolean {
            return try {
                val intent = Intent(context, DownloadService::class.java)
                context.startService(intent)
                true
            } catch (e: Exception) {
                e.printStackTrace()
                false
            }
        }
    }

    private var job: Job = Job()
    override val coroutineContext: CoroutineContext
        get() = Dispatchers.IO + job

    private val _core by lazy {
        object : BaseDownloadService(this@DownloadService) {
            override val notifier = DownloadNotify(this@DownloadService)
            override val downloadPathProvider = object : DownloadPathProvider {
                override val downloadPath: String
                    get() = this@DownloadService.externalDownloadPath
            }
        }
    }

    val downloadListFlow get() = _core.downloadListFlow
    val downloadListVersion get() = _core.downloadListVersion
    val downloadStates get() = _core.downloadStates
    val isReady get() = _core.isReady
    val downloadList get() = _core.downloadList

    fun createDownload(entry: cn.a10miaomiao.bilimiao.download.entry.BiliDownloadEntryInfo) =
        _core.createDownload(entry)

    fun startDownload(entryDirPath: String) = _core.startDownload(entryDirPath)
    fun cancelDownload(taskId: Long) = _core.cancelDownload(taskId)
    fun deleteDownload(pageDirPath: String, entryDirPath: String) =
        _core.deleteDownload(pageDirPath, entryDirPath)
    fun pauseAll() = _core.pauseAll()
    fun resumeAll() = _core.resumeAll()
    fun getDownloadPath(): String = _core.getDownloadPath()

    override fun onCreate() {
        super.onCreate()
        job = Job()
        _instance = this
        _core.initialize()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> _core.pauseAll()
            ACTION_RESUME_ALL -> _core.resumeAll()
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15 起 dataSync 前台服务 24 小时内累计运行 6 小时后会触发超时回调。
     * 此时暂停全部任务并退出前台/服务，用户回到应用后可继续。
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        launch {
            _core.pauseAllAndWait()
            ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        job.cancel()
        _instance = null
    }

    override fun onBind(p0: Intent?): IBinder? {
        return null
    }

    /**
     * 下载目录：与历史版本兼容，使用 externalFilesDir/../download。
     */
    private val externalDownloadPath: String
        get() {
            val file = File(getExternalFilesDir(null), "../download")
            if (!file.exists()) {
                file.mkdirs()
            }
            return file.canonicalPath
        }
}
