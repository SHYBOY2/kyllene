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

        fun step(link: String) = redditStep(link, allowed)
        for (open in listOf(
            "https://www.reddit.com/r/artificial/",
            "https://www.reddit.com/r/LocalLLaMA/search/?q=gemma&sort=new&t=week&restrict_sr=1",
            "https://www.reddit.com/search/?q=foldable%20phone&sort=top&t=year",
            "https://www.reddit.com/r/funny/comments/xyz/post/",
            "https://www.reddit.com/r/funny/s/AbCdEf",
            "https://www.reddit.com/comments/xyz/",
            "https://www.reddit.com/user/somebody/comments/xyz/post/",
            "https://i.redd.it/photo.jpg",
        )) assertEquals(RedditStep.Stay, step(open), open)
        for (shut in listOf(
            "https://www.reddit.com/",
            "https://www.reddit.com/?feed=home",
            "https://www.reddit.com/r/all/",
            "https://www.reddit.com/r/popular/",
            "https://www.reddit.com/r/funny/",
            "https://www.reddit.com/best/",
            "https://www.reddit.com/login/",
            "https://www.reddit.com/user/somebody/",
        )) assertEquals(RedditStep.Locked, step(shut), shut)
        assertEquals(RedditStep.Outside, step("https://example.com/article"))
        assertEquals(RedditStep.Outside, step("https://notreddit.com/r/artificial/"))
        assertEquals(RedditStep.Outside, step("https://out.reddit.com/t3_abc?url=https%3A%2F%2Fexample.com"))
        assertEquals(RedditStep.Ignored, step("reddit://reddit/r/artificial"))
        assertEquals(RedditStep.Ignored, step("intent://www.reddit.com/r/artificial#Intent;end"))
    }

    @Test
    fun siteIsWhatAPageCallsItsOrigin() {
        assertEquals("https://gateway.example:8444", focusFeedSite(feed))
        assertEquals("https://[fd00::1]:8444", focusFeedSite("https://[fd00::1]:8444/#top"))
    }

    @Test
    fun aPostIsOnePlaceUnderAllItsAddresses() {
        val post = redditPlace("https://www.reddit.com/r/Android/comments/1abc2d/some_title/?rdt=1")
        assertEquals(post, redditPlace("https://www.reddit.com/comments/1ABC2D/"))
        assertEquals("r/android", redditPlace("https://www.reddit.com/r/Android/?rdt=5"))
        assertEquals("LocalLLaMA", redditName("https://www.reddit.com/r/LocalLLaMA/comments/xyz/"))
        assertEquals(null, redditName("https://www.reddit.com/search/?q=r/android"))
        assertEquals(true, isRedditPage("https://www.reddit.com/search/?q=a"))
        assertEquals(false, isRedditPage("https://i.redd.it/photo.jpg"))
        assertEquals(false, isRedditPage("https://notreddit.com/r/android/"))
    }
}
