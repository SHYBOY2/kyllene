package dev.hermeskotlin.ui.focusfeed

import kotlin.test.Test
import kotlin.test.assertEquals

class PageSettlingTest {
    private val page = PageSettling()
    private var now = 1_000L

    /** Looks every 100 ms at what [look] gives for the time since the start; how long it took, and the verdict. */
    private fun run(look: (Long) -> PageLook?): Pair<Long, PageVerdict> {
        val start = now
        while (true) {
            val verdict = page.look(look(now - start), now)
            if (verdict != PageVerdict.Wait) return now - start to verdict
            now += 100
        }
    }

    private fun posts(document: String, layout: String = "same") = PageLook(document, layout, PageFill.Posts)

    @Test
    fun aPageIsShownOnceItsPiecesStandStill() {
        page.begin(now)
        val shown = run { t -> if (t < 700) null else posts("a", if (t < 1_500) "piece $t" else "done") }
        assertEquals(1_900L to PageVerdict.Show, shown)
    }

    @Test
    fun aPageThatNeverStandsStillIsShownAfterFourSeconds() {
        page.begin(now)
        assertEquals(4_500L to PageVerdict.Show, run { t -> if (t < 500) null else posts("a", "piece $t") })
    }

    @Test
    fun aBlankPageThatSendsOneOnStaysCovered() {
        page.begin(now)
        val shown = run { t -> if (t < 2_000) PageLook("check", "", PageFill.Blank) else posts("a") }
        assertEquals(2_400L to PageVerdict.Show, shown)
    }

    @Test
    fun thePageBeforeIsNotTakenForTheNewOne() {
        page.begin(now)
        run { posts("old") }
        page.begin(now)
        assertEquals(3_400L to PageVerdict.Show, run { t -> if (t < 3_000) posts("old") else posts("new") })
    }

    @Test
    fun aLinkThatLeadsNowhereGivesThePageBack() {
        page.begin(now)
        run { posts("old") }
        page.begin(now)
        assertEquals(8_000L to PageVerdict.Show, run { posts("old") })
        page.begin(now)
        page.finished = true
        assertEquals(1_500L to PageVerdict.Show, run { posts("old") })
    }

    @Test
    fun aSiteThatDoesNotAnswerIsGivenUp() {
        page.begin(now)
        assertEquals(20_000L to PageVerdict.GiveUp, run { null })
    }

    @Test
    fun aPageThatStopsAnsweringIsNotCoveredForever() {
        page.begin(now)
        assertEquals(8_000L to PageVerdict.Show, run { t -> if (t == 0L) posts("a") else null })
    }
}
