package app.offlineplayer

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** 画面を消しても再生を続け、通知やイヤホンから操作できるようにする。 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val main = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            session?.player?.let { if (it.isPlaying) remember(it) }
            main.postDelayed(this, 5000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000)
            .build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = remember(player)
            override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                // 最後まで再生したものは、次回は最初から
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) old.mediaItem?.let { store(it.mediaId, 0) }
            }
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(Resolver()).build()
        main.post(tick)
    }

    private fun remember(p: Player) {
        val id = p.currentMediaItem?.mediaId ?: return
        store(id, if (p.playbackState == Player.STATE_ENDED) 0 else p.currentPosition)
    }

    private fun store(key: String, ms: Long) = positions(this).edit { putLong(key, ms) }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        session?.run { remember(player); player.release(); release() }
        session = null
        super.onDestroy()
    }

    /** 画面側からはIDだけが届くので、ここで保存済みファイルに置き換える。 */
    private inner class Resolver : MediaSession.Callback {
        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val lib = (application as App).library
            return Futures.immediateFuture(mediaItems.mapNotNull { m ->
                lib.find(m.mediaId)?.let { item ->
                    MediaItem.Builder().setMediaId(item.key).setUri(Uri.fromFile(lib.file(item)))
                        .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).setArtist(item.channel)
                            .setArtworkUri(lib.thumb(item)?.let(Uri::fromFile)).build())
                        .build()
                }
            }.toMutableList())
        }
    }

    companion object {
        private fun positions(c: Context) = c.getSharedPreferences("positions", Context.MODE_PRIVATE)

        /** 10分以上のものだけ、前回の続きの位置を返す。 */
        fun resumeAt(c: Context, item: Item): Long {
            val at = positions(c).getLong(item.key, 0)
            return if (item.durationSec >= 600 && at in 5_000..(item.durationSec * 1000 - 15_000)) at else 0
        }
    }
}
