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
}
