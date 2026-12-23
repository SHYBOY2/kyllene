package dev.hermeskotlin.ui.focusfeed

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.ExternalLink
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import com.composeunstyled.Text
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.designsystem.background
import dev.hermeskotlin.designsystem.body
import dev.hermeskotlin.designsystem.colors
import dev.hermeskotlin.designsystem.text
import dev.hermeskotlin.designsystem.typography
import dev.hermeskotlin.ui.PlatformBackHandler
import dev.hermeskotlin.ui.chat.BarButton
import dev.hermeskotlin.ui.resources.Res
import dev.hermeskotlin.ui.resources.common_back
import dev.hermeskotlin.ui.resources.focus_feed_open_in_browser
import dev.hermeskotlin.ui.resources.plugins_close_page
import org.jetbrains.compose.resources.stringResource

/** A web page opened from the feed, and whether the feed's filter was on (YouTube then stays closed). */
private data class ReadPage(val url: String, val filtered: Boolean)

/** State for the single reused, subreddit-locked browser pane inside Focus Feed. */
private data class RedditPane(val url: String, val currentSub: String, val allowedSubs: Set<String>)

private fun parseAllowedSubs(rawJson: String?, currentSub: String): Set<String> {
    val parsed = Regex("[A-Za-z0-9_]{2,21}")
        .findAll(rawJson.orEmpty())
        .map { it.value.lowercase() }
        .filter { it !in setOf("null", "all", "popular", "home", "mod", "friends") }
        .toSet()
    return parsed + currentSub.lowercase()
}

/**
 * The feed in a WebView. Videos can fill the screen, web pages (a Hacker News article) open over the feed, which
 * stays as it was underneath, and YouTube and X links go to their own apps, where the user is signed in. Reddit's own
 * site shows in the window the feed draws for it, see [RedditWindow].
 */
@Composable
actual fun FocusFeedPage(url: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val links by rememberUpdatedState(LocalUriHandler.current)
    val video = remember(context) { FullScreenVideo(context.findActivity()) }
    var reading by remember { mutableStateOf<ReadPage?>(null) }
    var redditPane by remember { mutableStateOf<RedditPane?>(null) }
    val currentRedditPane by rememberUpdatedState(redditPane)

    fun showLocked() = Toast.makeText(context, "Only your subreddits open here. Add this one to read it.", Toast.LENGTH_SHORT).show()

    // An article that a post links to opens over Reddit; YouTube and X go to their apps, as from the feed.
    fun openOutside(link: String) {
        when (focusFeedLink(link, url)) {
            FocusFeedLink.YouTube -> context.openInApp(YOUTUBE_APP, link) { links.openUri(link) }
            FocusFeedLink.X -> context.openInApp(X_APP, link) { links.openUri(link) }
            FocusFeedLink.Page -> reading = ReadPage(link, filtered = false)
            FocusFeedLink.Feed, FocusFeedLink.Other -> Unit
        }
    }

    val window = remember(context) {
        RedditWindow(feedWebView(context, video, profile = READER_PROFILE), onLocked = ::showLocked, onOutside = ::openOutside)
    }
    // The viewer for links to Reddit outside that window; most visits never need it.
    val redditView = remember(context) {
        lazy(LazyThreadSafetyMode.NONE) {
            feedWebView(context, video, profile = READER_PROFILE).apply {
                prepareRedditView(this)
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                        val link = request.url.toString()
                        val active = currentRedditPane ?: return true
                        if (!request.isForMainFrame) return !link.startsWith("http")
                        when (redditStep(link, active.allowedSubs)) {
                            RedditStep.Stay -> Unit
                            RedditStep.Outside -> {
                                openOutside(link)
                                return true
                            }
                            RedditStep.Locked -> {
                                showLocked()
                                return true
                            }
                            RedditStep.Ignored -> return true
                        }
                        val sub = subredditFromUrl(link)
                        if (sub != null && sub != active.currentSub) {
                            redditPane = active.copy(url = link, currentSub = sub)
                        }
                        return false
                    }

                    override fun onPageCommitVisible(view: WebView, url: String?) {
                        view.evaluateJavascript(REDDIT_DARK_JS, null)
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        view.evaluateJavascript(REDDIT_DARK_JS, null)
                    }

                    override fun doUpdateVisitedHistory(view: WebView, visited: String?, isReload: Boolean) {
                        val active = currentRedditPane ?: return
                        if (!visited.isNullOrEmpty()) {
                            val sub = subredditFromUrl(visited) ?: active.currentSub
                            redditPane = active.copy(url = visited, currentSub = sub)
                        }
                        view.evaluateJavascript(REDDIT_DARK_JS, null)
                    }
                }
            }
        }
    }
    val feed = remember(url) {
        feedWebView(context, video).apply {
            // Tells the site it runs in this screen, which can open what it links to.
            settings.userAgentString = "${settings.userAgentString} FocusFeedApp/2"
            // The tap that opens a video was on the feed, not on the player inside it.
            settings.mediaPlaybackRequiresUserGesture = false
            window.attach(this, focusFeedSite(url))
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) = window.leave()

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val link = request.url.toString()
                    when (focusFeedLink(link, url)) {
                        FocusFeedLink.Feed -> return false
                        FocusFeedLink.YouTube -> context.openInApp(YOUTUBE_APP, link) { links.openUri(link) }
                        FocusFeedLink.X -> context.openInApp(X_APP, link) { links.openUri(link) }
                        FocusFeedLink.Page -> {
                            val sub = subredditFromUrl(link)
                            if (sub != null) {
                                view.evaluateJavascript("localStorage.getItem('ff.rdallowed')") { raw ->
                                    val pane = RedditPane(link, sub, parseAllowedSubs(raw, sub))
                                    redditPane = pane
                                    redditView.value.loadUrl(link)
                                }
                            } else {
                                view.evaluateJavascript("localStorage.getItem('ff.filter')") { on ->
                                    reading = ReadPage(link, filtered = on != "\"0\"")
                                }
                            }
                        }
                        FocusFeedLink.Other -> runCatching { links.openUri(link) }
                    }
                    return true
                }
            }
            loadUrl(url)
        }
    }
    DisposableEffect(window.visible) {
        video.page = if (window.visible) window.view else feed
        onDispose { video.leave() }
    }
    DisposableEffect(feed, redditView, window) {
        onDispose {
            video.leave()
            if (redditView.isInitialized()) redditView.value.destroy()
            window.view.destroy()
            feed.destroy()
        }
    }
    PlatformBackHandler(enabled = redditPane == null && reading == null) {
        when {
            video.showing -> video.leave()
            window.stepBack() -> Unit
            feed.canGoBack() -> feed.goBack()
            else -> onClose()
        }
    }
    Box(Modifier.fillMaxSize().background(Theme[colors][background])) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            AndroidView(factory = { feed }, modifier = Modifier.fillMaxSize())
            with(window) { Content() }
        }
        redditPane?.let { pane ->
            SubredditPane(
                pane = pane,
                view = redditView.value,
                video = video,
                onClose = {
                    redditView.value.stopLoading()
                    redditPane = null
                },
                onOpenExternal = { runCatching { links.openUri(pane.url) } },
            )
        }
        reading?.let { page -> PageReader(page, video, onClose = { reading = null }) }
    }
}

