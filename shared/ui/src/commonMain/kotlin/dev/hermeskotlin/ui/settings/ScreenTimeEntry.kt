package dev.hermeskotlin.ui.settings

/** Set by the Android app, which counts the time; where it is unset, Settings shows no "Screen time" row. */
object ScreenTimeEntry {
    var open: (() -> Unit)? = null
}
