package dev.hermeskotlin.ui.focusfeed

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.webkit.WebView

/**
 * A web view whose page can stay awake out of sight. A page that is told it is hidden has its video stopped by the
 * browser, so while [staysAwake] says so it isn't told. The word can come before the app itself hears that it was left.
 */
@SuppressLint("ViewConstructor")
internal class FocusView(context: Context) : WebView(context) {
    var staysAwake: (() -> Boolean)? = null

    override fun onWindowVisibilityChanged(visibility: Int) = super.onWindowVisibilityChanged(told(visibility))

    /** What the page is told; what fills the screen for it is another view, which has to say the same. */
    fun told(visibility: Int) = if (visibility != View.VISIBLE && staysAwake?.invoke() == true) View.VISIBLE else visibility

    /** For a video that is started from its controls while the app is out of sight. */
    fun wake() = super.onWindowVisibilityChanged(View.VISIBLE)

    /** Tells the page how it really is, once nothing plays any more. */
    fun rest() = super.onWindowVisibilityChanged(windowVisibility)
}
