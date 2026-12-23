package dev.hermeskotlin.android

import android.app.Notification
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.session.MediaController
import android.media.session.MediaSession
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.ContextCompat
import dev.hermeskotlin.ui.focusfeed.FocusFeedPage

/**
 * Debug builds only: the Focus Feed screen on any address, without a gateway. The build's emulator run opens a small
 * stand-in page with it (.github/focus-feed) to try the floating window, the sound of a locked phone and saved files.
 */
class FocusFeedTryActivity : ComponentActivity() {
    /** Moves the bar of the video's controls, for which adb has no command: `am broadcast -a ...TRY --el seek 5000`. */
    private val seek = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            val token = getSystemService(NotificationManager::class.java).activeNotifications
                .firstNotNullOfOrNull { it.notification.extras.getParcelable<MediaSession.Token>(Notification.EXTRA_MEDIA_SESSION) }
            if (token != null) MediaController(context, token).transportControls.seekTo(intent.getLongExtra("seek", 0))
        }
    }

    override fun onDestroy() {
        unregisterReceiver(seek)
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        ContextCompat.registerReceiver(this, seek, IntentFilter("dev.hermeskotlin.android.TRY"), ContextCompat.RECEIVER_EXPORTED)
        val url = intent.getStringExtra("url") ?: return finish()
        setContent { FocusFeedPage(url, onClose = ::finish) }
    }
}
