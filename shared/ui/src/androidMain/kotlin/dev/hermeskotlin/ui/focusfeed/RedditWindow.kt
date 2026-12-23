package dev.hermeskotlin.ui.focusfeed

import android.os.SystemClock
import android.webkit.WebView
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject

/** A place on the feed's page in its own pixels, which are dp, and how round its lower corners are. */
internal data class PagePlace(val x: Float, val y: Float, val width: Float, val height: Float, val corner: Float)

/**
 * Reddit's own site inside a window that the feed's page draws. The page has the frame, the search box and the
 * buttons, and says through `window.FocusReddit` what to open and where to lay it; an app without that object gets
 * plain links from the page instead. The page is told in turn when the site is there and whether it can step back.
 *
 * Page to app: `{op, url, name, subs, text, x, y, w, h, r}`, where op is `open` (from its beginning), `show` (as it was
 * left), `reload`, `subs`, `place`, `hide`, `close`, `back` or `text`; the last five need only their own values.
 * App to page, always with the `url` it is about: `{ev: state, at, back, loaded}`, `{ev: failed}`, `{ev: locked, at}`,
 * `{ev: edge}` (nothing left to step back to).
 */
internal class RedditWindow(
    private val newView: () -> WebView,
    private val onOutside: (String) -> Unit,
) {
    private var place by mutableStateOf<PagePlace?>(null)
    private var shown by mutableStateOf(false)
    private var name by mutableStateOf("")
    private var current by mutableStateOf<RedditVisit?>(null)

    /** The newest last. One more than the current one is kept, for the way back. */
    private val visits = mutableListOf<RedditVisit>()
    private var page: JavaScriptReplyProxy? = null
    private var subs = emptySet<String>()
    private var zoom = 100

    /** The site as it is on the screen; null when it isn't. */
    val visible: RedditVisit? get() = current?.takeIf { shown && place != null && !it.failed }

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
            fun side(name: String) = message.optDouble(name, 0.0).toFloat()
            place = PagePlace(side("x"), side("y"), side("w").coerceAtLeast(0f), side("h").coerceAtLeast(0f), side("r").coerceAtLeast(0f))
        }
        if (message.has("text")) {
            zoom = message.optInt("text", 100).coerceIn(80, 200)
            visits.forEach { if (!it.dead) it.view.settings.textZoom = zoom }
        }
        message.optJSONArray("subs")?.let { names ->
            subs = buildSet { for (i in 0 until names.length()) add(names.optString(i).lowercase()) }
            visits.forEach { it.subs = subs }
        }
        val url = message.optString("url")
        when (message.optString("op")) {
            "open" -> go(url, message) { !it.failed && !it.canStepBack && SystemClock.elapsedRealtime() - it.leftAt < KEPT_MS }
            "show" -> go(url, message) { true }
            "reload" -> {
                val there = visits.any { it.link == url && !it.dead }
                go(url, message) { true }?.let { if (there) it.again() }
            }
            "hide", "close" -> hide()
            "back" -> if (!stepBack()) tell(JSONObject().put("ev", "edge"))
        }
    }

    /** Puts [url] on the screen: as it was left when it is still there and [usable], else from its beginning. */
    private fun go(url: String, message: JSONObject, usable: (RedditVisit) -> Boolean): RedditVisit? {
        // Only Reddit's own addresses: this is no browser for whatever a page asks for.
        if (redditStep(url, subs) != RedditStep.Stay) return null
        name = message.optString("name")
        val same = visits.lastOrNull { it.link == url }
        val kept = same?.takeIf { !it.dead && usable(it) }
        val visit = kept ?: RedditVisit(newView().apply { settings.textZoom = zoom }, url, subs, ::locked, onOutside, ::changed)
        if (same != null && same !== visit) drop(same)
        visits.remove(visit)
        visits.add(visit)
        if (current !== visit) current?.putAway()
        current = visit
        shown = true
        visit.show()
        while (visits.size > KEPT) drop(visits.first())
        changed(visit)
        return visit
    }

    private fun drop(visit: RedditVisit) {
        visits.remove(visit)
        if (current === visit) current = null
        visit.end(later = true)
    }

    private fun hide() {
        shown = false
        current?.putAway()
    }

    /** One page back on the site; false when it is at its beginning. */
    fun stepBack(): Boolean = current?.takeIf { shown }?.stepBack() == true

    /** The feed's page is gone or loads again. */
    fun leave() {
        page = null
        hide()
    }

    fun end() {
        visits.forEach { it.end(later = false) }
        visits.clear()
        current = null
    }

    private fun locked(target: String) = tell(JSONObject().put("ev", "locked").put("at", target))

    private fun changed(visit: RedditVisit) {
        if (visit !== current) return
        tell(
            if (visit.failed) {
                JSONObject().put("ev", "failed")
            } else {
                JSONObject().put("ev", "state").put("at", visit.address).put("back", visit.canStepBack).put("loaded", if (visit.covered) 30 else 100)
            },
        )
    }

    private fun tell(event: JSONObject) {
        val about = current ?: return
        runCatching { page?.postMessage(event.put("url", about.link).toString()) }
    }

    @Composable
    fun BoxScope.Content() {
        val at = place ?: return
        visible?.Content(
            name,
            Modifier
                .align(Alignment.TopStart)
                .offset(at.x.dp, at.y.dp)
                .size(at.width.dp, at.height.dp)
                .clip(RoundedCornerShape(bottomStart = at.corner.dp, bottomEnd = at.corner.dp)),
        )
    }

    private companion object {
        /** A page left this shortly ago is there again at once. */
        const val KEPT_MS = 10 * 60_000L
        const val KEPT = 2
    }
}
