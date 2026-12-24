package dev.hermeskotlin.ui.focusfeed

import android.app.KeyguardManager
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/**
 * What the app adds to the video on the feed's page: a small window over other apps, playing on while the app is left or
 * the phone is locked, the phone's own controls for it ([FocusSoundService]), and files saved to the phone
 * ([FocusFiles]). The page has the video and plays it, out of sight too.
 *
 * Page to app, through `window.FocusPlayer`: `{op: hello}`; `{op: now, id, title, channel, t, len, playing, muted, rate,
 * a, float, lock, x, y, w, h, prev, next}` every few seconds and at each change; `{op: none}`; `{op: float}`;
 * `{op: save, key, path, name, mime}`; `{op: unsave, key}`.
 * App to page: `{ev: float, on}`, `{ev: do, what: play|pause|next|previous|seek, t}`, `{ev: sound, on, id, t, playing}`
 * when the feed's server has to give the sound, `{ev: saved, key, state, pct, error}`, `{ev: sorry, text}`.
 */
internal class FocusPlayer(
    private val activity: ComponentActivity,
    private val site: String,
    private val leaveFull: () -> Unit,
) {
    private var page: JavaScriptReplyProxy? = null
    private var view: WebView? = null
    private var now: FocusPlaying? = null
    private var place = Rect()
    private val main = Handler(Looper.getMainLooper())

    private var floating = false
    private var floatedUntil = 0L

    /** It plays as far as the user is concerned, whatever the system does to the page. */
    private var wanted = false

    /** Sent out of the small window with its Sound only button. */
    private var soundOnly = false

    /** Off the screen. */
    private var away = false

    /** What to tell the user when they are back. */
    private var note: String? = null

    /** Another page lies over the feed: a small window would show that one. */
    var covered = false
        set(value) {
            if (field == value) return
            field = value
            shape()
        }

    private val files = FocusFiles(activity) { key, state, percent, error ->
        tell(JSONObject().put("ev", "saved").put("key", key).put("state", state).put("pct", percent).put("error", error))
    }

    private val canFloat = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private val buttons = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getStringExtra(WHAT)) {
                TOGGLE -> order(if (now?.playing == true) "pause" else "play")
                NEXT -> order("next")
                SOUND -> soundOnly()
            }
        }
    }

    private val modeChanged = Consumer<PictureInPictureModeChangedInfo> { info ->
        if (floating && !info.isInPictureInPictureMode) floatedUntil = SystemClock.elapsedRealtime()
        floating = info.isInPictureInPictureMode
        tell(JSONObject().put("ev", "float").put("on", floating))
        shape()
    }

    // Before Android 12 the small window has to be asked for as the user leaves.
    private val leaving = Runnable {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && now?.let { it.playing && it.floats } == true && !covered) float()
    }

    private val onPhone = object : FocusSound.Page {
        override fun order(what: String, positionMs: Long?) = this@FocusPlayer.order(what, positionMs)

        override fun heard(sound: FocusSoundState?, note: String?) = this@FocusPlayer.heard(sound, note)

        override fun closed() = letRest()
    }

    private val life = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> back()
            Lifecycle.Event.ON_STOP -> gone()
            else -> Unit
        }
    }

    /** Lets the feed's own pages, and no other, use this. */
    fun attach(feed: WebView) {
        view = feed
        page = null
        // The view before this one is gone, and its video with it.
        if (now != null) forget()
        (feed as? FocusView)?.staysAwake = { wanted && now?.let { soundOnly || it.lasts && !it.muted } == true }
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        runCatching {
            WebViewCompat.addWebMessageListener(feed, "FocusPlayer", setOf(site)) { _, message, _, isMainFrame, reply ->
                val text = message.data
                if (isMainFrame && text != null) {
                    page = reply
                    runCatching { JSONObject(text) }.getOrNull()?.let(::take)
                }
            }
        }
    }

    fun begin() {
        ContextCompat.registerReceiver(activity, buttons, IntentFilter(BUTTON), ContextCompat.RECEIVER_NOT_EXPORTED)
        activity.addOnPictureInPictureModeChangedListener(modeChanged)
        activity.addOnUserLeaveHintListener(leaving)
        activity.lifecycle.addObserver(life)
        FocusSound.page = onPhone
    }

    fun end() {
        activity.unregisterReceiver(buttons)
        activity.removeOnPictureInPictureModeChangedListener(modeChanged)
        activity.removeOnUserLeaveHintListener(leaving)
        activity.lifecycle.removeObserver(life)
        files.end()
        forget()
        FocusSound.page = null
        page = null
        view = null
    }

    /** No video any more. */
    private fun forget() {
        main.removeCallbacksAndMessages(null)
        now = null
        wanted = false
        FocusSound.stop()
        shape()
    }

    private fun take(message: JSONObject) {
        when (message.optString("op")) {
            "now" -> said(message)
            "none" -> forget()
            "float" -> if (!float()) sorry("This phone does not allow a floating window for the app. Look in its settings under Picture-in-picture.")
            "save" -> save(message)
            "unsave" -> files.drop(message.optString("key"))
        }
    }

    private fun said(message: JSONObject) {
        fun track(from: JSONObject) = FocusTrack(from.optString("id"), from.optString("title").take(300), from.optString("channel").take(200))
        val track = track(message)
        if (!VIDEO_ID.matches(track.id)) return
        fun tracks(name: String) = buildList {
            val list = message.optJSONArray(name) ?: return@buildList
            for (i in 0 until list.length()) list.optJSONObject(i)?.let(::track)?.takeIf { VIDEO_ID.matches(it.id) }?.let(::add)
        }
        val video = FocusPlaying(
            track = track,
            positionMs = (message.optDouble("t", 0.0) * 1000).toLong().coerceAtLeast(0),
            lengthMs = (message.optDouble("len", 0.0) * 1000).toLong().coerceAtLeast(0),
            playing = message.optBoolean("playing"),
            muted = message.optBoolean("muted"),
            rate = message.optDouble("rate", 1.0).toFloat().coerceIn(0.25f, 3f),
            aspect = message.optDouble("a", 0.0),
            floats = message.optBoolean("float", true),
            lasts = message.optBoolean("lock", true),
            previous = tracks("prev"),
            next = tracks("next"),
            at = SystemClock.elapsedRealtime(),
        )
        now = video
        val seen = activity.lifecycle.currentState
        when {
            // While the server's sound plays, the page's video stands still for it.
            FocusSound.own != null -> Unit
            video.playing -> wanted = true
            // Out of the user's hands a stop is the system's doing, except at the end.
            seen.isAtLeast(Lifecycle.State.RESUMED) || video.lengthMs > 0 && video.positionMs > video.lengthMs - 1_500 -> wanted = false
        }
        main.removeCallbacks(lost)
        if (video.playing) main.postDelayed(lost, LOST_MS)
        if (FocusSound.own == null) {
            val shows = video.playing && !video.muted && (video.floats || video.lasts)
            FocusSound.show(activity, video, start = shows && seen.isAtLeast(Lifecycle.State.STARTED))
        }
        val density = activity.resources.displayMetrics.density
        fun side(name: String) = (message.optDouble(name, 0.0) * density).toInt()
        if (!floating) place = Rect(side("x"), side("y"), side("x") + side("w"), side("y") + side("h"))
        shape()
    }

    // ---- the small window

    private fun shape() {
        if (!canFloat || activity.isDestroyed) return
        runCatching { activity.setPictureInPictureParams(window()) }
    }

    private fun window(): PictureInPictureParams {
        val video = now
        val builder = PictureInPictureParams.Builder()
        val (width, height) = floatingShape(video?.aspect ?: 0.0)
        builder.setAspectRatio(Rational(width, height))
        view?.takeIf { !place.isEmpty && it.isAttachedToWindow }?.let {
            val corner = IntArray(2)
            it.getLocationInWindow(corner)
            builder.setSourceRectHint(Rect(place).apply { offset(corner[0], corner[1]) })
        }
        builder.setActions(
            if (video == null) {
                emptyList()
            } else {
                buildList {
                    add(if (video.playing) button(TOGGLE, "Pause", android.R.drawable.ic_media_pause) else button(TOGGLE, "Play", android.R.drawable.ic_media_play))
                    add(button(NEXT, "Next", android.R.drawable.ic_media_next).apply { isEnabled = video.next.isNotEmpty() })
                    add(button(SOUND, "Sound only", android.R.drawable.ic_lock_silent_mode_off))
                }.take(activity.maxNumPictureInPictureActions)
            },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(video != null && video.playing && video.floats && !covered && !soundOnly)
            // The page isn't a plain picture that could be stretched along.
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun button(what: String, name: String, icon: Int) = RemoteAction(
        Icon.createWithResource(activity, icon),
        name,
        name,
        PendingIntent.getBroadcast(
            activity,
            what.hashCode(),
            Intent(BUTTON).setPackage(activity.packageName).putExtra(WHAT, what),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
    )

    private fun float(): Boolean = canFloat && now != null && !covered &&
        runCatching { activity.enterPictureInPictureMode(window()) }.onFailure { Log.w(TAG, "No floating window", it) }.getOrDefault(false)

    // ---- out of sight

    private fun gone() {
        away = true
        val video = now
        val screenOff = !activity.getSystemService(PowerManager::class.java).isInteractive ||
            activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        val wasFloating = floating || SystemClock.elapsedRealtime() - floatedUntil < JUST_NOW_MS
        val how = focusLeave(video, wanted, screenOff, wasFloating, soundOnly)
        Log.i(TAG, "Left: $how (wanted $wanted, plays ${video?.playing}, floating $wasFloating, screen off $screenOff)")
        when (how) {
            FocusLeave.Nothing -> letRest()
            FocusLeave.Stay -> main.postDelayed(again, AGAIN_MS)
            FocusLeave.Pause -> {
                order("pause")
                FocusSound.stop()
                main.postDelayed(::letRest, REST_MS)
            }
        }
    }

    /** The system stopped the video as the app went: it is started once more, and then the server has to help. */
    private val again = Runnable {
        if (away && wanted && now?.playing == false) {
            Log.i(TAG, "Not playing, asked once more")
            rouse(JSONObject().put("ev", "do").put("what", "play"))
            main.postDelayed(help, HELP_MS)
        }
    }
    private val help = Runnable { if (away && wanted && now?.playing == false) playOwn() }

    /** The page has not said a word for long: its process is gone or asleep. */
    private val lost = Runnable {
        val video = now ?: return@Runnable
        Log.w(TAG, "No word from the page")
        if (away && wanted) {
            playOwn()
        } else {
            now = video.copy(playing = false, positionMs = video.positionAt(SystemClock.elapsedRealtime()))
                .also { FocusSound.show(activity, it, start = false) }
        }
    }

    private fun playOwn() {
        val video = now ?: return
        if (FocusSound.own != null) return
        Log.i(TAG, "The sound comes from the feed's server")
        FocusSound.playOwn(activity, site, video, video.positionAt(SystemClock.elapsedRealtime()))
    }

    private fun back() {
        if (!away) return
        away = false
        soundOnly = false
        main.removeCallbacks(again)
        main.removeCallbacks(help)
        FocusSound.ownState?.let {
            FocusSound.takeBack()
            tellSound(it, on = false)
        }
        note?.let(::sorry)
        note = null
        shape()
    }

    /** The page may sleep when nothing plays and nobody sees it. */
    private fun letRest() {
        if (away) (view as? FocusView)?.rest()
    }

    /** The window goes, the video plays on without it. */
    private fun soundOnly() {
        if (now == null || !floating) return
        soundOnly = true
        shape()
        activity.moveTaskToBack(false)
    }

    private fun heard(sound: FocusSoundState?, why: String?) {
        if (sound != null) return tellSound(sound, on = true)
        note = why
        wanted = false
        val video = FocusSound.video ?: return
        tellSound(FocusSoundState(video.track.id, video.positionMs, playing = false), on = false)
    }

    private fun tellSound(sound: FocusSoundState, on: Boolean) = tell(
        JSONObject().put("ev", "sound").put("on", on).put("id", sound.id).put("t", sound.positionMs / 1000.0).put("playing", sound.playing),
    )

    // ---- files

    private fun save(message: JSONObject) {
        val path = message.optString("path")
        val key = message.optString("key")
        if (!isFocusFile(path) || key.isEmpty()) return
        files.save(key, site + path, focusFileName(message.optString("name")), message.optString("mime"))
    }

    private fun order(what: String, positionMs: Long? = null) {
        val event = JSONObject().put("ev", "do").put("what", what)
        if (positionMs != null) event.put("t", positionMs / 1000.0)
        main.removeCallbacks(again)
        main.removeCallbacks(help)
        if (what == "pause") wanted = false
        if (what == "play" || what == "next" || what == "previous") {
            wanted = true
            if (away && what == "play") main.postDelayed(again, AGAIN_MS + 2 * WAKE_MS)
            if (away && now?.playing != true) return rouse(event)
        }
        tell(event)
    }

    /**
     * Wakes the page out of sight before it is told to play: a video that is started while its page believes it is
     * hidden is stopped at once. A view that fills the screen can't be woken, so the page is taken out of it first.
     */
    private fun rouse(event: JSONObject) {
        leaveFull()
        main.postDelayed({
            (view as? FocusView)?.wake()
            main.postDelayed({ tell(event) }, WAKE_MS)
        }, WAKE_MS)
    }

    private fun sorry(text: String) = tell(JSONObject().put("ev", "sorry").put("text", text))

    private fun tell(event: JSONObject) {
        runCatching { page?.postMessage(event.toString()) }
    }

    private companion object {
        const val TAG = "FocusPlayer"
        const val BUTTON = "dev.hermeskotlin.focusfeed.BUTTON"
        const val WHAT = "what"
        const val TOGGLE = "toggle"
        const val NEXT = "next"
        const val SOUND = "sound"
        const val LOST_MS = 15_000L
        const val AGAIN_MS = 1_200L
        const val WAKE_MS = 300L
        const val HELP_MS = 3_500L
        const val REST_MS = 500L
        const val JUST_NOW_MS = 1_000L
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
