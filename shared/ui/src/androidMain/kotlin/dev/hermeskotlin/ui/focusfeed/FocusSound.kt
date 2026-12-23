package dev.hermeskotlin.ui.focusfeed

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat

/** Where the feed's own sound is. */
internal data class FocusSoundState(val id: String, val positionMs: Long, val playing: Boolean)

/**
 * The feed's video as the phone shows it, between the page's side ([FocusPlayer]) and the service. The page plays it
 * itself, seen or not. Only when it can't, the service plays the sound from the feed's server: [own]. All on the main
 * thread.
 */
internal object FocusSound {
    interface Page {
        /** A button of the phone's controls: play, pause, next, previous, or seek to [positionMs]. */
        fun order(what: String, positionMs: Long? = null)

        /** The own sound began or changed; null as it ended by itself, for the reason in [note] if it failed. */
        fun heard(sound: FocusSoundState?, note: String?)

        /** The controls went away. */
        fun closed()
    }

    class Own(val site: String, val list: List<FocusTrack>, val index: Int, val positionMs: Long, val rate: Float)

    private const val CLOSED_MS = 2_000L
    private const val REFUSED = "The phone stopped the sound. Open the app to go on."

    var page: Page? = null
    var service: FocusSoundService? = null

    /** What the page plays, as the controls show it. */
    var video: FocusPlaying? = null
        private set
    var own: Own? = null
        private set

    /** Why it stands still, when the user should know. */
    var note: String? = null
        private set
    private var asked = false
    private var closedAt = -CLOSED_MS

    val ownState: FocusSoundState?
        get() = own?.let { service?.ownState ?: FocusSoundState(it.list[it.index].id, it.positionMs, true) }

    /** The page's word. [start]: the controls come up if they aren't there; possible only while the app is seen. */
    fun show(context: Context, now: FocusPlaying, start: Boolean) {
        if (now.playing) note = null
        video = now
        val there = service
        when {
            there != null -> there.render()
            start && !asked && SystemClock.elapsedRealtime() - closedAt > CLOSED_MS -> ask(context)
        }
    }

    /** The sound comes from the feed's server from here on. */
    fun playOwn(context: Context, site: String, now: FocusPlaying, positionMs: Long) {
        note = null
        video = now
        own = Own(site, now.previous + now.track + now.next, now.previous.size, positionMs, now.rate)
        service?.playOwn() ?: ask(context)
    }

    private fun ask(context: Context) {
        asked = true
        try {
            ContextCompat.startForegroundService(context, Intent(context, FocusSoundService::class.java))
        } catch (e: IllegalStateException) {
            // Android refuses a service that starts too long after the app left the screen.
            Log.w("FocusSound", "No controls", e)
            asked = false
            if (own != null) ownEnded(null, REFUSED)
        }
    }

    fun began(service: FocusSoundService) {
        asked = false
        this.service = service
    }

    /** The page plays again by itself. */
    fun takeBack() {
        own = null
        service?.endOwn()
    }

    /** The own sound ended by itself. */
    fun ownEnded(state: FocusSoundState?, why: String?) {
        // It may have gone on to another video of the list by then.
        val track = own?.list?.find { it.id == state?.id }
        own = null
        note = why
        video = video?.let {
            it.copy(track = track ?: it.track, playing = false, positionMs = state?.positionMs ?: it.positionMs, at = SystemClock.elapsedRealtime())
        }
        page?.heard(null, why)
        service?.endOwn()
    }

    /** Ends everything without a word to the page: whoever calls this tells it more than that. */
    fun stop() {
        video = null
        own = null
        note = null
        service?.finish()
    }

    /** The user, or the time that has passed, closed the controls. */
    fun closed() {
        closedAt = SystemClock.elapsedRealtime()
        page?.order("pause")
        stop()
        page?.closed()
    }
}
