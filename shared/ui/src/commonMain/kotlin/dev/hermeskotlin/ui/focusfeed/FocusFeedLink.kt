package dev.hermeskotlin.ui.focusfeed

/** Where a link on the Focus Feed screen leads. */
internal enum class FocusFeedLink {
    /** The feed's own site: stays in its view. */
    Feed,

    /** YouTube's own pages: its app, where the user is signed in. Closed while the feed's filter is on. */
    YouTube,

    /** X: its app too, for the same reason. */
    X,

    /** Any other web page: read inside the app, over the feed. */
    Page,

    /** Mail, phone numbers and the like: whichever app takes them. */
    Other,
}

internal fun focusFeedLink(link: String, feed: String): FocusFeedLink {
    if (link.startsWith(feed)) return FocusFeedLink.Feed
    val scheme = link.substringBefore(':').lowercase()
    if (scheme != "https" && scheme != "http") return FocusFeedLink.Other
    val host = focusFeedLinkHost(link)
    fun isAt(site: String) = host == site || host.endsWith(".$site")
    return when {
        isAt("youtube.com") || isAt("youtu.be") || isAt("youtube-nocookie.com") -> FocusFeedLink.YouTube
        isAt("x.com") || isAt("twitter.com") -> FocusFeedLink.X
        else -> FocusFeedLink.Page
    }
}

/** The host alone: no sign-in part, port, path or query. */
internal fun focusFeedLinkHost(link: String): String =
    link.substringAfter("://").takeWhile { it !in "/?#\\" }.substringAfterLast('@').substringBefore(':').lowercase()
