package dev.hermeskotlin.ui.focusfeed

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.net.URL
import kotlin.concurrent.thread

/** What the service plays now. [stays]: the user chose the sound alone, so it outlasts the app coming back. */
internal data class FocusSoundState(val id: String, val positionMs: Long, val playing: Boolean, val stays: Boolean)

/** The one sound of the feed, between the page's side ([FocusPlayer]) and the service. All on the main thread. */
internal object FocusSound {
    class Order(val site: String, val list: List<FocusTrack>, val positionMs: Long, val rate: Float, val stays: Boolean)

    var order: Order? = null
        private set
    var service: FocusSoundService? = null
    var heard: ((FocusSoundState?) -> Unit)? = null

    /** Where it was when it ended. */
    var lastId = ""
    var lastMs = 0L

    val state: FocusSoundState? get() = service?.state ?: order?.let { FocusSoundState(it.list.first().id, it.positionMs, true, it.stays) }
    val runs: Boolean get() = order != null
    val stays: Boolean get() = order?.stays == true

    fun start(context: Context, site: String, video: FocusPlaying, positionMs: Long, stays: Boolean) {
        val wanted = Order(site, listOf(video.track) + video.next, positionMs, video.rate, stays)
        order = wanted
        try {
            ContextCompat.startForegroundService(context, Intent(context, FocusSoundService::class.java))
        } catch (e: IllegalStateException) {
            // Android refuses a service that starts too long after the app left the screen.
            Log.w("FocusSound", "The sound can't go on", e)
            ended("", 0)
        }
    }

    fun toggle(context: Context) {
        if (service != null) service?.toggle() else if (order == null) heard?.invoke(null)
    }

    /** Ends it without a word to the page: whoever calls this tells it more than that. */
    fun stop(context: Context) {
        order = null
        service?.finish()
    }

    /** The service ended by itself: at the end of the video, by its Close button, or by an error. */
    fun ended(id: String, positionMs: Long) {
        lastId = id
        lastMs = positionMs
        order = null
        heard?.invoke(null)
    }
}

