package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OwnLifeLink
import com.opendroid.ai.core.life.phone.PhoneTime
import com.opendroid.ai.core.mind.BeatPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.19: that her hands on his phone reach her in every route, and that the true reason reaches her where they do not. */
class HandsReachHerTest {
    private val offer = PhoneTime.Offer(apps = listOf("tiktok", "youtube"), minutesLeft = 600, free = true, asks = false)
    private val scroll = setOf(OutingKind.Kind.READ, OutingKind.Kind.SCROLL, OutingKind.Kind.WATCH, OutingKind.Kind.BROWSE)
    private fun life(phone: PhoneTime.Offer? = offer, runnable: Set<OutingKind.Kind> = scroll, why: OwnLifeLink.ScreenWhy = OwnLifeLink.ScreenWhy.NONE, needs: Boolean = false) =
        PersonaOwnTime.Life(nowMillis = 0L, runnable = runnable, maxMinutes = 15, maxSteps = 12, cap = 150, left = 100, phone = phone, screenNeedsHim = needs, screenWhy = why)

    @Test
    fun `with her hands connected the stream and the moment both offer scroll and watch`() {
        for (inStream in listOf(false, true)) {
            val go = PersonaOwnTime.goLine(life(), inStream)!!
            assertTrue(go, go.contains("go: scroll <app>"))
            assertTrue(go, go.contains("on his phone, in any of its apps"))
            assertFalse(go, go.contains("not in his apps or on his screen"))
        }
    }

    @Test
    fun `with her hands off the stream rules say why, as the moment does`() {
        for (inStream in listOf(false, true)) {
            val go = PersonaOwnTime.goLine(life(phone = null, runnable = setOf(OutingKind.Kind.READ), needs = true), inStream)!!
            assertTrue(go, go.contains(PersonaOwnTime.SCREEN_NEEDS_HIM))
        }
        assertTrue(PersonaOwnTime.SCREEN_NEEDS_HIM.contains("restricted settings"))
    }

    @Test
    fun `the reason is told even where nothing else is runnable`() {
        val go = PersonaOwnTime.goLine(life(phone = null, runnable = emptySet(), needs = true), inStream = true)
        assertNotNull(go)
        assertTrue(go!!.contains(PersonaOwnTime.SCREEN_NEEDS_HIM))
        assertNull(PersonaOwnTime.goLine(life(phone = null, runnable = emptySet()), inStream = true))
    }

    @Test
    fun `his lend switch off and no app found are told as they are`() {
        val off = PersonaOwnTime.goLine(life(phone = null, why = OwnLifeLink.ScreenWhy.LEND_OFF), inStream = true)!!
        assertTrue(off, off.contains(PersonaOwnTime.SCREEN_LEND_OFF))
        val none = PersonaOwnTime.goLine(life(phone = null, why = OwnLifeLink.ScreenWhy.NO_APPS), inStream = true)!!
        assertTrue(none, none.contains(PersonaOwnTime.SCREEN_NO_APPS))
        assertTrue(PersonaOwnTime.streamLeftLines(life(phone = null, why = OwnLifeLink.ScreenWhy.NO_HANDS)).contains(PersonaOwnTime.SCREEN_NEEDS_HIM))
    }

    @Test
    fun `a reply is told it has hands too, or why not`() {
        val with = PersonaOwnTime.lifeReplyLines(OwnLifeLink.ForReply(done = emptyList(), doing = null, phone = offer), 0L).joinToString("\n")
        assertTrue(with, with.contains("Your hands are on his phone in a reply too"))
        assertTrue(with, with.contains("<< go: scroll <app>"))
        val without = PersonaOwnTime.lifeReplyLines(
            OwnLifeLink.ForReply(done = emptyList(), doing = null, screenWhy = OwnLifeLink.ScreenWhy.NO_HANDS), 0L
        ).joinToString("\n")
        assertTrue(without, without.contains(PersonaOwnTime.SCREEN_NEEDS_HIM))
        assertFalse(without, without.contains("Your hands are on his phone in a reply too"))
        val doing = PersonaOwnTime.lifeReplyLines(OwnLifeLink.ForReply(done = emptyList(), doing = "on tiktok", onHisScreen = true), 0L).joinToString("\n")
        assertFalse(doing, doing.contains("That ends it"))
    }

    @Test
    fun `a go line among the thoughts of a reply is read like one in a moment`() {
        val go = PersonaOwnTime.goInThoughts("hm\ngo: scroll tiktok\nnote to self")
        assertNotNull(go)
        assertTrue(go!!.runs)
        assertEquals("scroll tiktok", go.words)
        assertNull(PersonaOwnTime.goInThoughts("go: stop"))
        assertNull(PersonaOwnTime.goInThoughts("only a thought"))
        assertEquals("watch youtube", PersonaOwnTime.goInThoughts("go: scroll tiktok\ngo: watch youtube")!!.words)
    }

    @Test
    fun `where her own life is off the stream rules say it is his switch and what it holds`() {
        val rules = BeatPrompt.rules(hearsSound = false, ownLife = false, actions = true)
        assertTrue(rules, rules.contains(BeatPrompt.OWN_LIFE_OFF))
        assertTrue(BeatPrompt.OWN_LIFE_OFF.contains("scroll, tap, watch and type there yourself"))
        assertFalse(BeatPrompt.rules(hearsSound = false, ownLife = true, actions = true).contains(BeatPrompt.OWN_LIFE_OFF))
    }

    @Test
    fun `no line of her prompt says she cannot see his screen, and the reply route says she scrolls and taps`() {
        fun prompt(inOwnTime: Boolean, inStream: Boolean, onOuting: Boolean, onLook: Boolean = false, sees: Boolean = false, actions: Boolean = true) =
            PersonaPrompts.chatSystemPrompt(
                card = "You are Yume.", ownerName = "Sam", autoModeLabel = "OFF", relevantContext = "", notes = "",
                deviceActivity = emptyList(), screenshotAttached = false, ownActions = actions, inOwnTime = inOwnTime,
                inStream = inStream, onOuting = onOuting, onLook = onLook, seesScreenshots = sees
            )
        val all = listOf(
            prompt(false, false, false), prompt(false, false, false, sees = true), prompt(true, true, false),
            prompt(true, false, false), prompt(false, false, true), prompt(false, false, true, onLook = true)
        )
        for (p in all) assertFalse(p, p.contains("You cannot see his screen"))
        assertTrue(prompt(false, false, false).contains("scroll, tap, type and go back there"))
        assertTrue(prompt(false, false, false, sees = true).contains("you scroll, tap, type and go back yourself"))
    }
}
