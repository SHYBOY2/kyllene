package dev.hermeskotlin.ui.focusfeed

/** One video of the list that the feed's page plays from. */
internal data class FocusTrack(val id: String, val title: String, val channel: String)

/** The page's video, as the page told it last. */
internal data class FocusPlaying(
    val track: FocusTrack,
    val positionMs: Long,
    val lengthMs: Long,
    val playing: Boolean,
    val muted: Boolean,
    val rate: Float,
    val aspect: Double,
    /** What the user chose: a floating window when the app is left, and sound that goes on in a locked phone. */
    val floats: Boolean,
    val lasts: Boolean,
    val next: List<FocusTrack>,
    /** When it was told, on the clock that also runs while the phone sleeps. */
    val at: Long,
) {
    /** Where it is by [now]: the page tells only every few seconds. */
    fun positionAt(now: Long): Long {
        val run = if (playing) ((now - at).coerceAtLeast(0) * rate).toLong() else 0
        val there = positionMs + run
        return if (lengthMs > 0) there.coerceAtMost(lengthMs) else there
    }
}

internal enum class FocusLeave {
    /** Nothing plays. */
    Nothing,

    /** The sound goes on without the picture. */
    Sound,

    /** The user is done with it. */
    Pause,
}

/** What happens to the video as the app goes off the screen; [wasFloating] in its small window until just now. */
internal fun focusLeave(playing: FocusPlaying?, wasPlaying: Boolean, screenOff: Boolean, wasFloating: Boolean): FocusLeave = when {
    playing == null || !wasPlaying -> FocusLeave.Nothing
    // The small window goes away while the screen is on: its cross was tapped.
    wasFloating && !screenOff -> FocusLeave.Pause
    playing.lasts && !playing.muted -> FocusLeave.Sound
    else -> FocusLeave.Pause
}

/** The shape of the small window as a fraction; Android refuses anything slimmer or flatter than these. */
internal fun floatingShape(aspect: Double): Pair<Int, Int> {
    val shape = if (aspect.isNaN() || aspect <= 0.0) 16.0 / 9 else aspect
    return (shape.coerceIn(0.42, 2.38) * 1000).toInt() to 1000
}

/** The path a file may be saved from: the feed's own files and nothing else. */
internal fun isFocusFile(path: String): Boolean = Regex("/api/save/[A-Za-z0-9_-]{11}/[a-z0-9]{2,6}/file").matches(path)

/** A file name without anything that would lead out of its folder. */
internal fun focusFileName(name: String): String =
    name.map { if (it < ' ' || it in "/\\:*?\"<>|") ' ' else it }.joinToString("").trim(' ', '.').take(150).ifEmpty { "video" }
