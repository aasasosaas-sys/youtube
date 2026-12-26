package app.offlineplayer

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import java.io.File

class App : Application() {
    lateinit var library: Library
    lateinit var exporter: Exporter
    lateinit var downloads: Downloads

    override fun onCreate() {
        super.onCreate()
        library = Library(File(filesDir, "library"))
        exporter = Exporter(this, library)
        downloads = Downloads(this, library, exporter)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(DownloadService.CHANNEL, "保存の進み具合", NotificationManager.IMPORTANCE_LOW)
        )
    }
}
