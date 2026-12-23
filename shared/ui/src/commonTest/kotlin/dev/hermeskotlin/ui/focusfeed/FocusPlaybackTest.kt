package dev.hermeskotlin.ui.focusfeed

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusPlaybackTest {
    private val video = FocusPlaying(
        track = FocusTrack("abcdefghijk", "A video", "A channel"),
        positionMs = 10_000, lengthMs = 60_000, playing = true, muted = false, rate = 1.5f, aspect = 16.0 / 9,
        floats = true, lasts = true, previous = emptyList(), next = emptyList(), at = 1_000,
    )

    @Test
    fun thePositionRunsOnUntilTheEnd() {
        assertEquals(13_000, video.positionAt(3_000))
        assertEquals(60_000, video.positionAt(900_000))
        assertEquals(10_000, video.copy(playing = false).positionAt(3_000))
        assertEquals(10_000, video.positionAt(0))
    }

    private fun leave(video: FocusPlaying?, wanted: Boolean = true, screenOff: Boolean = false, wasFloating: Boolean = false, soundOnly: Boolean = false) =
        focusLeave(video, wanted, screenOff, wasFloating, soundOnly)

    @Test
    fun aLockedPhoneAndALeftAppPlayOn() {
        assertEquals(FocusLeave.Stay, leave(video, screenOff = true))
        assertEquals(FocusLeave.Stay, leave(video, screenOff = true, wasFloating = true))
        assertEquals(FocusLeave.Stay, leave(video.copy(floats = false)))
    }

    @Test
    fun closingTheFloatingWindowPausesButItsSoundOnlyButtonDoesNot() {
        assertEquals(FocusLeave.Pause, leave(video, wasFloating = true))
        assertEquals(FocusLeave.Stay, leave(video, wasFloating = true, soundOnly = true))
    }

    @Test
    fun aPausedMutedOrSwitchedOffVideoStaysSilent() {
        assertEquals(FocusLeave.Nothing, leave(video, wanted = false, screenOff = true))
        assertEquals(FocusLeave.Nothing, leave(null, screenOff = true))
        assertEquals(FocusLeave.Pause, leave(video.copy(muted = true), screenOff = true))
        assertEquals(FocusLeave.Pause, leave(video.copy(lasts = false), screenOff = true))
    }

    @Test
    fun theFloatingWindowKeepsToTheShapesAndroidTakes() {
        assertEquals(1777 to 1000, floatingShape(16.0 / 9))
        assertEquals(2380 to 1000, floatingShape(4.0))
        assertEquals(420 to 1000, floatingShape(0.1))
        assertEquals(1777 to 1000, floatingShape(Double.NaN))
    }

    @Test
    fun onlyTheFeedsOwnFilesAreSaved() {
        assertTrue(isFocusFile("/api/save/abc_EFG-ijk/v720/file"))
        assertFalse(isFocusFile("/api/save/abc_EFG-ijk/v720/file?x=1"))
        assertFalse(isFocusFile("//elsewhere.example/api/save/abc_EFG-ijk/v720/file"))
        assertFalse(isFocusFile("/api/save/../v720/file"))
        assertEquals("a b c.mp4", focusFileName("a/b\\c.mp4"))
        assertEquals("etc", focusFileName("../etc"))
        assertEquals("video", focusFileName("..."))
    }
}
