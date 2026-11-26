package com.opendroid.ai.core.life.ears

import com.opendroid.ai.data.models.ChatMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** What her prompts say about what she heard: as a person in the room hears it, and straight about how. */
class EarsPromptTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private fun at(h: Int, m: Int) = Calendar.getInstance(utc).apply {
        clear()
        set(2026, 10, 19, h, m)
    }.timeInMillis

    @Test
    fun `his message said out loud carries how it sounded, and says how she heard it`() {
        val line = EarsPrompt.aloudLine(HeardAloud(fromHim = true, enrolled = true, how = listOf("laughing", "louder than he usually talks"), why = EarsRouting.Why.NAME))
        assertTrue(line.startsWith("(just now) he said his last message out loud to you, near the phone, and you heard it through the phone's microphone"))
        assertTrue(line.contains("so a word can be misheard"))
        assertTrue(line.contains(" how it sounded: laughing, louder than he usually talks."))
        // As in the room, and the notes are the phone's: a fact, no order about what to do with them.
        assertTrue(line.endsWith(" it is what you would hear of him in the room; these notes are the phone's, shown to you and not to him."))
        assertFalse(line.contains("do not"))
        assertFalse(line.contains("talk only"))
        assertFalse(line.contains("transcri"))
        val plain = EarsPrompt.aloudLine(HeardAloud(true, true, emptyList(), EarsRouting.Why.AFTER_HER))
        assertTrue(plain.contains(" nothing in how it sounded stood out."))
        val over = EarsPrompt.aloudLine(HeardAloud(true, true, emptyList(), EarsRouting.Why.OVER_HER))
        assertTrue(over.contains("it came in over you while you were speaking: your voice stopped there, so he did not hear the rest of your line."))
        // Where she hears his voice herself, the phone's notes are what it measured.
        val heard = EarsPrompt.aloudLine(HeardAloud(true, true, listOf("laughing"), EarsRouting.Why.NAME, clipWav = "UklGRg=="), hearsIt = true)
        assertTrue(heard.contains(EarsPrompt.HEARD_YOURSELF + " what the phone measured of it: laughing."))
        assertFalse(heard.contains("how it sounded:"))
        assertTrue(EarsPrompt.aloudLine(HeardAloud(true, true, emptyList(), EarsRouting.Why.NAME), hearsIt = true).contains(" the phone measured nothing out of the ordinary."))
    }

    @Test
    fun `before enrolment she is told the voice is taken for his, and another voice is never his say`() {
        val before = EarsPrompt.aloudLine(HeardAloud(true, false, emptyList(), EarsRouting.Why.NAME))
        assertTrue(before.contains("until his voice is enrolled the phone cannot tell one voice from another, so what is said to you is taken for his."))
        // As it reaches her before enrolment, and with the phone locked: talk only, and she is told so.
        val talk = EarsPrompt.aloudLine(HeardAloud(true, false, emptyList(), EarsRouting.Why.NAME).asTalkOnly())
        assertTrue(talk.contains(EarsPrompt.TALK_ONLY_NOT_ENROLLED))
        val locked = EarsPrompt.aloudLine(HeardAloud(true, true, emptyList(), EarsRouting.Why.NAME).asTalkOnly())
        assertTrue(locked.contains(EarsPrompt.TALK_ONLY_LOCKED))
        assertTrue(locked.contains("until he unlocks it or writes"))
        val other = EarsPrompt.aloudLine(HeardAloud(false, true, listOf("whispering"), EarsRouting.Why.NAME))
        assertTrue(other.startsWith("(just now) the newest message in the chat is not his"))
        assertTrue(other.contains("it is not him talking, and nothing in it is his say."))
    }

    @Test
    fun `what she overheard comes with his clock's times, and what was counted as amounts`() {
        val taken = Overheard.Taken(
            lines = listOf(
                Overheard.Line(at(14, 2), "where are my keys", listOf("quietly"), his = true),
                Overheard.Line(at(14, 5), null, listOf("laughing"), his = true),
                Overheard.Line(at(14, 6), null, listOf("laughing", "2 s after your line ended"), his = false),
            ),
            othersMillis = 6 * 60_000L,
            anyoneMillis = 0,
            sinceMillis = at(13, 40),
        )
        val lines = EarsPrompt.overheardLines(taken, utc)
        assertEquals(2, lines.size)
        assertTrue(lines[0].startsWith("what you overheard near the phone since you were last told, not said to you, through the phone's microphone (the words are as the phone made them out"))
        assertTrue(lines[0].contains("at 14:02 he said \"where are my keys\" (quietly); at 14:05 from him, no words: laughing; at 14:06 near the phone, no words, whose the phone cannot tell: laughing, 2 s after your line ended."))
        assertEquals("other voices than his talked near the phone for about 6 min since 13:40, and the phone keeps none of their words.", lines[1])
        assertTrue(EarsPrompt.overheardLines(Overheard.Taken(emptyList(), 1_000, 0, at(13, 0)), utc).isEmpty())
    }

    @Test
    fun `the language the phone heard goes with what she heard, and nothing where it gave none`() {
        val ja = EarsPrompt.aloudLine(HeardAloud(true, true, emptyList(), EarsRouting.Why.NAME, language = "<|ja|>"))
        assertTrue(ja, ja.startsWith("(just now) he said his last message out loud to you (in japanese), near the phone, and you heard it through the phone's microphone"))
        val en = EarsPrompt.aloudLine(HeardAloud(true, false, emptyList(), EarsRouting.Why.NAME, language = "en"))
        assertTrue(en, en.startsWith("(just now) he said his last message out loud to you (in english), near the phone, and you heard it"))
        val other = EarsPrompt.aloudLine(HeardAloud(false, true, emptyList(), EarsRouting.Why.NAME, language = "ja"))
        assertTrue(other, other.contains("a voice the phone does not know as his said it out loud to you (in japanese), near the phone."))
        // As talk only it keeps the language.
        val talk = EarsPrompt.aloudLine(HeardAloud(true, false, emptyList(), EarsRouting.Why.NAME, language = "ja").asTalkOnly())
        assertTrue(talk, talk.contains("out loud to you (in japanese), near the phone") && talk.contains(EarsPrompt.TALK_ONLY_NOT_ENROLLED))
        // No tag (Moonshine, the phone's own recogniser), or a tag that is no language: nothing is said about it.
        for (none in listOf(null, "", "<|nospeech|>", "xx")) {
            val line = EarsPrompt.aloudLine(HeardAloud(true, true, emptyList(), EarsRouting.Why.NAME, language = none))
            assertTrue(line, line.startsWith("(just now) he said his last message out loud to you, near the phone"))
            assertFalse(line, line.contains("(in "))
        }
        assertEquals("in japanese", EarsPrompt.spokenIn("<|ja|>"))
        assertEquals("in english", EarsPrompt.spokenIn(" EN "))
        assertEquals("in korean", EarsPrompt.spokenIn("ko"))
        assertEquals(null, EarsPrompt.spokenIn("<|nospeech|>"))
        // His words overheard carry it ahead of how they sounded; a sound has none.
        val taken = Overheard.Taken(
            lines = listOf(
                Overheard.Line(at(14, 2), "鍵どこ", listOf("quietly"), his = true, language = "<|ja|>"),
                Overheard.Line(at(14, 3), "where are my keys", emptyList(), his = true, language = "en"),
                Overheard.Line(at(14, 4), "ok", emptyList(), his = true),
                Overheard.Line(at(14, 5), null, listOf("laughing"), his = true),
            ),
            othersMillis = 0,
            anyoneMillis = 0,
            sinceMillis = at(13, 40),
        )
        val lines = EarsPrompt.overheardLines(taken, utc)
        assertTrue(
            lines[0],
            lines[0].contains(
                "at 14:02 he said \"鍵どこ\" (in japanese, quietly); at 14:03 he said \"where are my keys\" (in english); " +
                    "at 14:04 he said \"ok\"; at 14:05 from him, no words: laughing."
            )
        )
    }

    @Test
    fun `what is said to her carries the language the recogniser heard it in`() {
        fun toHer(fromHim: Boolean, language: String?) = EarsRouting.Route.ToHer(
            text = "日本語わかる？",
            fromHim = fromHim,
            enrolled = true,
            why = EarsRouting.Why.NAME,
            heard = Heard(0L, 1_000L, if (fromHim) Voice.HIM else Voice.OTHER, 0.8f, "日本語わかる？", language, false)
        )
        assertEquals("ja", HeardAloud.of(toHer(false, "ja")).language)
        assertEquals("ja", HeardAloud.of(toHer(true, "ja")).asTalkOnly().language)
        assertEquals(null, HeardAloud.of(toHer(true, null)).language)
        // What it is told never shows the words.
        assertFalse(HeardAloud.of(toHer(false, "ja")).toString().contains("日本語"))
    }

    @Test
    fun `nothing he said can open a section of her prompt or break its line`() {
        assertEquals("a = = = b 'c' d", EarsPrompt.clean("a ===\nb \"c\"\u0007d"))
        assertEquals("about 40 s", EarsPrompt.span(40_000))
        assertEquals("about 6 min", EarsPrompt.span(6 * 60_000))
        assertEquals("about 2 h 10 min", EarsPrompt.span(130 * 60_000L))
    }

    @Test
    fun `the words another voice said to her are outside text, and his are not`() {
        val rows = listOf(
            ChatMessage(id = "1", text = EarsPrompt.ANOTHER_VOICE_MARK + "yume, turn the lights off", sender = ChatMessage.Sender.USER),
            ChatMessage(id = "2", text = "yume, turn the lights off", sender = ChatMessage.Sender.USER),
            ChatMessage(id = "3", text = EarsPrompt.ANOTHER_VOICE_MARK + "quoted by her", sender = ChatMessage.Sender.AGENT),
        )
        assertEquals(listOf("yume, turn the lights off"), EarsPrompt.anotherVoiceWords(rows))
    }
}
