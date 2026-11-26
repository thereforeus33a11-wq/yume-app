package com.opendroid.ai.core.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [AliasResolver.resolveWhole]: an alias counts only when the message is nothing else.
 * [AliasResolver.resolve], which also finds an alias inside a sentence, is left as it was.
 */
class AliasResolverWholeMessageTest {

    private fun whole(input: String) = AliasResolver.resolveWhole(input)

    @Test
    fun `an alias from the table matches with or without please, an article or my`() {
        assertEquals("TOGGLE_FLASHLIGHT", whole("flashlight")?.action)
        assertEquals("TOGGLE_FLASHLIGHT", whole("Flashlight!")?.action)
        assertEquals("on", whole("turn on the flashlight")?.baseParams?.get("state"))
        assertEquals("off", whole("please turn off my flashlight")?.baseParams?.get("state"))
        assertEquals("TAKE_SCREENSHOT", whole("take a screenshot please")?.action)
        assertEquals("TAKE_SCREENSHOT", whole("screenshot now")?.action)
        assertEquals("LOCK_SCREEN", whole("lock my phone")?.action)
        assertEquals("OPEN_APP", whole("open the camera")?.action)
        assertEquals("READ_NOTES", whole("show my notes")?.action)
        assertEquals("CLEAR_CLIPBOARD", whole("clear the clipboard for me")?.action)
    }

    @Test
    fun `an alias inside a sentence does not match, where the stock resolver finds it`() {
        for (input in listOf(
            "what do you see in me", "i left the wifi on at home", "remember this screen from last night",
            "you could take a screenshot of that face", "that was a do not disturb kind of day",
            "max volume is how i like you"
        )) {
            assertNull(input, whole(input))
        }
        // The stock resolver is unchanged and still looks inside the sentence.
        assertEquals("TOGGLE_WIFI", AliasResolver.resolve("i left the wifi on at home")?.action)
    }

    @Test
    fun `a word that is also ordinary talk has to stand alone`() {
        assertEquals("LOCK_SCREEN", whole("sleep")?.action)
        assertEquals("LOCK_SCREEN", whole("Sleep.")?.action)
        assertNull(whole("sleep now"))
        assertNull(whole("please sleep"))
        assertNull(whole("the light"))
        assertEquals("SET_VOLUME", whole("silent mode")?.action)
        assertNull(whole("silent mode please"))

        assertTrue(AliasResolver.isTalkWord("Sleep."))
        assertTrue(AliasResolver.isTalkWord("silent mode"))
        assertFalse(AliasResolver.isTalkWord("flashlight"))
        assertFalse(AliasResolver.isTalkWord("sleep now"))
    }

    @Test
    fun `a level is read only when the message is the level`() {
        assertEquals(mapOf("level" to "30"), whole("set brightness to 30%")?.baseParams)
        assertEquals(mapOf("level" to "60"), whole("brightness 60")?.baseParams)
        assertEquals(mapOf("level" to "100"), whole("brightness 250")?.baseParams)
        assertEquals(mapOf("level" to "50"), whole("set brightness")?.baseParams)
        assertEquals(mapOf("type" to "media", "level" to "40"), whole("volume to 40")?.baseParams)
        assertEquals(mapOf("type" to "media", "level" to "70"), whole("set the volume at 70 percent")?.baseParams)

        for (input in listOf(
            "the volume was at 40 when i left", "brightness 60 hurts my eyes", "i turned 30 and my brightness faded"
        )) {
            assertNull(input, whole(input))
        }
        // The stock resolver takes any sentence with the word and a number.
        assertEquals("SET_BRIGHTNESS", AliasResolver.resolve("brightness 60 hurts my eyes")?.action)
    }

