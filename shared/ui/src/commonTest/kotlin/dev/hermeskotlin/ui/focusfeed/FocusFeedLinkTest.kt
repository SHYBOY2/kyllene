package dev.hermeskotlin.ui.focusfeed

import kotlin.test.Test
import kotlin.test.assertEquals

class FocusFeedLinkTest {
    private val feed = "https://gateway.example:8444/"

    private fun kind(link: String) = focusFeedLink(link, feed)

    @Test
    fun feedKeepsTheGatewaysHostAndUsesItsOwnPort() {
        assertEquals(feed, focusFeedUrl("https://gateway.example"))
        assertEquals(feed, focusFeedUrl("http://gateway.example:9120/path"))
        assertEquals("https://[fd00::1]:8444/", focusFeedUrl("http://[fd00::1]:9120"))
    }

    @Test
    fun linksGoWhereTheyBelong() {
        assertEquals(FocusFeedLink.Feed, kind("https://gateway.example:8444/#top"))
        assertEquals(FocusFeedLink.YouTube, kind("https://www.youtube.com/"))
        assertEquals(FocusFeedLink.YouTube, kind("https://youtu.be/abcdefghijk?t=5"))
        assertEquals(FocusFeedLink.X, kind("https://x.com/someone/status/1"))
        assertEquals(FocusFeedLink.Page, kind("https://news.ycombinator.com/item?id=1"))
        assertEquals(FocusFeedLink.Page, kind("http://example.com:8080/a"))
        assertEquals(FocusFeedLink.Other, kind("mailto:someone@example.com"))
        assertEquals(FocusFeedLink.Other, kind("intent://example.com/#Intent;end"))
    }

    @Test
    fun redditStaysInTheApp() {
        assertEquals(FocusFeedLink.Page, kind("https://www.reddit.com/r/android/"))
        assertEquals(FocusFeedLink.Page, kind("https://www.reddit.com/login/"))
        // Its "open in the app" links are neither pages nor something the reader may start.
        assertEquals(FocusFeedLink.Other, kind("reddit://reddit/r/android"))
        assertEquals(FocusFeedLink.Other, kind("market://details?id=com.reddit.frontpage"))
    }

    @Test
    fun lookAlikesAreOrdinaryPages() {
        assertEquals(FocusFeedLink.Page, kind("https://notyoutube.com/"))
        assertEquals(FocusFeedLink.Page, kind("https://example.com/youtube.com"))
        assertEquals(FocusFeedLink.Page, kind("https://youtube.com@example.com/"))
        assertEquals(FocusFeedLink.Page, kind("https://gateway.example:84440/"))
    }

    @Test
    fun subredditExtractionAndLockWork() {
        val allowed = setOf("artificial", "localllama")
        assertEquals("artificial", subredditFromUrl("https://www.reddit.com/r/Artificial/top/?t=day"))
        assertEquals("localllama", subredditFromUrl("https://old.reddit.com/r/LocalLLaMA/comments/abc123/test/"))
        assertEquals(null, subredditFromUrl("https://www.reddit.com/r/all/"))
        assertEquals(null, subredditFromUrl("https://www.reddit.com/r/popular/"))
        assertEquals(null, subredditFromUrl("https://www.reddit.com/"))

        assertEquals(true, isAllowedRedditSub("https://www.reddit.com/r/artificial/", allowed))
        assertEquals(true, isAllowedRedditSub("https://www.reddit.com/r/LocalLLaMA/comments/xyz/post/", allowed))
        assertEquals(true, isAllowedRedditSub("https://www.reddit.com/comments/xyz/", allowed))
        assertEquals(true, isAllowedRedditSub("https://v.redd.it/abcdef123/DASH_720.mp4", allowed))
        assertEquals(true, isAllowedRedditSub("https://i.redd.it/photo.jpg", allowed))

        assertEquals(false, isAllowedRedditSub("https://www.reddit.com/", allowed))
        assertEquals(false, isAllowedRedditSub("https://www.reddit.com/r/all/", allowed))
        assertEquals(false, isAllowedRedditSub("https://www.reddit.com/r/popular/", allowed))
        assertEquals(false, isAllowedRedditSub("https://www.reddit.com/r/funny/", allowed))
        assertEquals(false, isAllowedRedditSub("https://www.reddit.com/best/", allowed))
        assertEquals(false, isAllowedRedditSub("reddit://reddit/r/artificial", allowed))
        assertEquals(false, isAllowedRedditSub("https://example.com/article", allowed))
    }
}
