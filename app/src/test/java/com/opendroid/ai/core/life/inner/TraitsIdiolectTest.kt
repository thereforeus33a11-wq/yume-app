package com.opendroid.ai.core.life.inner

import com.opendroid.ai.core.persona.AffectModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TraitsIdiolectTest {

    @Test
    fun `traits drift slowly with what she lives and never leave the band`() {
        var s = Traits.State()
        repeat(40) { s = Traits.lived(s, Traits.Lived(valence = -0.8, setback = 1.0)) }
        assertTrue(s.big5.n > Traits.BASELINE.n)
        assertTrue(s.big5.n - Traits.BASELINE.n < 0.15 + 1e-9)
        val one = Traits.lived(Traits.State(), Traits.Lived(valence = -0.8, setback = 1.0))
        assertTrue(one.big5.n - Traits.BASELINE.n <= Traits.STEP * 2)
        repeat(5000) { s = Traits.lived(s, Traits.Lived(valence = -1.0, setback = 1.0)) }
        assertEquals(Traits.BASELINE.n + Traits.BAND, s.big5.n, 1e-9)
        var g = Traits.State()
        repeat(100) { g = Traits.lived(g, Traits.Lived(valence = 0.9, novelty = 1.0, social = 1.0)) }
        assertTrue(g.big5.o > Traits.BASELINE.o && g.big5.e > Traits.BASELINE.e)
    }

    @Test
    fun `her disposition weighs her appraisals and her drives`() {
        val loss = AffectModel.Appraisal(0.6, -0.6, 0.2)
        val anxious = Traits.appraised(Traits.BASELINE.copy(n = 0.9), loss)
        val steady = Traits.appraised(Traits.BASELINE.copy(n = 0.2), loss)
        assertTrue(anxious.conduciveness < steady.conduciveness)
        assertTrue(Traits.rate(Traits.BASELINE.copy(o = 0.95), Drives.Drive.CURIOSITY) > Traits.rate(Traits.BASELINE.copy(o = 0.2), Drives.Drive.CURIOSITY))
        assertTrue(Traits.rate(Traits.BASELINE.copy(e = 0.95), Drives.Drive.SOCIAL) > Traits.rate(Traits.BASELINE.copy(e = 0.2), Drives.Drive.SOCIAL))
        assertTrue(Traits.impulsiveness(Traits.BASELINE.copy(c = 0.1)) > Traits.impulsiveness(Traits.BASELINE.copy(c = 0.9)))
    }

    @Test
    fun `interests follow what she enjoyed and fade over weeks`() {
        var s = Traits.State(atMillis = 0)
        s = Traits.interested(s, "ramen shops near shibuya", 0.7, 0)
        s = Traits.interested(s, "a ramen place", 0.7, 1000)
        assertTrue("ramen" in Traits.into(s))
        assertTrue(Traits.lines(s).contains("ramen"))
        val later = Traits.fade(s, 120L * 86_400_000L)
        assertTrue(Traits.into(later).isEmpty())
        assertEquals(s, Traits.decode(Traits.encode(s)).let { s })
        val back = Traits.decode(Traits.encode(s))
        assertEquals(s.big5, back.big5)
        assertEquals(s.interests.keys, back.interests.keys)
    }

    @Test
    fun `register follows tiredness, closeness and how keyed up she is`() {
        val tired = Idiolect.register(arousal = 0.2, valence = 0.0, fatigue = 0.9, closeness = 0.8)
        val fresh = Idiolect.register(arousal = 0.2, valence = 0.0, fatigue = 0.0, closeness = 0.8)
        assertTrue(tired.length < fresh.length)
        assertTrue(Idiolect.register(0.3, 0.0, 0.0, 1.0).formality < Idiolect.register(0.3, 0.0, 0.0, 0.0).formality)
        assertTrue(Idiolect.register(0.3, 0.0, 0.0, 1.0).codeSwitch > Idiolect.register(0.3, 0.0, 0.0, 0.0).codeSwitch)
        assertTrue(Idiolect.register(0.9, 0.0, 0.0, 0.5).pace > Idiolect.register(0.1, 0.0, 0.0, 0.5).pace)
    }

    @Test
    fun `a phrase she keeps using over days becomes hers and one she wears out is flagged`() {
        var p = emptyMap<String, Idiolect.Phrase>()
        val day = 86_400_000L
        p = Idiolect.said(p, "ok that is so me honestly", 0)
        p = Idiolect.said(p, "so me, and tired", day)
        p = Idiolect.said(p, "yeah so me", 2 * day)
        assertTrue(Idiolect.pets(p).any { it.text == "so me" })
        var q = emptyMap<String, Idiolect.Phrase>()
        repeat(4) { q = Idiolect.said(q, "no way at all", it * 60_000L) }
        assertTrue(Idiolect.worn(q).any { it.text == "no way" })
        assertTrue(Idiolect.pets(q).isEmpty())
        val said = Idiolect.lines(Idiolect.register(0.2, 0.0, 0.9, 0.9), p)
        assertTrue(said, said.contains("so me") && said.contains("short"))
        assertEquals(p.keys, Idiolect.decode(Idiolect.encode(p)).keys)
    }

    @Test
    fun `writing-like text is told from talking by its shape alone`() {
        val doc = "Here are the steps:\n1. Open the app\n2. Tap the menu\n3. Choose settings\n- note one\n- note two\n**Done**"
        assertTrue(Idiolect.writingLike(doc) > 0.4)
        assertTrue(Idiolect.writingLike("hm ok maybe later, i'm kinda wiped") < 0.05)
    }
}
