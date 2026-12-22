package dev.hermeskotlin.ui.focusfeed

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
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
import dev.hermeskotlin.ui.resources.focus_feed_open_in_browser
import dev.hermeskotlin.ui.resources.plugins_close_page
import org.jetbrains.compose.resources.stringResource

/** A web page opened from the feed, and whether the feed's filter was on (YouTube then stays closed). */
private data class ReadPage(val url: String, val filtered: Boolean)

/**
 * The feed in a WebView. Videos can fill the screen, web pages (a Hacker News article) open over the feed, which
 * stays as it was underneath, and YouTube and X links go to their own apps, where the user is signed in.
 */
@Composable
actual fun FocusFeedPage(url: String, onClose: () -> Unit) {
    val context = LocalContext.current
    val links by rememberUpdatedState(LocalUriHandler.current)
    val video = remember(context) { FullScreenVideo(context.findActivity()) }
    var reading by remember { mutableStateOf<ReadPage?>(null) }
    val feed = remember(url) {
        feedWebView(context, video).apply {
            // Tells the site it runs in this screen, which can open what it links to.
            settings.userAgentString = "${settings.userAgentString} FocusFeedApp/2"
            // The tap that opens a video was on the feed, not on the player inside it.
            settings.mediaPlaybackRequiresUserGesture = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (!request.isForMainFrame) return false
                    val link = request.url.toString()
                    when (focusFeedLink(link, url)) {
                        FocusFeedLink.Feed -> return false
                        FocusFeedLink.YouTube -> context.openInApp(YOUTUBE_APP, link) { links.openUri(link) }
                        FocusFeedLink.X -> context.openInApp(X_APP, link) { links.openUri(link) }
                        FocusFeedLink.Page -> view.evaluateJavascript("localStorage.getItem('ff.filter')") { on ->
                            reading = ReadPage(link, filtered = on != "\"0\"")
                        }
                        FocusFeedLink.Other -> runCatching { links.openUri(link) }
                    }
                    return true
                }
            }
            loadUrl(url)
        }
    }
    DisposableEffect(feed) {
        onDispose {
            video.leave()
            feed.destroy()
        }
    }
    PlatformBackHandler(enabled = true) {
        when {
            video.showing -> video.leave()
            feed.canGoBack() -> feed.goBack()
            else -> onClose()
        }
    }
    Box(Modifier.fillMaxSize().background(Theme[colors][background])) {
        AndroidView(factory = { feed }, modifier = Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing))
        reading?.let { page -> PageReader(page, video, onClose = { reading = null }) }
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
        AndroidView(factory = { view }, modifier = Modifier.weight(1f).fillMaxWidth())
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