/** Single reused WebView locked to the user's allowed subreddits inside Focus Feed. */
@Composable
private fun SubredditPane(
    pane: RedditPane,
    view: WebView,
    video: FullScreenVideo,
    onClose: () -> Unit,
    onOpenExternal: () -> Unit,
) {
    DisposableEffect(view) {
        val feed = video.page
        video.page = view
        onDispose {
            video.leave()
            video.page = feed
        }
    }
    PlatformBackHandler(enabled = true) {
        when {
            video.showing -> video.leave()
            view.canGoBack() -> view.goBack()
            else -> onClose()
        }
    }
    Column(Modifier.fillMaxSize().background(Theme[colors][background]).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BarButton(Lucide.X, stringResource(Res.string.plugins_close_page), onClick = onClose)
            BarButton(
                Lucide.ArrowLeft,
                stringResource(Res.string.common_back),
                onClick = { if (view.canGoBack()) view.goBack() else onClose() },
            )
            Text(
                "r/${pane.currentSub}",
                style = Theme[typography][body],
                color = Theme[colors][text],
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            BarButton(
                Lucide.ExternalLink,
                stringResource(Res.string.focus_feed_open_in_browser),
                onClick = onOpenExternal,
            )
        }
        AndroidView(
            factory = {
                (view.parent as? ViewGroup)?.removeView(view)
                view
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

/**
 * One web page over the feed (an article, Reddit), with its way back: Back walks the page's own history first,
 * then closes it. A site the user signs in to there stays signed in.
 */
@Composable
private fun PageReader(page: ReadPage, video: FullScreenVideo, onClose: () -> Unit) {
    val context = LocalContext.current
    val links by rememberUpdatedState(LocalUriHandler.current)
    var address by remember(page) { mutableStateOf(page.url) }
    val view = remember(page) {
        feedWebView(context, video, profile = READER_PROFILE).apply {
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val link = request.url.toString()
                    // Pages only: nothing here may start another app by itself.
                    return when (focusFeedLink(link, page.url)) {
                        FocusFeedLink.Other -> true
                        FocusFeedLink.YouTube -> request.isForMainFrame && page.filtered
                        else -> false
                    }
                }

                override fun doUpdateVisitedHistory(view: WebView, visited: String?, isReload: Boolean) {
                    if (!visited.isNullOrEmpty()) address = visited
                }
            }
            loadUrl(page.url)
        }
    }
    DisposableEffect(view) {
        val feed = video.page
        video.page = view
        onDispose {
            video.leave()
            video.page = feed
            view.destroy()
        }
    }
    PlatformBackHandler(enabled = true) {
        when {
            video.showing -> video.leave()
            view.canGoBack() -> view.goBack()
            else -> onClose()
        }
    }
    Column(Modifier.fillMaxSize().background(Theme[colors][background]).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BarButton(Lucide.X, stringResource(Res.string.plugins_close_page), onClick = onClose)
            Text(
                focusFeedLinkHost(address).removePrefix("www."),
                style = Theme[typography][body],
                color = Theme[colors][text],
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            BarButton(
                Lucide.ExternalLink,
                stringResource(Res.string.focus_feed_open_in_browser),
                onClick = { runCatching { links.openUri(address) } },
            )
        }
        AndroidView(
            factory = {
                (view.parent as? ViewGroup)?.removeView(view)
                view
            },
            modifier = Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun feedWebView(context: Context, video: FullScreenVideo, profile: String? = null) = WebView(context).apply {
    // Cookies of its own: the dashboard's pages empty the shared jar when they close. Must come first.
    if (profile != null && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        ProfileStore.getInstance().getOrCreateProfile(profile)
        WebViewCompat.setProfile(this, profile)
    }
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    webChromeClient = video
    if (video.page == null) video.page = this
}

/** Opens [link] in the app [name], or hands it to [otherwise] when that isn't installed. */
private fun Context.openInApp(name: String, link: String, otherwise: () -> Unit) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        runCatching(otherwise)
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private const val READER_PROFILE = "focus-feed-pages"
private const val YOUTUBE_APP = "com.google.android.youtube"
private const val X_APP = "com.twitter.android"

internal const val REDDIT_DARK_JS = """
(function() {
  try {
    var root = document.documentElement;
    if (!root) return;
    root.classList.remove('theme-light');
    root.classList.add('theme-dark');
    root.style.colorScheme = 'dark';
    var id = 'ff-reddit-dark';
    if (!document.getElementById(id)) {
      var st = document.createElement('style');
      st.id = id;
      st.textContent = [
        ':root, html, body { color-scheme: dark !important; background: #0f0f0f !important; color: #f1f1f1 !important;',
        '  --color-neutral-background: #0f0f0f !important;',
        '  --color-neutral-background-strong: #0f0f0f !important;',
        '  --color-neutral-background-medium: #161618 !important;',
        '  --color-neutral-background-weak: #161618 !important;',
        '  --color-neutral-background-hover: #222226 !important;',
        '  --color-neutral-content: #f1f1f1 !important;',
        '  --color-neutral-content-strong: #ffffff !important;',
        '  --color-neutral-content-weak: #a1a1aa !important;',
        '  --color-neutral-border: #27272a !important;',
        '  --color-neutral-border-weak: #27272a !important;',
        '  --color-ui-canvas: #0f0f0f !important; }',
        'body { margin-top: 0 !important; padding-top: 0 !important; }',
        'shreddit-header, reddit-header-small, reddit-header-large, shreddit-top-bar, header.v2, #header-container { display: none !important; height: 0 !important; }',
        'shreddit-ad-post, ad-event-tracker, [promoted], [data-testid="ad-slot"] { display: none !important; }',
        'xpromo-app-selector, xpromo-bottom-sheet, shreddit-async-loader[bundlename*="xpromo"], shreddit-async-loader[bundlename*="app_selector"], shreddit-experience-tree, a[href*="open_in_app"], faceplate-tracker[noun="get_app_button"] { display: none !important; }',
        'shreddit-app { --shreddit-header-height: 0px !important; }'
      ].join(' ');
      (document.head || root).appendChild(st);
    }
    var obsKey = '__ffObs';
    if (!window[obsKey] && document.body) {
      window[obsKey] = new MutationObserver(function() {
        document.querySelectorAll('shreddit-ad-post, xpromo-bottom-sheet, xpromo-app-selector, reddit-header-small, reddit-header-large, shreddit-header').forEach(function(el) {
          el.style.setProperty('display', 'none', 'important');
        });
      });
      window[obsKey].observe(document.body, { childList: true, subtree: true });
    }
  } catch (e) {}
})();
"""
