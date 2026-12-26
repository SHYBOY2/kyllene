package dev.hermeskotlin.ui.focusfeed

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.composables.icons.lucide.ArrowLeft
import com.composables.icons.lucide.ExternalLink
import com.composables.icons.lucide.Lucide
import com.composables.icons.lucide.X
import com.composeunstyled.Text
import com.composeunstyled.theme.Theme
import dev.hermeskotlin.designsystem.HermesTheme
import dev.hermeskotlin.designsystem.PureBlack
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

private fun parseAllowedSubs(rawJson: String?): Set<String> =
    Regex("[A-Za-z0-9_]{2,21}")
        .findAll(rawJson.orEmpty())
        .map { it.value.lowercase() }
        .filter { it !in setOf("null", "all", "popular", "home", "mod", "friends") }
        .toSet()

/**
 * The feed in a WebView. Videos can fill the screen, web pages (a Hacker News article) open over the feed, which
 * stays as it was underneath, and YouTube and X links go to their own apps, where the user is signed in. Reddit's own
 * site shows in the window the feed draws for it, see [RedditWindow].
 */
@Composable
actual fun FocusFeedPage(url: String, onClose: () -> Unit) {
    // Its pages are dark whatever the app is, and so is everything around them.
    HermesTheme(PureBlack) {
        DarkBars()
        FocusFeed(url, onClose)
    }
}

/** Light signs on the phone's bars for as long as this is on the screen. */
@Composable
private fun DarkBars() {
    val window = LocalContext.current.findActivity()?.window ?: return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val status = bars.isAppearanceLightStatusBars
        val navigation = bars.isAppearanceLightNavigationBars
        bars.isAppearanceLightStatusBars = false
        bars.isAppearanceLightNavigationBars = false
        onDispose {
            bars.isAppearanceLightStatusBars = status
            bars.isAppearanceLightNavigationBars = navigation
        }
    }
}

@Composable
private fun FocusFeed(url: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val links by rememberUpdatedState(LocalUriHandler.current)
    val video = remember(context) { FullScreenVideo(context.findActivity()) }
    var reading by remember { mutableStateOf<ReadPage?>(null) }
    var pane by remember { mutableStateOf<RedditVisit?>(null) }
    // The feed's own page is there; and how many views it has used up.
    var ready by remember { mutableStateOf(false) }
    // The feed's page could not be loaded at all.
    var failed by remember { mutableStateOf(false) }
    var life by remember { mutableIntStateOf(0) }

    // An article that a post links to opens over Reddit; YouTube and X go to their apps, as from the feed.
    fun openOutside(link: String) {
        when (focusFeedLink(link, url)) {
            FocusFeedLink.YouTube -> context.openInApp(YOUTUBE_APP, link) { links.openUri(link) }
            FocusFeedLink.X -> context.openInApp(X_APP, link) { links.openUri(link) }
            FocusFeedLink.Page -> reading = ReadPage(link, filtered = false)
            FocusFeedLink.Feed, FocusFeedLink.Other -> Unit
        }
    }

    val window = remember(context) { RedditWindow({ feedWebView(context, video, profile = READER_PROFILE) }, ::openOutside) }
    val player = remember(context, url) { (context.findActivity() as? ComponentActivity)?.let { FocusPlayer(it, focusFeedSite(url), leaveFull = video::leave) } }
    val feed = remember(url, life) {
        feedWebView(context, video).apply {
            // Tells the site it runs in this screen, which can open what it links to. From 5 on, YouTube's frames obey it too.
            settings.userAgentString = "${settings.userAgentString} FocusFeedApp/${if (reachFrames(focusFeedSite(url))) 5 else 4}"
            // The tap that opens a video was on the feed, not on the player inside it.
            settings.mediaPlaybackRequiresUserGesture = false
            window.attach(this, focusFeedSite(url))
            player?.attach(this)
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                    failed = false
                    window.leave()
                }

                override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                    if (request.isForMainFrame) failed = true
                }

                override fun onPageCommitVisible(view: WebView, url: String?) {
                    ready = true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    ready = true
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    ready = false
                    life++
                    return true // else the whole app ends with it
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val link = request.url.toString()
                    when (focusFeedLink(link, url)) {
                        FocusFeedLink.Feed -> return false
                        FocusFeedLink.YouTube -> context.openInApp(YOUTUBE_APP, link) { links.openUri(link) }
                        FocusFeedLink.X -> context.openInApp(X_APP, link) { links.openUri(link) }
                        FocusFeedLink.Page -> if (isRedditPage(link)) {
                            view.evaluateJavascript("localStorage.getItem('ff.rdallowed')") { raw ->
                                val subs = parseAllowedSubs(raw) + setOfNotNull(subredditFromUrl(link))
                                if (redditStep(link, subs) == RedditStep.Stay) {
                                    pane?.end(later = true)
                                    pane = RedditVisit(
                                        feedWebView(context, video, profile = READER_PROFILE),
                                        link,
                                        subs,
                                        onLocked = { Toast.makeText(context, "Only your subreddits open here", Toast.LENGTH_SHORT).show() },
                                        onOutside = ::openOutside,
                                    )
                                } else {
                                    reading = ReadPage(link, filtered = false)
                                }
                            }
                        } else {
                            view.evaluateJavascript("localStorage.getItem('ff.filter')") { on ->
                                reading = ReadPage(link, filtered = on != "\"0\"")
                            }
                        }
                        // Mail and phone links only: a stored post must not start another app's actions, or this one's.
                        FocusFeedLink.Other -> if (link.startsWith("mailto:", true) || link.startsWith("tel:", true)) {
                            runCatching { links.openUri(link) }
                        }
                    }
                    return true
                }
            }
            loadUrl(url)
        }
    }
    DisposableEffect(player) {
        player?.begin()
        onDispose { player?.end() }
    }
    val covered = pane != null || reading != null
    DisposableEffect(player, covered) {
        player?.covered = covered
        onDispose {}
    }
    val site = window.visible?.view
    DisposableEffect(feed, site) {
        video.page = site ?: feed
        onDispose { video.leave() }
    }
    DisposableEffect(feed) {
        onDispose { feed.destroy() }
    }
    DisposableEffect(window) {
        onDispose {
            video.leave()
            pane?.end(later = false)
            window.end()
        }
    }
    PlatformBackHandler(enabled = pane == null && reading == null) {
        when {
            video.showing -> video.leave()
            window.stepBack() -> Unit
            feed.canGoBack() -> feed.goBack()
            else -> onClose()
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            key(feed) { WebPage(feed) }
            Cover(!ready, name = null, ground = Color.Black)
            if (failed) {
                Text(
                    "Focus Feed did not open. Tap to try again.",
                    style = Theme[typography][body],
                    color = Color.White,
                    modifier = Modifier.fillMaxSize().background(Color.Black).clickable {
                        failed = false
                        ready = false
                        life++
                    }.padding(24.dp),
                )
            }
            with(window) { Content() }
        }
        pane?.let { visit ->
            RedditPane(
                visit = visit,
                video = video,
                onClose = {
                    visit.end(later = true)
                    pane = null
                },
                onOpenExternal = { runCatching { links.openUri(visit.address) } },
            )
        }
        reading?.let { page -> PageReader(page, video, onClose = { reading = null }) }
    }
}

