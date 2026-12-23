package dev.hermeskotlin.ui.focusfeed

/** One look at a page: which document at which address it is, what stands where on the screen, and how much. */
internal data class PageLook(val document: String, val layout: String, val filled: PageFill)

internal enum class PageFill {
    /** Nothing to see yet, or a page that only sends one on. */
    Blank,

    /** Some page: an error, a question, an empty list. */
    Text,

    /** Posts or comments. */
    Posts,
}

internal enum class PageVerdict { Wait, Show, GiveUp }

/**
 * Decides when a page that is being loaded may be seen. Reddit's pages build in pieces, and until a new page is there
 * the browser keeps the one before it; both stay covered. Looks come every tenth of a second or so.
 */
internal class PageSettling {
    /** The document that was shown last: while it is still there, the new one is not. */
    private var shown: String? = null
    private var begun = 0L
    private var arrived = NOT_YET
    private var layout: String? = null
    private var unchangedSince = 0L

    /** The browser says that it is done; without a new document the way led nowhere. */
    var finished = false

    fun begin(now: Long) {
        begun = now
        arrived = NOT_YET
        layout = null
        finished = false
    }

    /** [look] is null when the page did not answer. */
    fun look(look: PageLook?, now: Long): PageVerdict {
        val there = look != null && look.document != shown
        if (arrived == NOT_YET) {
            if (!there) {
                return when {
                    shown == null -> if (now - begun >= LONGEST_LOAD) PageVerdict.GiveUp else PageVerdict.Wait
                    now - begun >= (if (finished) SHORT_WAY else LONGEST_WAY) -> PageVerdict.Show
                    else -> PageVerdict.Wait
                }
            }
            arrived = now
        }
        if (look != null && look.layout != layout) {
            layout = look.layout
            unchangedSince = now
        }
        val calm = when {
            look == null -> false
            look.filled == PageFill.Blank -> false
            else -> now - unchangedSince >= if (look.filled == PageFill.Posts) CALM_POSTS else CALM_TEXT
        }
        if (!calm && now - arrived < LONGEST_BUILD) return PageVerdict.Wait
        if (look == null) return if (now - arrived < 2 * LONGEST_BUILD) PageVerdict.Wait else PageVerdict.Show
        shown = look.document
        return PageVerdict.Show
    }

    private companion object {
        const val NOT_YET = -1L
        const val CALM_POSTS = 400L
        const val CALM_TEXT = 1_200L

        /** From the first piece of a page on; then it is shown as it is. */
        const val LONGEST_BUILD = 4_000L

        /** Until the first piece of a page that is opened. */
        const val LONGEST_LOAD = 20_000L

        /** The same for a link inside a page, which can stay where it is instead. */
        const val LONGEST_WAY = 8_000L
        const val SHORT_WAY = 1_500L
    }
}
