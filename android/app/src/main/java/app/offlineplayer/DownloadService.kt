package app.offlineplayer

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlin.concurrent.thread

/** 画面を消しても保存を続けるためのサービス。 */
class DownloadService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var worker: Thread? = null
    private var lastStartId = 0
    private val refresh = object : Runnable {
        override fun run() {
            getSystemService(NotificationManager::class.java).notify(ID, notification())
            main.postDelayed(this, 1500)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        ServiceCompat.startForeground(this, ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (worker == null) work()
        return START_NOT_STICKY
    }

    private fun work() {
        val started = lastStartId
        main.removeCallbacks(refresh)
        main.post(refresh)
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "offlineplayer:download")
        lock.acquire(6 * 3_600_000L)
        worker = thread(name = "download") {
            try {
                (application as App).downloads.runAll()
            } finally {
                if (lock.isHeld) lock.release()
                main.post {
                    worker = null
                    // 終わり際に追加されたものを取りこぼさない
                    if (lastStartId != started) work() else { main.removeCallbacks(refresh); stopSelf() }
                }
            }
        }
    }

    override fun onDestroy() {
        main.removeCallbacks(refresh)
        super.onDestroy()
    }

    private fun notification(): Notification {
        val jobs = (application as App).downloads.jobs.value.filter { it.state != JobState.ERROR }
        val job = jobs.firstOrNull { it.state == JobState.RUN }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_save)
            .setContentTitle(job?.title ?: "保存の準備中")
            .setContentText((job?.status ?: "") + if (jobs.size > 1) "（残り${jobs.size}件）" else "")
            .setProgress(100, job?.progress ?: 0, job?.progress == null)
            .setOngoing(true).setOnlyAlertOnce(true).setContentIntent(open)
            .build()
    }

    companion object {
        const val CHANNEL = "download"
        private const val ID = 1
    }
}
