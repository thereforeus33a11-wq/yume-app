package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.MINUTE
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Automatic behaviours of her mind whose telling had no test of its own (the merged build's
 * table of what acts on her, told_lines.md): each test fails where the line is not told.
 */
class HerMindToldMoreTest {

    private val long = "say: so I went down to the station and waited there for a very long time"

    @Test
    fun `talked over when her voice finishes the clause, it is not faded and she is told what happened`() = runTest {
        val self = RigSelf().apply { standing = Standing(talkedOver = TalkedOverChoice.FINISH_THE_CLAUSE) }
        val rig = MindRig(this, BASE, self = self)
        rig.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush" else long }
        rig.start()
        rig.run {
            rig.talk(2)
            // She starts at the cue; he talks over her two seconds in.
            delay(3_500)
            rig.his.value = true
            delay(1_500)
            rig.his.value = false
        }
        advanceTimeBy(9_000)
        rig.mind.sink.offer(Typed(rig.now(), "go on"))
        advanceTimeBy(5_000)
        assertEquals(0, rig.voice.trailOffs)
        val told = rig.link.allWorlds()
        assertTrue(told, told.contains("he talked over you: you finished the clause you were in and went no further"))
        assertFalse(told.contains("your voice faded at a word"))
        assertFalse(told, Regex("""(?i)first offer|standing choice""").containsMatchIn(told))
    }

    @Test
    fun `slowed while he talks she is told why, and told again when her thinking is back at its full pace, once each`() = runTest {
        val rig = MindRig(this, BASE)
        // The service her brain runs on turns one beat down for coming too fast.
        rig.link.fail = MindLinkException(MindLinkException.Kind.RATE_LIMITED)
        rig.start()
        rig.mind.sink.offer(Typed(rig.now(), "hey"))
        advanceTimeBy(3_000)
        rig.link.fail = null
        advanceTimeBy(20_000)
        val slowed = HerMind.slowedLine(Governor.Slowed.LIMITED)
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains(slowed))
        // Told once: "you, now" does not say it a second time.
        assertFalse(rig.link.allWorlds().contains("you, now: your thinking while he talks: slowed"))
        // A minute on the turn-down no longer holds her back: she is told her pace is back.
        advanceTimeBy(Governor.LIMITED_FOR_MILLIS + MINUTE)
        rig.mind.sink.offer(Typed(rig.now(), "still there?"))
        advanceTimeBy(5_000)
        val all = rig.link.allWorlds()
        assertTrue(all, all.contains(HerMind.slowedLine(null)))
        assertEquals(1, Regex(Regex.escape(slowed)).findAll(all).count())
        assertEquals(1, Regex(Regex.escape(HerMind.slowedLine(null))).findAll(all).count())
        assertFalse(all.contains("you, now: your thinking while he talks: at its full pace"))
    }

    @Test
    fun `a next line the app cannot read leaves her gap as it was, and she is told`() = runTest {
        val rig = MindRig(this, BASE)
        rig.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"later?\"")) "say: mm\nnext: whenever i feel like it" else "hush" }
        rig.start()
        rig.mind.sink.offer(Typed(rig.now(), "later?"))
        advanceTimeBy(5_000)
        rig.mind.sink.offer(Typed(rig.now(), "ok"))
        advanceTimeBy(5_000)
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("your next: line named no gap the app can read; your gap stays as it was"))
        assertEquals(Standing(), rig.self.standing)
    }
}
