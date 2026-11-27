package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.OutingKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Goal-directed phone use (1.0.19): scrolling that brings nothing is not progress, and after a few of them she must choose something else. */
class PhoneGoalTest {

    private val scrollDid = PhoneSpace.Did("scrolled down", scrolled = true, moved = true)
    private fun screen(vararg labels: String) = Screen("app.pkg", 1080, 2520, labels.map { ScreenNode(text = it, bounds = Box(0, 0, 100, 100)) })

    private fun goal(words: String = "a good ramen place") = PhoneGoal(words, OutingKind.Kind.BROWSE)

    @Test
    fun `scrolls that bring nothing close scrolling after the limit, and nothing else is closed`() {
        val g = goal()
        repeat(PhoneGoal.MAX_AIMLESS - 1) {
            assertFalse(g.blocks(PhoneVerb.Scroll(true)))
            g.after(scrollDid, screen("something unrelated"))
        }
        assertFalse(g.blocks(PhoneVerb.Scroll(true)))
        g.after(scrollDid, screen("something unrelated"))
        assertTrue(g.blocks(PhoneVerb.Scroll(true)))
        assertTrue(g.blocks(PhoneVerb.Scroll(false)))
        assertFalse(g.blocks(PhoneVerb.Open(n = 1)))
        assertFalse(g.blocks(PhoneVerb.Back()))
        assertFalse(g.blocks(PhoneVerb.Search("ramen")))
        assertTrue(g.told().contains("your thumb will not go again"))
        assertEquals(1, g.refusals)
    }

    @Test
    fun `an outing to scroll a feed is allowed more scrolls than one to find something`() {
        val feed = PhoneGoal("her feed", OutingKind.Kind.SCROLL)
        repeat(PhoneGoal.MAX_AIMLESS_FEED - 1) {
            feed.after(scrollDid, screen("something unrelated"))
        }
        assertFalse(feed.blocks(PhoneVerb.Scroll(true)))
        feed.after(scrollDid, screen("something unrelated"))
        assertTrue(feed.blocks(PhoneVerb.Scroll(true)))
        assertTrue(PhoneGoal.MAX_AIMLESS_FEED > PhoneGoal.MAX_AIMLESS)
    }

    @Test
    fun `opening, a tab, a search, typing, watching and a way back that changed the screen are progress`() {
        for (did in listOf(
            PhoneSpace.Did("x", opened = "a post", moved = true),
            PhoneSpace.Did("x", tab = "search", moved = true),
            PhoneSpace.Did("x", searched = "ramen"),
            PhoneSpace.Did("x", typed = "hello"),
            PhoneSpace.Did("x", watchedMillis = 9_000),
            PhoneSpace.Did("x", back = true, moved = true)
        )) {
            val g = goal()
            repeat(3) { g.after(scrollDid, screen("nothing")) }
            assertEquals(3, g.aimless)
            g.after(did, screen("nothing"))
            assertEquals(did.toString(), 0, g.aimless)
            assertFalse(g.blocks(PhoneVerb.Scroll(true)))
        }
    }

    @Test
    fun `a tap that changed nothing is not progress`() {
        val g = goal()
        repeat(2) { g.after(scrollDid, screen("nothing")) }
        g.after(PhoneSpace.Did("x", opened = "a post", moved = false), screen("nothing"))
        assertEquals(2, g.aimless)
    }

    @Test
    fun `the words of her goal turning up on a screen for the first time is progress, again is not`() {
        val g = goal("ramen shinjuku")
        repeat(2) { g.after(scrollDid, screen("nothing")) }
        g.after(scrollDid, screen("best ramen in town"))
        assertEquals(0, g.aimless)
        g.after(scrollDid, screen("best ramen in town"))
        assertEquals(1, g.aimless)
        g.after(scrollDid, screen("ramen shinjuku guide"))
        assertEquals(0, g.aimless)
    }

    @Test
    fun `she is told how it stands before it closes`() {
        val g = goal()
        repeat(2) { g.after(scrollDid, screen("nothing")) }
        assertTrue(g.lines().contains("2 times in a row"))
        repeat(2) { g.after(scrollDid, screen("nothing")) }
        assertTrue(g.lines().contains("will not be made"))
    }
}
