package dev.hermeskotlin.ui.focusfeed

import androidx.compose.runtime.Composable

/** The port the gateway's machine serves the Focus Feed website on. */
private const val FOCUS_FEED_PORT = 8444

/** The Focus Feed lives beside the gateway: the same host over HTTPS, on its own port. */
internal fun focusFeedUrl(gateway: String): String {
    val authority = gateway.substringAfter("://").substringBefore('/')
    val host = if (authority.startsWith('[')) authority.substringBefore(']') + "]" else authority.substringBefore(':')
    return "https://$host:$FOCUS_FEED_PORT/"
}

/** The Focus Feed website, full-screen. It is its own site, so the gateway sign-in is never lent to it. */
@Composable
expect fun FocusFeedPage(url: String, onClose: () -> Unit)
