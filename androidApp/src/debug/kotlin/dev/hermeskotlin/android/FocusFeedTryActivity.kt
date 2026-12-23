package dev.hermeskotlin.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import dev.hermeskotlin.ui.focusfeed.FocusFeedPage

/**
 * Debug builds only: the Focus Feed screen on any address, without a gateway. The build's emulator run opens a small
 * stand-in page with it (.github/focus-feed) to try the floating window, the sound of a locked phone and saved files.
 */
class FocusFeedTryActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val url = intent.getStringExtra("url") ?: return finish()
        setContent { FocusFeedPage(url, onClose = ::finish) }
    }
}
