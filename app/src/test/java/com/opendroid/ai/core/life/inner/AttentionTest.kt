package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.life.inner.Attention.Fate
import com.opendroid.ai.core.life.inner.Attention.Mind
import com.opendroid.ai.core.life.inner.Attention.Percept
import com.opendroid.ai.core.life.inner.Attention.Sense
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The gate: most of what passes is absorbed or never reaches her, and what does is decided by who she is and what she is in. */
class AttentionTest {

    private val t0 = 1_000_000L
    private val ordinary = Percept(Sense.SIGHT, "sight:changed", 0.5, "some video of a cat")
    private val identity = Attention.Identity(cares = setOf("ramen", "guitar"), whoMatters = setOf("ren"))

    @Test
    fun `an ordinary change while she is absorbed does not get in`() {
        val g = Attention()
        val v = g.judge(ordinary, Mind(load = 0.9), t0)
        assertTrue(v.toString(), v.fate != Fate.ATTENDED)
    }

    @Test
    fun `the same change when she is bored and idle is noticed`() {
        val v = Attention().judge(ordinary.copy(salience = 0.8), Mind(load = 0.0, bored = 0.9), t0)
        assertEquals(Fate.ATTENDED, v.fate)
    }

    @Test
    fun `bored she notices more than busy for the same percept`() {
        val busy = Attention().judge(ordinary.copy(salience = 0.7), Mind(load = 0.8), t0).score
        val bored = Attention().judge(ordinary.copy(salience = 0.7), Mind(load = 0.0, bored = 1.0), t0).score
        assertTrue(bored > busy)
    }

    @Test
    fun `a repeated stimulus fades and comes back after a while`() {
        val g = Attention()
        val scores = (0 until 6).map { g.judge(ordinary.copy(salience = 0.9), Mind(), t0 + it * 1_000L).score }
        assertTrue(scores.zipWithNext().all { (a, b) -> b <= a })
        assertTrue(scores.last() < scores.first() * 0.6)
        val later = g.judge(ordinary.copy(salience = 0.9), Mind(), t0 + 20 * 60_000L).score
        assertTrue(later > scores.last() * 1.3)
    }

    @Test
    fun `his voice gets in through load where an ordinary sound does not`() {
        val busy = Mind(load = 0.95, identity = identity)
        val sound = Percept(Sense.HEARING, "hear:voice", 0.4)
        val his = Percept(Sense.HEARING, "hear:voice:his", 0.4, hisVoice = true)
        assertTrue(Attention().judge(sound, busy, t0).fate != Fate.ATTENDED)
        assertEquals(Fate.ATTENDED, Attention().judge(his, busy, t0).fate)
    }

    @Test
    fun `his name is heard even in the middle of something`() {
        val v = Attention().judge(Percept(Sense.HEARING, "hear:voice", 0.3, "ren", hisName = true), Mind(load = 1.0), t0)
        assertEquals(Fate.ATTENDED, v.fate)
    }

    @Test
    fun `what she is after gets through load and what she cares about is relevant`() {
        val m = Mind(load = 0.9, goalWords = setOf("ramen"), identity = identity)
        val onTask = Attention().judge(Percept(Sense.SIGHT, "sight:label", 0.4, "best ramen near you"), m, t0)
        val off = Attention().judge(Percept(Sense.SIGHT, "sight:label", 0.4, "weather today"), m, t0)
        assertTrue(onTask.score > off.score * 2)
        val cares = Attention().judge(Percept(Sense.SIGHT, "sight:label", 0.3, "a new guitar lesson"), Mind(identity = identity), t0)
        assertTrue(cares.relevance >= Attention.REL_CARE)
    }

    @Test
    fun `tired she misses more`() {
        val rested = Attention().judge(ordinary.copy(salience = 0.8), Mind(bored = 0.5), t0).score
        val tired = Attention().judge(ordinary.copy(salience = 0.8), Mind(bored = 0.5, fatigue = 1.0), t0).score
        assertTrue(tired < rested)
    }

    @Test
    fun `her mind holds only so much at once, and a flood is mostly absorbed`() {
        val g = Attention(capacity = 2)
        val fates = (0 until 8).map { g.judge(Percept(Sense.SIGHT, "sight:k$it", 0.95, "ramen", valence = 0.0), Mind(bored = 1.0, goalWords = setOf("ramen")), t0 + it * 100L).fate }
        assertEquals(2, fates.count { it == Fate.ATTENDED })
        assertTrue(fates.any { it == Fate.ABSORBED })
    }

    @Test
    fun `faint things never reach her at all`() {
        val v = Attention().judge(Percept(Sense.HEARING, "hear:quiet", 0.05), Mind(), t0)
        assertEquals(Fate.FILTERED, v.fate)
    }

    @Test
    fun `it is deterministic`() {
        val a = (0 until 4).map { Attention().judge(ordinary, Mind(load = 0.3, bored = 0.4), t0 + it) }
        assertEquals(a.first(), a.last().copy())
    }

    @Test
    fun `identity words come from her card sections and the owner's name`() {
        val card = "WHAT YOU ARE\nYou love ramen and ramen shops, and guitar. Ren Mizuno matters. You love guitar too.\n\nHOW YOU TYPE\nlowercase lowercase lowercase."
        val id = IdentityWords.fromCard(card, com.opendroid.ai.core.persona.PersonaVoice.sections(card), "Ren Mizuno")
        assertTrue("ramen" in id.cares)
        assertTrue("guitar" in id.cares)
        assertTrue("lowercase" !in id.cares)
        assertTrue("ren" in id.whoMatters)
    }
}
