package dev.hermeskotlin.ui.focusfeed

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.composeunstyled.Text
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.designsystem.body
import dev.hermeskotlin.designsystem.components.Spinner
import dev.hermeskotlin.designsystem.typography
import org.json.JSONTokener

/**
 * One opened address of Reddit's site, in a view of its own: nothing of what was open before can show in it. The page
 * stays under a dark cover until it has settled, see [PageSettling]. Any post and any search opens; of the feeds only
 * those of [subs].
 */
@SuppressLint("ClickableViewAccessibility") // its listener only notes that a finger was there
internal class RedditVisit(
    val view: WebView,
    val link: String,
    var subs: Set<String>,
    private val onLocked: (String) -> Unit,
    private val onOutside: (String) -> Unit,
    private val onChange: (RedditVisit) -> Unit = {},
) {
    var covered by mutableStateOf(true)
        private set
    var failed by mutableStateOf(false)
        private set
    var address by mutableStateOf(link)
        private set

    /** The view can't be used any more: its process ended. */
    var dead = false
        private set

    /** When it was last put away. */
    var leftAt = 0L
        private set

    private val main = Handler(Looper.getMainLooper())
    private val settling = PageSettling()
    private var glance: PageLook? = null
    private var awake = false
    private var gone = false
    private var retry = link

    /** Where the history begins: what Reddit's own forwarding left behind is not stepped back to. */
    private var start = 0
    private var touched = false

    private val index get() = view.copyBackForwardList().currentIndex
    val canStepBack get() = !dead && index > start

    private val tick = object : Runnable {
        override fun run() {
            if (!covered || !awake || failed) return
            val seen = glance
            glance = null
            when (settling.look(seen, SystemClock.elapsedRealtime())) {
                PageVerdict.Wait -> Unit
                PageVerdict.Show -> {
                    covered = false
                    return onChange(this@RedditVisit)
                }
                PageVerdict.GiveUp -> {
                    view.stopLoading()
                    return fail(link)
                }
            }
            view.evaluateJavascript(REDDIT_GLANCE_SCRIPT) { glance = readGlance(it) }
            main.postDelayed(this, 100)
        }
    }

    init {
        view.setBackgroundColor(PageDark.toArgb())
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, true)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            runCatching { WebViewCompat.addDocumentStartJavaScript(view, REDDIT_LOOK_SCRIPT, setOf("https://*.reddit.com")) }
        }
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touched = true
            false
        }
        view.webViewClient = Client()
        settling.begin(SystemClock.elapsedRealtime())
        view.loadUrl(link)
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val target = request.url.toString()
            if (!request.isForMainFrame) return !target.startsWith("http")
            when (redditStep(target, subs)) {
                RedditStep.Stay -> {
                    if (target.substringBefore('#') != view.url?.substringBefore('#')) cover()
                    return false
                }
                RedditStep.Outside -> onOutside(target)
                RedditStep.Locked -> onLocked(target)
                RedditStep.Ignored -> Unit
            }
            return true
        }

        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = cover()

        override fun onPageCommitVisible(view: WebView, url: String?) = view.evaluateJavascript(REDDIT_LOOK_SCRIPT, null)

        override fun onPageFinished(view: WebView, url: String?) {
            settling.finished = true
            view.evaluateJavascript(REDDIT_LOOK_SCRIPT, null)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) fail(request.url.toString())
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            dead = true
            fail(address)
            return true // else the whole app ends with it
        }

        override fun doUpdateVisitedHistory(view: WebView, visited: String?, isReload: Boolean) {
            if (gone) return
            val at = index
            if (!touched || at < start) start = at
            if (visited != null) {
                // Reddit also changes pages without loading them, which no client is asked about before.
                if (touched && at > start && redditStep(visited, subs) == RedditStep.Locked) {
                    onLocked(visited)
                    return view.goBack()
                }
                val moved = redditPlace(visited) != redditPlace(address)
                address = visited
                if (moved) cover()
            }
            onChange(this@RedditVisit)
        }
    }

    private fun cover() {
        if (covered || gone || dead) return
        failed = false
        covered = true
        watch()
        onChange(this)
    }

    private fun watch() {
        settling.begin(SystemClock.elapsedRealtime())
        glance = null
        main.removeCallbacks(tick)
        main.post(tick)
    }

    private fun fail(at: String) {
        if (gone) return
        retry = at
        covered = true
        failed = true
        onChange(this)
    }

    /** One page back; false when it is at its beginning. */
    fun stepBack(): Boolean {
        if (!canStepBack) return false
        if (failed) {
            failed = false
            watch()
        }
        view.goBack()
        return true
    }

    fun again() {
        if (dead) return
        val at = if (failed) retry else address
        failed = false
        covered = true
        watch()
        view.loadUrl(at)
        onChange(this)
    }

    fun show() {
        if (awake || dead) return
        awake = true
        view.onResume()
        if (covered && !failed) watch()
    }

    fun putAway() {
        if (!awake) return
        awake = false
        leftAt = SystemClock.elapsedRealtime()
        main.removeCallbacks(tick)
        if (dead) return
        view.evaluateJavascript(REDDIT_QUIET_SCRIPT, null)
        view.onPause()
    }

    /** For good. The screen may still hold the view for a frame, so it goes a little [later]. */
    fun end(later: Boolean) {
        gone = true
        awake = false
        main.removeCallbacksAndMessages(null)
        if (later) main.postDelayed(::destroy, 500) else destroy()
    }

    private fun destroy() {
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    @Composable
    fun Content(name: String, modifier: Modifier = Modifier) = key(this) {
        Box(modifier.background(PageDark)) {
            if (!dead) WebPage(view)
            Cover(covered || failed, name)
        }
    }
}

private fun readGlance(raw: String?): PageLook? {
    val text = runCatching { JSONTokener(raw.orEmpty()).nextValue() as? String }.getOrNull().orEmpty()
    val parts = text.split('\n', limit = 4)
    if (parts.size < 4) return null
    return PageLook("${parts[0]} ${redditPlace(parts[1])}", parts[3], PageFill.valueOf(parts[2]))
}

/** The ground under every page of the feed until it draws itself: never white. */
internal val PageDark = Color(0xFF0F0F0F)

/** Lies over a page that is not fit to be seen yet, and keeps fingers off it. */
@Composable
internal fun Cover(shown: Boolean, name: String?, ground: Color = PageDark) {
    AnimatedVisibility(shown, enter = EnterTransition.None, exit = fadeOut(tween(140))) {
        Column(
            Modifier.fillMaxSize().background(ground).pointerInput(Unit) { detectTapGestures { } },
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spinner(Modifier.size(32.dp), color = Color(0xFFFF4500))
            if (!name.isNullOrEmpty()) Text(name, style = Theme[typography][body], color = Color(0xFFE7E9EA))
        }
    }
}

/** A web view that already lives, wherever it was before. */
@Composable
internal fun WebPage(view: WebView) = AndroidView(
    factory = {
        (view.parent as? ViewGroup)?.removeView(view)
        view
    },
    modifier = Modifier.fillMaxSize(),
)
