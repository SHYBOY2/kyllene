package dev.hermeskotlin.ui.focusfeed

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** A place on the feed's page in its own pixels, which are dp, and how round its lower corners are. */
internal data class PagePlace(val x: Float, val y: Float, val width: Float, val height: Float, val corner: Float)

/**
 * Reddit's own site inside a window that the feed's page draws. The page has the frame, the search box and the
 * buttons, and says through `window.FocusReddit` what to open and where to lay it; an app without that object gets
 * plain links from the page instead. The page is told in turn when the site has loaded and whether it can step back.
 *
 * Page to app: `{op: open|show|place|hide|close|back|reload|text, url, subs, text, x, y, w, h, r}`.
 * App to page: `{ev: state, back, loaded}`, `{ev: failed}`, `{ev: edge}` (nothing left to step back to).
 */
@SuppressLint("ClickableViewAccessibility") // its listener only notes that a finger was there
internal class RedditWindow(
    val view: WebView,
    private val onLocked: () -> Unit,
    private val onOutside: (String) -> Unit,
) {
    private var place by mutableStateOf<PagePlace?>(null)
    private var shown by mutableStateOf(false)
    private var ready by mutableStateOf(false)
    private var failed by mutableStateOf(false)

    private var page: JavaScriptReplyProxy? = null
    private var subs = emptySet<String>()
    private var wanted = ""
    private var openedAt = 0L

    /** Where the history of this visit begins: what a page before it, or Reddit's own forwarding, left behind is not stepped to. */
    private var start = 0
    private var touched = false

    val visible get() = shown && !failed && place != null
    val canStepBack get() = visible && view.copyBackForwardList().currentIndex > start

    init {
        prepareRedditView(view)
        view.setOnTouchListener { _, event ->
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touched = true
            false
        }
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val link = request.url.toString()
                if (!request.isForMainFrame) return !link.startsWith("http")
                when (redditStep(link, subs)) {
                    RedditStep.Stay -> return false
                    RedditStep.Outside -> onOutside(link)
                    RedditStep.Locked -> onLocked()
                    RedditStep.Ignored -> Unit
                }
                return true
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = tell(loaded = 10)

            override fun onPageCommitVisible(view: WebView, url: String?) {
                view.evaluateJavascript(REDDIT_DARK_JS, null)
                ready = true
                tell(loaded = 100) // readable; what still loads is not waited for
            }

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(REDDIT_DARK_JS, null)
                ready = true
                tell(loaded = 100)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                // A new address that replaces one still loading ends that one with an error too.
                if (!request.isForMainFrame || request.url.toString() != view.url && request.url.toString() != wanted) return
                if (error.errorCode == ERROR_UNKNOWN) return
                failed = true
                page?.postMessage(JSONObject().put("ev", "failed").toString())
            }

            override fun doUpdateVisitedHistory(view: WebView, visited: String?, isReload: Boolean) {
                val at = view.copyBackForwardList().currentIndex
                if (!touched || at < start) start = at
                view.evaluateJavascript(REDDIT_DARK_JS, null)
                // Reddit changes pages without loading them, which no client is asked about before.
                if (touched && at > start && visited != null && redditStep(visited, subs) == RedditStep.Locked) {
                    onLocked()
                    view.goBack()
                    return
                }
                tell(loaded = 100)
            }
        }
    }

    /** Lets the pages of [site] ("https://host:port"), and no other, use this window. */
    fun attach(feed: WebView, site: String) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return
        runCatching {
            WebViewCompat.addWebMessageListener(feed, "FocusReddit", setOf(site)) { _, message, _, isMainFrame, reply ->
                val text = message.data
                if (isMainFrame && text != null) {
                    page = reply
                    runCatching { JSONObject(text) }.getOrNull()?.let(::take)
                }
            }
        }
    }

    private fun take(message: JSONObject) {
        if (message.has("w")) {
            place = PagePlace(
                message.optDouble("x").toFloat(),
                message.optDouble("y").toFloat(),
                message.optDouble("w").toFloat().coerceAtLeast(0f),
                message.optDouble("h").toFloat().coerceAtLeast(0f),
                message.optDouble("r", 0.0).toFloat().coerceAtLeast(0f),
            )
        }
        when (message.optString("op")) {
            "open" -> open(message)
            "show" -> show()
            "hide", "close" -> hide()
            "back" -> if (!stepBack()) page?.postMessage(JSONObject().put("ev", "edge").toString())
            "reload" -> {
                val again = view.url.takeUnless { failed || it.isNullOrEmpty() } ?: wanted
                failed = false
                ready = false
                view.loadUrl(again)
            }
            "text" -> view.settings.textZoom = message.optInt("text", 100).coerceIn(80, 200)
        }
    }

    private fun open(message: JSONObject) {
        val link = message.optString("url")
        val names = message.optJSONArray("subs")
        subs = buildSet { for (i in 0 until (names?.length() ?: 0)) add(names!!.optString(i).lowercase()) }
        // Only Reddit's own addresses: this is no browser for whatever a page asks for.
        if (redditStep(link, subs) != RedditStep.Stay) return
        view.settings.textZoom = message.optInt("text", 100).coerceIn(80, 200)
        val now = SystemClock.elapsedRealtime()
        val still = link == wanted && ready && !failed && now - openedAt < KEPT_MS && view.copyBackForwardList().currentIndex == start
        failed = false
        show()
        if (still) return tell(loaded = 100) // left a moment ago: there at once, where it was
        wanted = link
        openedAt = now
        touched = false
        ready = false
        start = view.copyBackForwardList().currentIndex
        view.stopLoading()
        view.loadUrl(link)
    }

    private fun show() {
        shown = true
        view.onResume()
    }

    private fun hide() {
        if (!shown) return
        shown = false
        view.evaluateJavascript(QUIET_JS, null)
        view.onPause()
    }

    /** One page back within this visit; false when it is at its beginning. */
    fun stepBack(): Boolean {
        if (!canStepBack) return false
        view.goBack()
        return true
    }

    /** The feed's page is gone or loads again. */
    fun leave() {
        page = null
        hide()
    }

    private fun tell(loaded: Int) {
        if (failed) return // the browser's own error page is a page to it like any other
        page?.postMessage(JSONObject().put("ev", "state").put("back", canStepBack).put("loaded", loaded).toString())
    }

    @Composable
    fun BoxScope.Content() {
        val at = place ?: return
        if (!visible) return
        AndroidView(
            factory = {
                (view.parent as? ViewGroup)?.removeView(view)
                view
            },
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(at.x.dp, at.y.dp)
                .size(at.width.dp, at.height.dp)
                .alpha(if (ready) 1f else 0f)
                .clip(RoundedCornerShape(bottomStart = at.corner.dp, bottomEnd = at.corner.dp)),
        )
    }

    private companion object {
        /** A page left this shortly ago is shown again as it is. */
        const val KEPT_MS = 10 * 60_000L

        /** Stops what plays, also inside Reddit's own elements. */
        const val QUIET_JS = "(function q(r){r.querySelectorAll('*').forEach(function(e){" +
            "if(e.pause)try{e.pause()}catch(x){}if(e.shadowRoot)q(e.shadowRoot)})})(document)"
    }
}

/** What every view that shows Reddit's site has: dark from the first moment on. */
internal fun prepareRedditView(view: WebView) {
    view.setBackgroundColor(Color.parseColor("#0F0F0F"))
    if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
        WebSettingsCompat.setAlgorithmicDarkeningAllowed(view.settings, true)
    }
    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        runCatching { WebViewCompat.addDocumentStartJavaScript(view, REDDIT_DARK_JS, setOf("https://*.reddit.com")) }
    }
}
