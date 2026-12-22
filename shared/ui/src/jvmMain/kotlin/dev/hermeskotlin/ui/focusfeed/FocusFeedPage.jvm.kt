package dev.hermeskotlin.ui.focusfeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalUriHandler

/** On the desktop the feed opens in the browser. */
@Composable
actual fun FocusFeedPage(url: String, onClose: () -> Unit) {
    val links = LocalUriHandler.current
    LaunchedEffect(url) {
        runCatching { links.openUri(url) }
        onClose()
    }
}