/**
 * Plays a video's sound on while the phone is locked, or when the user wants the sound alone: a media service with its
 * controls on the lock screen and in the notification shade. The feed's own server hands over the sound.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class FocusSoundService : Service() {
    private var player: ExoPlayer? = null
    private var session: MediaSession? = null
    private var list = emptyList<FocusTrack>()
    private var index = 0
    private var site = ""
    private var stays = false
    private var begun = false
    private var tries = 0
    private var picture: Bitmap? = null
    private val main = Handler(Looper.getMainLooper())

    private val track get() = list.getOrNull(index)

    internal val state: FocusSoundState?
        get() {
            val now = track ?: return null
            val player = player ?: return null
            return FocusSoundState(now.id, player.currentPosition, player.playWhenReady, stays)
        }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            TOGGLE -> toggle()
            NEXT -> next()
            CLOSE -> close()
            else -> begin()
        }
        // A button of an old notification may have started it anew, with nothing to play.
        if (track == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin() {
        val order = FocusSound.order
        FocusSound.service = this
        if (order != null) {
            site = order.site
            list = order.list
            index = 0
            stays = order.stays
        }
        val session = session ?: MediaSession(this, "FocusFeed").also {
            it.setCallback(controls)
            session = it
        }
        session.isActive = true
        // Into the foreground first, always: a service started this way and stopped before it is a crash.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION,
                notification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
            )
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Couldn't go into the foreground", e)
            return close()
        }
        // The app came back while this was starting.
        if (order == null) return finish()
        play(order.positionMs, order.rate)
    }

    private fun play(fromMs: Long, rate: Float) {
        val now = track ?: return
        tries = 0
        begun = false
        val player = player ?: newPlayer().also { player = it }
        player.playbackParameters = PlaybackParameters(rate)
        player.setMediaItem(MediaItem.fromUri("$site/api/play/${now.id}/sound.m4a"), fromMs)
        player.prepare()
        player.play()
        loadPicture(now)
        render()
    }

    private fun newPlayer(): ExoPlayer {
        // The server may have to fetch the sound first, which takes a while for a long video.
        val source = DefaultHttpDataSource.Factory().setConnectTimeoutMs(20_000).setReadTimeoutMs(90_000)
        return ExoPlayer.Builder(this).setMediaSourceFactory(DefaultMediaSourceFactory(this).setDataSourceFactory(source)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_NETWORK)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying) begun = true
                    render()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = render()

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED) close() else render()
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.w(TAG, "The sound stopped", error)
                    if (tries++ < 2) {
                        main.postDelayed({ this@FocusSoundService.player?.run { prepare(); play() } }, 3_000)
                    } else {
                        close()
                    }
                }
            })
        }
    }

    internal fun toggle() {
        val player = player ?: return
        if (player.playWhenReady) player.pause() else player.play()
    }

    private fun next() {
        if (index + 1 >= list.size) return
        index++
        picture = null
        play(0, player?.playbackParameters?.speed ?: 1f)
    }

    /** Ends it from this side, and says so. */
    private fun close() {
        val at = state
        val id = track?.id.orEmpty()
        finish()
        FocusSound.ended(id, at?.positionMs ?: 0)
    }

    internal fun finish() {
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        list = emptyList()
        if (FocusSound.service === this) FocusSound.service = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = close()

    override fun onDestroy() {
        if (track != null) close()
        session?.release()
        session = null
        super.onDestroy()
    }

    private val controls = object : MediaSession.Callback() {
        override fun onPlay() {
            player?.play()
        }

        override fun onPause() {
            player?.pause()
        }

        override fun onSkipToNext() = next()

        override fun onStop() = close()

        override fun onSeekTo(pos: Long) {
            player?.seekTo(pos)
            render()
        }

        override fun onFastForward() = onSeekTo((player?.currentPosition ?: 0) + 10_000)

        override fun onRewind() = onSeekTo(((player?.currentPosition ?: 0) - 10_000).coerceAtLeast(0))

        override fun onCustomAction(action: String, extras: android.os.Bundle?) {
            if (action == CLOSE) close()
        }
    }

    /** Session, notification and page say the same. */
    private fun render() {
        val session = session ?: return
        val now = track ?: return
        val player = player ?: return
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, now.title.ifEmpty { "Video" })
                .putString(MediaMetadata.METADATA_KEY_ARTIST, now.channel)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, player.duration.takeIf { it != C.TIME_UNSET } ?: -1L)
                .putBitmap(MediaMetadata.METADATA_KEY_ART, picture)
                .build(),
        )
        val how = when {
            !player.playWhenReady -> PlaybackState.STATE_PAUSED
            player.isPlaying -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_BUFFERING
        }
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP or
                        (if (index + 1 < list.size) PlaybackState.ACTION_SKIP_TO_NEXT else 0),
                )
                .addCustomAction(PlaybackState.CustomAction.Builder(CLOSE, "Close", android.R.drawable.ic_menu_close_clear_cancel).build())
                .setState(how, player.currentPosition, player.playbackParameters.speed)
                .build(),
        )
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
        // The page's own video is silenced only once this one is heard, so that nothing is missing in between.
        if (begun || stays) state?.let { FocusSound.heard?.invoke(it) }
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Focus Feed sound", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
            )
        }
        val plays = player?.playWhenReady != false
        fun button(action: String, name: String, icon: Int) = Notification.Action.Builder(
            Icon.createWithResource(this, icon),
            name,
            PendingIntent.getService(this, 0, Intent(this, FocusSoundService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
        ).build()
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(track?.title.orEmpty().ifEmpty { "Focus Feed" })
            .setContentText(track?.channel.orEmpty())
            .setLargeIcon(picture)
            .setContentIntent(open)
            .setOngoing(plays)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(if (plays) button(TOGGLE, "Pause", android.R.drawable.ic_media_pause) else button(TOGGLE, "Play", android.R.drawable.ic_media_play))
            .apply { if (index + 1 < list.size) addAction(button(NEXT, "Next", android.R.drawable.ic_media_next)) }
            .addAction(button(CLOSE, "Close", android.R.drawable.ic_menu_close_clear_cancel))
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
    }

    private fun loadPicture(of: FocusTrack) {
        thread(name = "focus-picture") {
            val got = runCatching {
                URL("https://i.ytimg.com/vi/${of.id}/hqdefault.jpg").openConnection().run {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    getInputStream().use(BitmapFactory::decodeStream)
                }
            }.getOrNull() ?: return@thread
            main.post {
                if (track?.id == of.id) {
                    picture = got
                    render()
                }
            }
        }
    }

    private companion object {
        const val TAG = "FocusSoundService"
        const val CHANNEL = "focus-feed-sound"
        const val NOTIFICATION = 7_341
        const val TOGGLE = "dev.hermeskotlin.focusfeed.TOGGLE"
        const val NEXT = "dev.hermeskotlin.focusfeed.NEXT"
        const val CLOSE = "dev.hermeskotlin.focusfeed.CLOSE"
    }
}
