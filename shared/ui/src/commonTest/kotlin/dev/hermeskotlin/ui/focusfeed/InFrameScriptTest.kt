package dev.hermeskotlin.ui.focusfeed

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InFrameScriptTest {
    @Test
    fun hearsOnlyTheFeed() {
        val script = inFrameScript("https://gateway.example:8444")
        assertTrue("var site = 'https://gateway.example:8444'" in script)
        assertFalse("SITE_ORIGIN" in script)
    }

    @Test
    fun anOddAddressCannotAddCode() {
        assertTrue("var site = 'https://a.example;alert(1)//'" in inFrameScript("https://a.example';alert(1)//"))
    }
}
