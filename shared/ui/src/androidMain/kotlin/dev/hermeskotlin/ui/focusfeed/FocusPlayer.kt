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
 * What the app adds to the video on the feed's page: a small window over other apps, the sound alone while the phone is
 * locked ([FocusSoundService]), and files saved to the phone ([FocusFiles]). The page has the video and its controls.
 *
 * Page to app, through `window.FocusPlayer`: `{op: hello}`; `{op: now, id, title, channel, t, len, playing, muted, rate,
 * a, float, lock, x, y, w, h, next}` every few seconds and at each change; `{op: none}`; `{op: float}`; `{op: sound}`;
 * `{op: video}`; `{op: toggle}`; `{op: save, key, path, name, mime}`; `{op: unsave, key}`.
 * App to page: `{ev: float, on}`, `{ev: do, what: play|pause|next}`, `{ev: sound, on, stay, id, t, playing}`,
 * `{ev: saved, key, state, pct, error}`, `{ev: sorry, text}`.
 */
internal class FocusPlayer(private val activity: ComponentActivity, private val site: String) {
    private var page: JavaScriptReplyProxy? = null
    private var view: WebView? = null
    private var now: FocusPlaying? = null
    private var place = Rect()

    private var floating = false
    private var floatedUntil = 0L
    /** When the page's video stopped without being told to: the system pauses it as the screen goes off. */
    private var fellSilentAt = 0L
    /** Off the screen: what the page says about playing is then the system's doing, not the user's. */
    private var away = false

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
        FocusSound.heard = ::heard
    }

    fun end() {
        activity.unregisterReceiver(buttons)
        activity.removeOnPictureInPictureModeChangedListener(modeChanged)
        activity.removeOnUserLeaveHintListener(leaving)
        activity.lifecycle.removeObserver(life)
        FocusSound.heard = null
        FocusSound.stop(activity)
        files.end()
        now = null
        shape()
        page = null
        view = null
    }

    private fun take(message: JSONObject) {
        when (message.optString("op")) {
            // A page that was loaded anew while the sound went on.
            "hello" -> FocusSound.state?.let(::heard)
            "now" -> said(message)
            "none" -> {
                now = null
                if (!FocusSound.stays) FocusSound.stop(activity)
                shape()
            }
            "float" -> if (!float()) sorry("This phone does not allow a floating window for the app. Look in its settings under Picture-in-picture.")
            "sound" -> soundOnly()
            "video" -> giveBack()
            "toggle" -> FocusSound.toggle(activity)
            "save" -> save(message)
            "unsave" -> files.drop(message.optString("key"))
        }
    }

    private fun said(message: JSONObject) {
        fun track(from: JSONObject) = FocusTrack(from.optString("id"), from.optString("title").take(300), from.optString("channel").take(200))
        val track = track(message)
        if (!VIDEO_ID.matches(track.id)) return
        val list = message.optJSONArray("next")
        val at = SystemClock.elapsedRealtime()
        val before = now
        val playing = message.optBoolean("playing")
        if (before?.playing == true && !playing) fellSilentAt = at
        now = FocusPlaying(
            track = track,
            positionMs = (message.optDouble("t", 0.0) * 1000).toLong().coerceAtLeast(0),
            lengthMs = (message.optDouble("len", 0.0) * 1000).toLong().coerceAtLeast(0),
            playing = playing,
            muted = message.optBoolean("muted"),
            rate = message.optDouble("rate", 1.0).toFloat().coerceIn(0.25f, 3f),
            aspect = message.optDouble("a", 0.0),
            floats = message.optBoolean("float", true),
            lasts = message.optBoolean("lock", true),
            next = buildList { if (list != null) for (i in 0 until list.length()) list.optJSONObject(i)?.let(::track)?.takeIf { VIDEO_ID.matches(it.id) }?.let(::add) },
            at = at,
        )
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
            builder.setAutoEnterEnabled(video != null && video.playing && video.floats && !covered)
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

    // ---- the sound alone

    private fun gone() {
        away = true
        if (FocusSound.runs) return
        val at = SystemClock.elapsedRealtime()
        val video = now
        val wasPlaying = video != null && (video.playing || at - fellSilentAt < FELL_SILENT_MS)
        val screenOff = !activity.getSystemService(PowerManager::class.java).isInteractive ||
            activity.getSystemService(KeyguardManager::class.java).isKeyguardLocked
        when (focusLeave(video, wasPlaying, screenOff, wasFloating = floating || at - floatedUntil < JUST_NOW_MS)) {
            FocusLeave.Nothing -> Unit
            FocusLeave.Sound -> if (video != null) FocusSound.start(activity, site, video, video.positionAt(at), stays = false)
            FocusLeave.Pause -> order("pause")
        }
    }

    private fun back() {
        if (!away) return
        away = false
        if (FocusSound.runs && !FocusSound.stays) giveBack()
    }

    /** The picture goes, the sound stays until the user wants the picture back. */
    private fun soundOnly() {
        val video = now ?: return
        FocusSound.start(activity, site, video, video.positionAt(SystemClock.elapsedRealtime()), stays = true)
        if (floating) activity.moveTaskToBack(false)
    }

    private fun giveBack() {
        val sound = FocusSound.state
        FocusSound.stop(activity)
        val event = JSONObject().put("ev", "sound").put("on", false)
        if (sound != null) event.put("id", sound.id).put("t", sound.positionMs / 1000.0).put("playing", sound.playing)
        tell(event)
    }

    /** The service began, paused, went to another video, or ended by itself. */
    private fun heard(sound: FocusSoundState?) {
        val event = JSONObject().put("ev", "sound")
        if (sound == null) {
            event.put("on", false).put("playing", false)
            if (FocusSound.lastId.isNotEmpty()) event.put("id", FocusSound.lastId).put("t", FocusSound.lastMs / 1000.0)
            tell(event)
        } else {
            tell(event.put("on", true).put("stay", sound.stays).put("playing", sound.playing).put("id", sound.id))
        }
    }

    // ---- files

    private fun save(message: JSONObject) {
        val path = message.optString("path")
        val key = message.optString("key")
        if (!isFocusFile(path) || key.isEmpty()) return
        files.save(key, site + path, focusFileName(message.optString("name")), message.optString("mime"))
    }

    private fun order(what: String) = tell(JSONObject().put("ev", "do").put("what", what))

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
        const val FELL_SILENT_MS = 2_000L
        const val JUST_NOW_MS = 1_000L
        val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    }
}
