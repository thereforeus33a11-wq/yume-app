package com.opendroid.ai.core.persona

import com.opendroid.ai.core.voice.SpeechTextNormalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Her reply spoken while she writes it, and never a line she keeps to herself or a command. */
class PersonaLiveSpeechTest {

    /** Streams [reply] in pieces of [step] characters; returns what was said early. */
    private fun stream(reply: String, step: Int = 1): Pair<PersonaLiveSpeech, List<String>> {
        val said = ArrayList<String>()
        val live = PersonaLiveSpeech { said += it }
        var i = 0
        while (i < reply.length) {
            i = minOf(reply.length, i + step)
            live.onStreamed(reply.substring(0, i))
        }
        return live to said
    }

    @Test
    fun `finished sentences are said while the rest is still coming`() {
        val (live, said) = stream("hey. you there?\nwhatever")
        assertEquals(listOf("hey.", "you there?"), said)
        assertEquals("whatever", live.rest("hey. you there?\nwhatever"))
    }

    @Test
    fun `a line she keeps to herself is never said, early or late`() {
        val reply = "<< he is cute when he tries\nok fine. go"
        val (live, said) = stream(reply)
        assertTrue(said.none { "cute" in it })
        assertEquals(listOf("ok fine."), said)
        assertEquals("go", live.rest("ok fine. go"))
    }

    @Test
    fun `a thought behind a name label or a quote is never said`() {
        for (reply in listOf("Yume: << secret thing. really\nhi.", "\"<< secret thing. really\nhi.", "yume: \"<< secret thing.\nhi.")) {
            val (_, said) = stream(reply)
            assertTrue(reply, said.none { "secret" in it })
        }
    }

    @Test
    fun `a command line is never said`() {
        val reply = "sure. watch this.\n>> flashlight on"
        val (live, said) = stream(reply)
        assertEquals(listOf("sure.", "watch this."), said)
        assertNull(live.rest("sure. watch this."))
    }

    @Test
    fun `half a marker holds the line back`() {
        val said = ArrayList<String>()
        val live = PersonaLiveSpeech { said += it }
        live.onStreamed("<")
        live.onStreamed("< not for him. at all. ")
        assertTrue(said.isEmpty())
    }

    @Test
    fun `a name label in front of said text is taken off`() {
        val (_, said) = stream("Yume: hi there. ok")
        assertEquals(listOf("hi there."), said)
    }

    @Test
    fun `nothing more is said early once a reasoning tag shows up`() {
        val (live, said) = stream("let me think. hmm </think> real answer. done")
        assertEquals(listOf("let me think."), said)
        assertFalse(said.any { "real answer" in it })
        // The reply as it stands no longer begins with what was said: nothing more is said.
        assertNull(live.rest("real answer. done"))
    }

    @Test
    fun `a reply that changed at the end is not said again`() {
        val (live, said) = stream("hello there. more")
        assertEquals(listOf("hello there."), said)
        assertNull(live.rest("something else entirely"))
    }

    @Test
    fun `nothing said early means the whole reply is said at the end`() {
        val (live, said) = stream("just one line no stop")
        assertTrue(said.isEmpty())
        assertFalse(live.spokeEarly)
        assertEquals("just one line no stop", live.rest("just one line no stop"))
    }

    @Test
    fun `japanese stops end a sentence without a space`() {
        val (live, said) = stream("ねえ。なにしてんの")
        assertEquals(listOf("ねえ。"), said)
        assertEquals("なにしてんの", live.rest("ねえ。なにしてんの"))
    }

    @Test
    fun `a decimal point does not end a sentence`() {
        val (_, said) = stream("it took 3.5 hours")
        assertTrue(said.isEmpty())
    }

    @Test
    fun `the stretch after the last finished sentence waits for the end`() {
        val (live, said) = stream("ok. so...")
        assertEquals(listOf("ok."), said)
        assertEquals("so...", live.rest("ok. so..."))
    }

    @Test
    fun `chunks of any size say the same`() {
        val reply = "hey. you there?\n<< ugh\nfine. whatever\n>> open spotify"
        val one = stream(reply, 1).second
        val big = stream(reply, 7).second
        assertEquals(one.joinToString(" "), big.joinToString(" ").let { it })
        assertTrue(one.none { "ugh" in it || "spotify" in it })
    }

    @Test
    fun `a gesture in what is left at the end keeps its opening star, so it is not said`() {
        val reply = "fine. *rolls eyes* whatever"
        val (live, said) = stream(reply)
        assertEquals(listOf("fine."), said)
        val rest = live.rest(reply)
        assertEquals("*rolls eyes* whatever", rest)
        val spoken = SpeechTextNormalizer.normalize(rest!!, personaVoice = true)
        assertFalse(spoken, "rolls" in spoken || "eyes" in spoken)
        assertTrue(spoken, spoken.isNotBlank())
    }

    @Test
    fun `a stop inside a gesture still open does not split the gesture`() {
        val reply = "*leans back. stretches* hey. ok"
        val (live, said) = stream(reply)
        // The gesture goes whole, with the sentence it opens, and the voice drops it whole.
        assertEquals(listOf("*leans back. stretches* hey."), said)
        for (piece in said) {
            val spoken = SpeechTextNormalizer.normalize(piece, personaVoice = true)
            assertFalse(spoken, "leans" in spoken || "stretches" in spoken)
        }
        assertEquals("ok", live.rest(reply))
    }
}
