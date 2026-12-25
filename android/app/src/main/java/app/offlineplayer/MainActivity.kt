package app.offlineplayer

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture

class MainActivity : ComponentActivity() {
    private var controller by mutableStateOf<MediaController?>(null)
    private var shared by mutableStateOf<String?>(null)
    private var connecting: ListenableFuture<MediaController>? = null
    private val askNotification = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            receive(intent)
            if (Build.VERSION.SDK_INT >= 33) askNotification.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent { AppTheme { MainScreen(application as App, controller, shared) { shared = null } } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent) {
        val again = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (intent.action == Intent.ACTION_SEND && !again) shared = intent.getStringExtra(Intent.EXTRA_TEXT)
    }

    override fun onStart() {
        super.onStart()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        connecting = f
        f.addListener({ if (connecting === f && !f.isCancelled) controller = runCatching { f.get() }.getOrNull() },
            ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        controller = null
        connecting?.let(MediaController::releaseFuture)
        connecting = null
        super.onStop()
    }
}
