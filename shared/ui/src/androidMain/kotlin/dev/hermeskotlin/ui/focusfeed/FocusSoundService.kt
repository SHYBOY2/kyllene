package dev.hermeskotlin.ui.focusfeed

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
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
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.net.URL
import kotlin.concurrent.thread
import kotlin.math.abs
import org.json.JSONObject

/**
 * The video's controls in the notification shade, on the lock screen and wherever else a phone shows what plays. It
 * runs from the moment a video plays, so that nothing has to be started as the app is left, and it keeps the app and
 * the phone awake while the video plays on out of sight.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class FocusSoundService : Service() {
    private var session: MediaSession? = null
    private var player: ExoPlayer? = null
    private var list = emptyList<FocusTrack>()
    private var index = 0
    private var site = ""
    private var tries = 0
    private var begun = false

    private var picture: Bitmap? = null
    private var pictureOf = ""
    private var shownNotice: List<Any?>? = null
    private var shownMeta: List<Any?>? = null
    private var shownState: List<Any?>? = null
    private var shownMs = 0L
    private var shownAt = 0L

    private val main = Handler(Looper.getMainLooper())
    private val idle = Runnable { FocusSound.closed() }
    private var idles = false
    private var awakeSince = 0L
    private val wake by lazy {
        getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:focus-feed")
            .apply { setReferenceCounted(false) }
    }

    @Suppress("DEPRECATION")
    private val wifi by lazy {
        applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "focus-feed")
            ?.apply { setReferenceCounted(false) }
    }

    /** Headphones came off: the page wouldn't notice and play on aloud. */
    private val unplugged = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (FocusSound.own == null) FocusSound.page?.order("pause")
        }
    }

    internal val ownState: FocusSoundState?
        get() {
            val now = list.getOrNull(index) ?: return null
            val player = player ?: return null
            return FocusSoundState(now.id, player.currentPosition, player.playWhenReady)
        }

    /** What the controls say. */
    private class Face(
        val track: FocusTrack,
        val positionMs: Long,
        val lengthMs: Long,
        val state: Int,
        val rate: Float,
        val next: Boolean,
    ) {
        val plays get() = state != PlaybackState.STATE_PAUSED
    }

    private fun face(): Face? {
        val player = player
        val now = list.getOrNull(index)
        if (player != null && now != null) {
            val state = when {
                !player.playWhenReady -> PlaybackState.STATE_PAUSED
                player.isPlaying -> PlaybackState.STATE_PLAYING
                else -> PlaybackState.STATE_BUFFERING
            }
            val length = player.duration.takeIf { it != C.TIME_UNSET }
                ?: FocusSound.video?.takeIf { it.track.id == now.id }?.lengthMs
                ?: 0
            return Face(now, player.currentPosition, length, state, player.playbackParameters.speed, index + 1 < list.size)
        }
        val video = FocusSound.video ?: return null
        val state = if (video.playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val at = video.positionAt(SystemClock.elapsedRealtime())
        return Face(video.track, at, video.lengthMs, state, video.rate, video.next.isNotEmpty())
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val off = IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        ContextCompat.registerReceiver(this, unplugged, off, ContextCompat.RECEIVER_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            TOGGLE -> if (face()?.plays == true) controls.onPause() else controls.onPlay()
            PREVIOUS -> controls.onSkipToPrevious()
            NEXT -> controls.onSkipToNext()
            CLOSE -> FocusSound.closed()
            else -> begin()
        }
        // A button of an old notification may have started it anew, with nothing to play.
        if (session == null) stopSelf()
        return START_NOT_STICKY
    }

    private fun begin() {
        FocusSound.began(this)
        val session = session ?: MediaSession(this, "FocusFeed").also {
            it.setCallback(controls, main)
            it.setSessionActivity(opens())
            session = it
        }
        session.isActive = true
        // Into the foreground first, always: a service started this way and stopped before it is a crash.
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION,
                notification(face()),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
            )
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Couldn't go into the foreground", e)
            return finish()
        }
        // The video was closed while this was starting.
        if (FocusSound.video == null) return finish()
        if (FocusSound.own != null) playOwn() else render()
    }

    // ---- the sound from the feed's server

    internal fun playOwn() {
        val own = FocusSound.own ?: return
        site = own.site
        list = own.list
        index = own.index
        play(own.positionMs, own.rate)
    }

    private fun play(fromMs: Long, rate: Float) {
        val now = list.getOrNull(index) ?: return
        tries = 0
        begun = false
        val player = player ?: newPlayer().also { player = it }
        player.playbackParameters = PlaybackParameters(rate)
        player.setMediaItem(MediaItem.fromUri("$site/api/play/${now.id}/sound.m4a"), fromMs)
        player.prepare()
        player.play()
        render()
    }

    private fun newPlayer(): ExoPlayer {
        // The server may have to fetch the sound first, which takes a while for a long video.
        val source = DefaultHttpDataSource.Factory().setConnectTimeoutMs(20_000).setReadTimeoutMs(90_000)
        val patience = object : DefaultLoadErrorHandlingPolicy() {
            // When the server says no, asking again and again only makes it ask YouTube again and again.
            override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                if (loadErrorInfo.exception is HttpDataSource.InvalidResponseCodeException) {
                    C.TIME_UNSET
                } else {
                    super.getRetryDelayMsFor(loadErrorInfo)
                }
        }
        val sources = DefaultMediaSourceFactory(this).setDataSourceFactory(source).setLoadErrorHandlingPolicy(patience)
        val video = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        return ExoPlayer.Builder(this).setMediaSourceFactory(sources).build().apply {
            setAudioAttributes(video, true)
            setHandleAudioBecomingNoisy(true)
            setWakeMode(C.WAKE_MODE_NETWORK)
            addListener(listener)
        }
    }

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) {
                begun = true
                tries = 0 // it plays again, so a later drop is retried too
            }
            changed()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = changed()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) FocusSound.ownEnded(ownState, null) else changed()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "The sound stopped", error)
            val said = generateSequence(error.cause) { it.cause }
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            if (said == null && tries++ < 2) {
                // prepare() keeps a pause as it is; calling play() would undo it.
                main.postDelayed({ player?.prepare() }, 3_000)
                return
            }
            val why = said?.let { runCatching { JSONObject(String(it.responseBody)).getString("detail") }.getOrNull() }
            FocusSound.ownEnded(ownState, "The sound stopped. ${why ?: "The feed’s server can’t be reached."}")
        }
    }

    private fun changed() {
        render()
        // The page's own video is silenced only once this one is heard, so that nothing is missing in between.
        if (begun) ownState?.let { FocusSound.page?.heard(it, null) }
    }

    /** The page has the video again. */
    internal fun endOwn() {
        // Not from inside the player's own call.
        player?.let {
            it.removeListener(listener)
            it.pause()
            main.post(it::release)
        }
        player = null
        list = emptyList()
        render()
    }

    // ---- the controls

    private val controls = object : MediaSession.Callback() {
        override fun onPlay() {
            player?.play() ?: FocusSound.page?.order("play")
        }

        override fun onPause() {
            player?.pause() ?: FocusSound.page?.order("pause")
        }

        override fun onSkipToNext() = step(1)

        override fun onSkipToPrevious() = step(-1)

        private fun step(by: Int) {
            val own = player
            when {
                own == null -> FocusSound.page?.order(if (by > 0) "next" else "previous")
                index + by in list.indices -> {
                    index += by
                    play(0, own.playbackParameters.speed)
                }
                by < 0 -> onSeekTo(0)
            }
        }

        override fun onStop() = FocusSound.closed()

        override fun onSeekTo(pos: Long) {
            val own = player
            if (own != null) {
                own.seekTo(pos)
                render()
            } else {
                FocusSound.page?.order("seek", pos)
            }
        }

        override fun onFastForward() = onSeekTo((face()?.positionMs ?: 0) + 10_000)

        override fun onRewind() = onSeekTo(((face()?.positionMs ?: 0) - 10_000).coerceAtLeast(0))
    }

    /** Session and notification say what plays; only what is new is said again. */
    internal fun render() {
        val session = session ?: return
        val face = face() ?: return
        loadPicture(face.track)
        val art = picture.takeIf { pictureOf == face.track.id }
        val note = FocusSound.note

        val meta = listOf(face.track, face.lengthMs / 1000, art, note)
        if (meta != shownMeta) {
            shownMeta = meta
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, face.track.title.ifEmpty { "Video" })
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, note ?: face.track.channel)
                    .putLong(MediaMetadata.METADATA_KEY_DURATION, if (face.lengthMs > 0) face.lengthMs else -1L)
                    .putBitmap(MediaMetadata.METADATA_KEY_ART, art)
                    .build(),
            )
        }

        val at = SystemClock.elapsedRealtime()
        val ran = if (shownState?.first() == PlaybackState.STATE_PLAYING) ((at - shownAt) * face.rate).toLong() else 0
        val state = listOf(face.state, face.rate, face.next)
        if (state != shownState || abs(face.positionMs - shownMs - ran) > 1_000) {
            shownState = state
            shownMs = face.positionMs
            shownAt = at
            session.setPlaybackState(
                PlaybackState.Builder()
                    .setActions(ACTIONS or if (face.next) PlaybackState.ACTION_SKIP_TO_NEXT else 0)
                    .setState(face.state, face.positionMs, face.rate, at)
                    .build(),
            )
        }

        val notice = listOf(face.track, face.plays, face.next, art, note)
        if (notice != shownNotice) {
            shownNotice = notice
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(face))
        }
        stayAwake(face.plays)
    }

    /** The phone stays awake while it plays; paused for long, the controls go. */
    private fun stayAwake(plays: Boolean) {
        if (plays) {
            main.removeCallbacks(idle)
            idles = false
            val now = SystemClock.elapsedRealtime()
            if (!wake.isHeld || now - awakeSince > AWAKE_MS / 4) {
                awakeSince = now
                // Never without an end: should the page fall silent, the phone gets its sleep.
                wake.acquire(AWAKE_MS)
                runCatching { wifi?.acquire() }
            }
        } else {
            letSleep()
            if (!idles) {
                idles = true
                main.postDelayed(idle, IDLE_MS)
            }
        }
    }

    private fun letSleep() {
        if (wake.isHeld) wake.release()
        runCatching { if (wifi?.isHeld == true) wifi?.release() }
    }

    private fun opens(): PendingIntent? = packageManager.getLaunchIntentForPackage(packageName)
        ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }

    private fun pending(action: String): PendingIntent {
        val intent = Intent(this, FocusSoundService::class.java).setAction(action)
        return PendingIntent.getService(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
    }

    private fun button(action: String, name: String, icon: Int) =
        Notification.Action.Builder(Icon.createWithResource(this, icon), name, pending(action)).build()

    private fun notification(face: Face?): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            val channel = NotificationChannel(CHANNEL, "Focus Feed player", NotificationManager.IMPORTANCE_LOW)
            channel.setShowBadge(false)
            manager.createNotificationChannel(channel)
        }
        val plays = face?.plays != false
        val more = face?.next == true
        val style = Notification.MediaStyle().setMediaSession(session?.sessionToken)
        if (more) style.setShowActionsInCompactView(0, 1, 2) else style.setShowActionsInCompactView(0, 1)
        val builder = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(face?.track?.title.orEmpty().ifEmpty { "Focus Feed" })
            .setContentText(FocusSound.note ?: face?.track?.channel.orEmpty())
            .setLargeIcon(picture.takeIf { pictureOf == face?.track?.id })
            .setContentIntent(opens())
            .setDeleteIntent(pending(CLOSE))
            .setOngoing(plays)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .addAction(button(PREVIOUS, "Previous", android.R.drawable.ic_media_previous))
            .addAction(
                if (plays) {
                    button(TOGGLE, "Pause", android.R.drawable.ic_media_pause)
                } else {
                    button(TOGGLE, "Play", android.R.drawable.ic_media_play)
                },
            )
        if (more) builder.addAction(button(NEXT, "Next", android.R.drawable.ic_media_next))
        return builder.setStyle(style).build()
    }

    private fun loadPicture(of: FocusTrack) {
        if (of.id == pictureOf) return
        pictureOf = of.id
        picture = null
        thread(name = "focus-picture") {
            val got = runCatching {
                URL("https://i.ytimg.com/vi/${of.id}/mqdefault.jpg").openConnection().run {
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    getInputStream().use(BitmapFactory::decodeStream)
                }
            }.getOrNull() ?: return@thread
            main.post {
                if (pictureOf == of.id) {
                    picture = got
                    render()
                }
            }
        }
    }

    // ---- the end

    internal fun finish() {
        main.removeCallbacksAndMessages(null)
        idles = false
        player?.release()
        player = null
        list = emptyList()
        letSleep()
        session?.release()
        session = null
        shownNotice = null
        shownMeta = null
        shownState = null
        if (FocusSound.service === this) FocusSound.service = null
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTaskRemoved(rootIntent: Intent?) = FocusSound.closed()

    override fun onDestroy() {
        unregisterReceiver(unplugged)
        if (session != null) finish()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "FocusSoundService"
        const val CHANNEL = "focus-feed-sound"
        const val NOTIFICATION = 7_341
        const val AWAKE_MS = 600_000L
        const val IDLE_MS = 600_000L
        const val TOGGLE = "dev.hermeskotlin.focusfeed.TOGGLE"
        const val PREVIOUS = "dev.hermeskotlin.focusfeed.PREVIOUS"
        const val NEXT = "dev.hermeskotlin.focusfeed.NEXT"
        const val CLOSE = "dev.hermeskotlin.focusfeed.CLOSE"
        const val ACTIONS = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_PREVIOUS
    }
}
