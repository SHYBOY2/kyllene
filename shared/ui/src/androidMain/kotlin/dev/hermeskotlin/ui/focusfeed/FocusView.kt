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

    private var asleep = false

    override fun onWindowVisibilityChanged(visibility: Int) = say(if (visibility != View.VISIBLE && staysAwake?.invoke() == true) View.VISIBLE else visibility)

    /** For a video that is started from its controls while the app is out of sight. True if the page has to wake up first. */
    fun wake(): Boolean {
        val slept = asleep
        if (slept) say(View.VISIBLE)
        return slept
    }

    /** Tells the page how it really is, once nothing plays any more. */
    fun rest() = say(windowVisibility)

    private fun say(visibility: Int) {
        asleep = visibility != View.VISIBLE
        super.onWindowVisibilityChanged(visibility)
    }
}