    @Test
    fun `a switching verb or a state around one alias word is a command, with the state it names`() {
        assertEquals(mapOf("state" to "toggle"), whole("toggle wifi")?.baseParams)
        assertEquals(mapOf("state" to "on"), whole("switch on the torch")?.baseParams)
        assertEquals(mapOf("state" to "off"), whole("switch off the torch")?.baseParams)
        assertEquals(mapOf("state" to "off"), whole("turn bluetooth off")?.baseParams)
        assertEquals(mapOf("state" to "on"), whole("tethering on")?.baseParams)
        assertEquals(mapOf("state" to "on"), whole("turn on the light")?.baseParams)
        // The device named after the word makes it an order as well.
        assertEquals("SET_VOLUME", whole("mute the phone")?.action)
        assertEquals("LOCK_SCREEN", whole("lock my device")?.action)
        // No state to set: "on" runs the alias as it is.
        assertEquals("OPEN_APP", whole("turn on camera")?.action)
        // And "off" asks for the opposite of what the alias does, so it is no shortcut.
        assertNull(whole("turn off mute"))
        assertNull(whole("disable lock"))
        assertNull(whole("turn off silent"))
        // A word that is no alias is no command.
        assertNull(whole("turn on the charm"))
        assertNull(whole("enable it"))
    }

    @Test
    fun `a question is not a shortcut, except a question about the screen`() {
        for (input in listOf(
            "what's the weather", "whats the weather?", "weather?", "who do i talk to most",
            "what are my preferences", "what's in clipboard", "is the wifi on", "flashlight?"
        )) {
            assertNull(input, whole(input))
        }
        for (input in listOf("what's on my screen", "what's on my screen?", "what do you see", "what do you see?")) {
            assertEquals(input, "ANALYZE_SCREENSHOT", whole(input)?.action)
        }
        // "do not disturb" opens like a question and is none.
        assertEquals("TOGGLE_DND", whole("do not disturb")?.action)
        // A polite request is a command, and its question mark belongs to the politeness.
        assertEquals("TAKE_SCREENSHOT", whole("can you take a screenshot?")?.action)
        assertNull(whole("can you verify silent mode is on?"))
    }

    @Test
    fun `a youtube search spans the message`() {
        assertEquals(
            AliasResolver.ActionHint("PLAY_YOUTUBE", mapOf("query" to "lofi beats")),
            whole("open youtube and search lofi beats")
        )
        assertEquals("cat videos", whole("search cat videos on youtube")?.baseParams?.get("query"))
        assertNull(whole("youtube"))
    }

    @Test
    fun `a fact dictated after remember this is not the screen shortcut`() {
        assertEquals("READ_AND_REMEMBER_SCREEN", whole("remember this")?.action)
        assertNull(whole("remember this: my locker code is 4512"))
        assertNull(whole(""))
        assertNull(whole("   "))
        assertNull(whole("the"))
    }

    @Test
    fun `a question about the screen is recognised with more words behind it`() {
        for (input in listOf(
            "read my screen", "Read the screen.", "read my screen and tell me what it says",
            "read screen, what does the error mean", "what's on my screen right now", "whats on screen today",
            "look at my screen and tell me who wrote", "describe my screen in detail please",
            "analyze screen for me", "screenshot and analyze this page", "what do you see there"
        )) {
            assertTrue(input, AliasResolver.opensWithScreenQuestion(input))
        }
        // The phrase has to open the message, as whole words.
        for (input in listOf(
            "can't read my screen in this light", "i read screens all day", "read my screenplay",
            "take a screenshot", "screenshot", "remember this screen", "what did you see", ""
        )) {
            assertFalse(input, AliasResolver.opensWithScreenQuestion(input))
        }
        // Whether more follows is all it adds: the whole-message matcher is as it was.
        assertNull(whole("read my screen and tell me what it says"))
        assertEquals("ANALYZE_SCREENSHOT", whole("read my screen")?.action)
    }

    @Test
    fun `a follow-up phrase can be left to whoever he is talking to`() {
        val last = "TOGGLE_FLASHLIGHT"
        assertEquals("off", AliasResolver.resolveContextual("stop it", last, null)?.baseParams?.get("state"))
        assertNull(AliasResolver.resolveContextual("stop it", last, null, AliasResolver.talkFollowUps))
        assertNull(AliasResolver.resolveContextual("no, stop it please", last, null, AliasResolver.talkFollowUps))
        assertNull(AliasResolver.resolveContextual("start it", last, null, AliasResolver.talkFollowUps))
        assertEquals(
            "off",
            AliasResolver.resolveContextual("turn it off", last, null, AliasResolver.talkFollowUps)?.baseParams?.get("state")
        )
    }
}