/** Reddit's site over the whole feed, for when its page can't lay it into a window of its own. */
@Composable
private fun RedditPane(visit: RedditVisit, video: FullScreenVideo, onClose: () -> Unit, onOpenExternal: () -> Unit) {
    DisposableEffect(visit) {
        visit.show()
        val feed = video.page
        video.page = visit.view
        onDispose {
            video.leave()
            video.page = feed
        }
    }
    PlatformBackHandler(enabled = true) {
        when {
            video.showing -> video.leave()
            visit.stepBack() -> Unit
            else -> onClose()
        }
    }
    val name = redditName(visit.address)?.let { "r/$it" } ?: "Reddit"
    Column(Modifier.fillMaxSize().background(Theme[colors][background]).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BarButton(Lucide.X, stringResource(Res.string.plugins_close_page), onClick = onClose)
            BarButton(Lucide.ArrowLeft, stringResource(Res.string.common_back), onClick = { if (!visit.stepBack()) onClose() })
            Text(
                name,
                style = Theme[typography][body],
                color = Theme[colors][text],
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            BarButton(Lucide.ExternalLink, stringResource(Res.string.focus_feed_open_in_browser), onClick = onOpenExternal)
        }
        if (visit.failed) {
            Text(
                "Reddit did not open. Tap to try again.",
                style = Theme[typography][body],
                color = Theme[colors][text],
                modifier = Modifier.fillMaxWidth().clickable(onClick = { if (visit.dead) onClose() else visit.again() }).padding(24.dp),
            )
        } else {
            visit.Content(name, Modifier.weight(1f).fillMaxWidth())
        }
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
    var there by remember(page) { mutableStateOf(false) }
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

                override fun onPageCommitVisible(view: WebView, url: String?) {
                    there = true
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    there = true
                }

                override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                    onClose()
                    return true // else the whole app ends with it
                }

                override fun doUpdateVisitedHistory(view: WebView, visited: String?, isReload: Boolean) {
                    if (!visited.isNullOrEmpty()) address = visited
                }
            }
            // A PDF or other file is not a page: it goes to the browser, instead of loading here for ever.
            setDownloadListener { link, _, _, _, _ ->
                there = true
                if (link.startsWith("https://") || link.startsWith("http://")) runCatching { links.openUri(link) }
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
        Box(Modifier.weight(1f).fillMaxWidth().background(PageDark)) {
            key(view) { WebPage(view) }
            Cover(!there, focusFeedLinkHost(page.url).removePrefix("www."))
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun feedWebView(context: Context, video: FullScreenVideo, profile: String? = null) = FocusView(
    // The app's own window theme is a light one, which would ask every page for its light look.
    ContextThemeWrapper(context, android.R.style.Theme_Material_NoActionBar),
).apply {
    // Cookies of its own: the dashboard's pages empty the shared jar when they close. Must come first.
    if (profile != null && WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
        ProfileStore.getInstance().getOrCreateProfile(profile)
        WebViewCompat.setProfile(this, profile)
    }
    layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    setBackgroundColor(PageDark.toArgb()) // white until the first page draws, otherwise
    settings.javaScriptEnabled = true
    settings.domStorageEnabled = true
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    webChromeClient = video
}

/** Puts [inFrameScript] into YouTube's frames of the feed at [site]; false when this phone's web view can't. */
private fun WebView.reachFrames(site: String): Boolean = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT) &&
    runCatching { WebViewCompat.addDocumentStartJavaScript(this, inFrameScript(site), IN_FRAME_SITES) }.isSuccess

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
