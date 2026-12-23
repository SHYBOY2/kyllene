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

private val BLOCKED_SUBREDDITS = setOf("all", "popular", "home", "mod", "friends")

private fun pathOf(link: String): String {
    val afterScheme = link.substringAfter("://", "")
    val slash = afterScheme.indexOf('/')
    if (slash < 0) return "/"
    return afterScheme.substring(slash).takeWhile { it != '?' && it != '#' }.ifEmpty { "/" }
}

private fun isRedditHost(host: String): Boolean = host == "reddit.com" || host.endsWith(".reddit.com")

/** Extracts the lowercased subreddit name from a Reddit subreddit link, or null if not one. */
internal fun subredditFromUrl(link: String): String? {
    val scheme = link.substringBefore(':').lowercase()
    if (scheme != "https" && scheme != "http") return null
    if (!isRedditHost(focusFeedLinkHost(link))) return null
    val parts = pathOf(link).split('/').filter { it.isNotEmpty() }
    if (parts.size < 2 || parts[0].lowercase() != "r") return null
    val name = parts[1].lowercase()
    if (name in BLOCKED_SUBREDDITS || !name.matches(Regex("[a-z0-9_]{2,21}"))) return null
    return name
}

/**
 * Checks whether a main-frame link inside the subreddit-only Focus Feed viewer is allowed.
 * Keeps browsing inside [allowedSubs] and blocks r/all, r/popular, the home feed, and unlisted subreddits.
 */
internal fun isAllowedRedditSub(link: String, allowedSubs: Set<String>): Boolean {
    val scheme = link.substringBefore(':').lowercase()
    if (scheme != "https" && scheme != "http") return false
    val host = focusFeedLinkHost(link)
    val allowed = allowedSubs.map { it.lowercase() }.toSet()
    if (isRedditHost(host)) {
        val parts = pathOf(link).split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return false // Reddit home feed
        val first = parts[0].lowercase()
        if (first == "r") {
            val sub = parts.getOrNull(1)?.lowercase() ?: return false
            if (sub in BLOCKED_SUBREDDITS) return false
            return sub in allowed
        }
        return first in setOf("comments", "gallery", "media", "video", "poll", "s")
    }
    return host == "redd.it" || host.endsWith(".redd.it") ||
        host == "redditstatic.com" || host.endsWith(".redditstatic.com") ||
        host == "redditmedia.com" || host.endsWith(".redditmedia.com") ||
        host == "imgur.com" || host.endsWith(".imgur.com")
}
