package com.opendroid.ai.core.life.ears

import com.opendroid.ai.core.voice.VoiceOut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What of a reading is his ([PiecePlan]): her voice in the room cut out on the loudspeaker and
 * not on earbuds; another voice's seconds cut out and told, with his voice enrolled, never
 * before; and whether his voice is coming in now ([HisVoiceNow]).
 */
class PiecePlanTest {

    private val loud = HearingMode(EarsOutput.LOUDSPEAKER)
    private val buds = HearingMode(EarsOutput.EARBUDS)

    private fun spell(start: Long, end: Long?, cut: Long? = null) = VoiceOut.Spell("s$start", "a line of hers", start, end, cut)

    @Test
    fun `on the loudspeaker her line and the tail after it are hers, not his`() {
        val her = PiecePlan.herVoice(listOf(spell(2_000, 3_000)), loud, now = 10_000)
        assertEquals(listOf(2_000L until 4_500L), her)
        val plan = PiecePlan.of(0, 6_000, her, null, enrolled = false)
        assertEquals(listOf(0L until 2_000L, 4_500L until 6_000L), plan.his)
        assertEquals(3_500L, plan.hisMillis)
    }

    @Test
    fun `a line his voice came in over is hers until it really ended, with no tail`() {
        // He came in at 2.5 s and she holds the floor: her voice is in the room until now.
        assertEquals(listOf(2_000L until 5_000L), PiecePlan.herVoice(listOf(spell(2_000, null, cut = 2_500)), loud, now = 5_000))
        // Her voice trailed off at a word and ended at 3.1 s: hers until then, and nothing after.
        assertEquals(listOf(2_000L until 3_100L), PiecePlan.herVoice(listOf(spell(2_000, 3_100, cut = 2_500)), loud, now = 5_000))
    }

    @Test
    fun `on the loudspeaker what he says over her voice is not his, and her line after he came in never reads as his`() {
        // "I think we should take the train because the bus is slow": 0-4.5 s, held on after he said "wait" at 2 s.
        val spells = listOf(VoiceOut.Spell("line", "I think we should take the train because the bus is slow", 0, 4_500, 1_650))
        val her = PiecePlan.herVoice(spells, loud, now = 8_000)
        val plan = PiecePlan.of(1_500, 7_000, her, null, enrolled = true)
        assertEquals(listOf(4_500L until 7_000L), plan.his)
        // None of what is left is over her voice.
        assertFalse(PiecePlan.overHer(plan.his, spells, now = 8_000))
        // On earbuds all of it is his, over her voice.
        val onBuds = PiecePlan.of(1_500, 7_000, PiecePlan.herVoice(spells, buds, now = 8_000), null, enrolled = true)
        assertEquals(listOf(1_500L until 7_000L), onBuds.his)
        assertTrue(PiecePlan.overHer(onBuds.his, spells, now = 8_000))
    }

    @Test
    fun `a line still playing is hers until now and the tail`() {
        assertEquals(listOf(2_000L until 6_500L), PiecePlan.herVoice(listOf(spell(2_000, null)), loud, now = 5_000))
    }

    @Test
    fun `on earbuds her voice is in his ears, so all of it is his`() {
        val her = PiecePlan.herVoice(listOf(spell(2_000, 3_000)), buds, now = 10_000)
        assertTrue(her.isEmpty())
        assertEquals(listOf(0L until 6_000L), PiecePlan.of(0, 6_000, her, null, enrolled = false).his)
    }

    @Test
    fun `with his voice enrolled another voice's seconds are cut out and told, never written down as his`() {
        val prints = PrintWindows(startedAt = 0)
        prints.judged(0, Voice.HIM)
        prints.judged(1, Voice.HIM)
        prints.judged(2, Voice.OTHER)
        prints.judged(3, Voice.UNSURE)
        val plan = PiecePlan.of(0, 5_000, emptyList(), prints, enrolled = true)
        assertEquals(listOf(0L until 2_000L, 3_000L until 5_000L), plan.his)
        assertEquals(listOf(2 to (2_000L until 3_000L)), plan.others)
    }

    @Test
    fun `before his voice is enrolled nobody's voice is told apart, so all of it is his`() {
        val prints = PrintWindows(startedAt = 0)
        prints.judged(2, Voice.OTHER)
        val plan = PiecePlan.of(0, 5_000, emptyList(), prints, enrolled = false)
        assertEquals(listOf(0L until 5_000L), plan.his)
        assertTrue(plan.others.isEmpty())
    }

    @Test
    fun `a second judged afresh by the reader counts as well`() {
        val prints = PrintWindows(startedAt = 0)
        val plan = PiecePlan.of(0, 3_000, emptyList(), prints, enrolled = true) { i -> if (i == 2) Voice.OTHER else null }
        assertEquals(listOf(0L until 2_000L), plan.his)
        assertEquals(1, plan.others.size)
    }

    @Test
    fun `another voice under her line is hers there, not told as another's`() {
        val prints = PrintWindows(startedAt = 0)
        prints.judged(1, Voice.OTHER)
        val her = PiecePlan.herVoice(listOf(spell(1_000, 1_200)), loud, now = 9_000)
        val plan = PiecePlan.of(0, 4_000, her, prints, enrolled = true)
        assertEquals(listOf(0L until 1_000L, 2_700L until 4_000L), plan.his)
        assertTrue(plan.others.isEmpty())
    }

    @Test
    fun `a settled stretch whose second second is another's voice keeps none of it as his`() {
        // The print thread judged the first second his; the reader judges the rest.
        val prints = PrintWindows(startedAt = 0)
        prints.judged(0, Voice.HIM)
        (0..2).forEach { prints.addSpeech(it, 900) }
        val asked = ArrayList<LongRange>()
        val plan = PiecePlan.judged(0, 3_000, emptyList(), prints, enrolled = true) { span ->
            asked += span
            if (span.first == 1_000L) Voice.OTHER else Voice.HIM
        }
        assertEquals(listOf(1_000L until 2_000L, 2_000L until 3_000L), asked)
        assertEquals(listOf(0L until 1_000L, 2_000L until 3_000L), plan.his)
        assertEquals(listOf(1 to (1_000L until 2_000L)), plan.others)
        // Windows heard whole keep the reader's verdict.
        assertEquals(Voice.OTHER, prints[1])
    }

    @Test
    fun `a second the reading cuts short is judged on the last of it, for this reading only, and not when too short`() {
        val prints = PrintWindows(startedAt = 0)
        (0..2).forEach { prints.addSpeech(it, 900) }
        val asked = ArrayList<LongRange>()
        // The reading ends 2.9 s in: the third second is judged on 1.9-2.9 s, and keeps no verdict.
        val plan = PiecePlan.judged(0, 2_900, emptyList(), prints, enrolled = true) { span ->
            asked += span
            if (span.first == 1_900L) Voice.OTHER else Voice.HIM
        }
        assertEquals(listOf(0L until 1_000L, 1_000L until 2_000L, 1_900L until 2_900L), asked)
        assertEquals(listOf(2 to (2_000L until 2_900L)), plan.others)
        assertEquals(null, prints[2])
        // A reading that holds less than 0.8 s of a second does not judge it.
        asked.clear()
        PiecePlan.judged(2_400, 3_000, emptyList(), PrintWindows(0).also { it.addSpeech(2, 900) }, enrolled = true) { span ->
            asked += span
            Voice.HIM
        }
        assertTrue(asked.isEmpty())
        // Before his voice is enrolled nothing is judged.
        PiecePlan.judged(0, 3_000, emptyList(), prints, enrolled = false) { span ->
            asked += span
            Voice.HIM
        }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `a child's two words with his talk between them are two parts of the child's, counted 2 s and not 8`() {
        // A settled stretch of 0-10 s: a child in second 1, he talks 2-8 s, the child again in second 8.
        val prints = PrintWindows(startedAt = 0)
        (0 until 10).forEach { prints.judged(it, if (it == 1 || it == 8) Voice.OTHER else Voice.HIM) }
        val parts = PiecePlan.parts(PiecePlan.of(0, 10_000, emptyList(), prints, enrolled = true))
        assertEquals(
            listOf(
                PiecePlan.Part(listOf(0L until 1_000L, 2_000L until 8_000L, 9_000L until 10_000L), null),
                PiecePlan.Part(listOf(1_000L until 2_000L), Voice.OTHER),
                PiecePlan.Part(listOf(8_000L until 9_000L), Voice.OTHER),
            ),
            parts,
        )
        val theirs = parts.filter { it.known == Voice.OTHER }
        assertEquals(2_000L, theirs.sumOf { it.millis })
        assertEquals(listOf(1_000L to 2_000L, 8_000L to 9_000L), theirs.map { it.startedAt to it.endedAt })
        // His part runs from 0 to 10 s, but he talked 8 s of it.
        val his = parts.single { it.known == null }
        assertEquals(0L to 10_000L, his.startedAt to his.endedAt)
        assertEquals(8_000L, his.millis)
    }

    @Test
    fun `another voice's seconds that touch are one part, her voice between them makes two, and his part is as long as his spans`() {
        val prints = PrintWindows(startedAt = 0)
        prints.judged(3, Voice.OTHER)
        prints.judged(4, Voice.OTHER)
        val parts = PiecePlan.parts(PiecePlan.of(0, 6_000, emptyList(), prints, enrolled = true))
        assertEquals(PiecePlan.Part(listOf(3_000L until 5_000L), Voice.OTHER), parts.single { it.known == Voice.OTHER })
        assertEquals(listOf(0L until 3_000L, 5_000L until 6_000L), parts.single { it.known == null }.spans)
        // Her line on the loudspeaker at 3.4-3.6 s, which he came in over (no tail), parts another voice's seconds in two.
        val her = PiecePlan.herVoice(listOf(spell(3_400, 3_600, cut = 3_450)), loud, now = 9_000)
        val cut = PiecePlan.parts(PiecePlan.of(0, 6_000, her, prints, enrolled = true))
        assertEquals(
            listOf(PiecePlan.Part(listOf(3_000L until 3_400L), Voice.OTHER), PiecePlan.Part(listOf(3_600L until 5_000L), Voice.OTHER)),
            cut.filter { it.known == Voice.OTHER },
        )
        assertEquals(1_800L, cut.filter { it.known == Voice.OTHER }.sumOf { it.millis })
        // Her line at 4.0-4.2 s, hers until 5.7 s with its tail: his part is 3.3 s of 0-6 s.
        val tail = PiecePlan.herVoice(listOf(spell(4_000, 4_200)), loud, now = 9_000)
        val his = PiecePlan.parts(PiecePlan.of(0, 6_000, tail, prints, enrolled = true)).single { it.known == null }
        assertEquals(listOf(0L until 3_000L, 5_700L until 6_000L), his.spans)
        assertEquals(3_300L, his.millis)
        // Before his voice is enrolled it is one part, his, as long as it was.
        assertEquals(listOf(PiecePlan.Part(listOf(0L until 6_000L), null)), PiecePlan.parts(PiecePlan.of(0, 6_000, emptyList(), prints, enrolled = false)))
        // Nothing of it left: no parts.
        assertTrue(PiecePlan.parts(PiecePlan.of(0, 1_000, listOf(0L until 1_000L), null, enrolled = false)).isEmpty())
    }

    @Test
    fun `only seconds that are all his, in his enrolled voice, may go to her brain as sound`() {
        // A trailing reading of 8 s, all his: the newest 2 s after the clip before it.
        val all = PiecePlan.of(0, 8_000, emptyList(), null, enrolled = true)
        assertEquals(6_000L until 8_000L, PiecePlan.soundSpan(all, 0, 8_000, soundFrom = 6_000, enrolled = true))
        // A new stretch: from the reading's start.
        assertEquals(0L until 8_000L, PiecePlan.soundSpan(all, 0, 8_000, soundFrom = Long.MIN_VALUE, enrolled = true))
        // Before his voice is enrolled the voice could be anyone's: never as sound.
        assertEquals(null, PiecePlan.soundSpan(PiecePlan.of(0, 8_000, emptyList(), null, enrolled = false), 0, 8_000, 6_000, enrolled = false))
        // Another voice under his in the newest seconds (a guest, the TV, a child): all of them go as his transcript, none as sound.
        val prints = PrintWindows(0)
        prints.judged(6, Voice.OTHER)
        val guest = PiecePlan.of(0, 8_000, emptyList(), prints, enrolled = true)
        assertEquals(null, PiecePlan.soundSpan(guest, 0, 8_000, 5_000, enrolled = true))
        assertEquals(7_000L until 8_000L, PiecePlan.soundSpan(guest, 0, 8_000, 7_000, enrolled = true))
        // A second his voiceprint looked at and could not tell whose it was: his for the words, never as sound.
        val unsure = PrintWindows(0)
        unsure.judged(7, Voice.UNSURE)
        val notSure = PiecePlan.of(0, 8_000, emptyList(), unsure, enrolled = true)
        assertEquals(listOf(0L until 8_000L), notSure.his)
        assertEquals(null, PiecePlan.soundSpan(notSure, 0, 8_000, 6_000, enrolled = true))
        assertEquals(5_000L until 7_000L, PiecePlan.soundSpan(PiecePlan.of(0, 7_000, emptyList(), unsure, enrolled = true), 0, 7_000, 5_000, enrolled = true))
        // Her voice in the room in them (the loudspeaker): not his sound either.
        val hers = PiecePlan.of(0, 8_000, listOf(6_500L until 7_000L), null, enrolled = true)
        assertEquals(null, PiecePlan.soundSpan(hers, 0, 8_000, 6_000, enrolled = true))
        // Too little for his voiceprint to take surely, and more than a clip may hold: words only.
        assertEquals(null, PiecePlan.soundSpan(all, 0, 8_000, 8_000 - PiecePlan.MIN_SOUND_MILLIS + 1, enrolled = true))
        assertEquals(8_000 - PiecePlan.MIN_SOUND_MILLIS until 8_000L, PiecePlan.soundSpan(all, 0, 8_000, 8_000 - PiecePlan.MIN_SOUND_MILLIS, enrolled = true))
        val long = PiecePlan.of(0, HeardClip.MAX_MILLIS + 1, emptyList(), null, enrolled = true)
        assertEquals(null, PiecePlan.soundSpan(long, 0, HeardClip.MAX_MILLIS + 1, 0, enrolled = true))
    }

    @Test
    fun `each second of a stretch is read for sound once, whatever windows its readings were`() {
        val cursor = SoundCursor()
        // The first reading of a stretch: from its start.
        val first = Redecode.Window(1_000, 3_000, 1_000, settled = false)
        assertEquals(1_000L, cursor.from(1, first))
        cursor.read(1, first)
        // A trailing window reaches back over what was read: only what came after.
        val second = Redecode.Window(1_000, 5_000, 3_000, settled = false)
        assertEquals(3_000L, cursor.from(1, second))
        cursor.read(1, second)
        // Two readings that waited were joined, then the settled one: the tail, and nothing twice.
        val settled = Redecode.Window(1_000, 9_650, 7_000, settled = true)
        assertEquals(5_000L, cursor.from(1, settled))
        cursor.read(1, settled)
        assertEquals(9_650L, cursor.from(1, settled))
        // A long stretch's first part settled after its trailing readings went on: nothing of it is left.
        assertEquals(9_650L, cursor.from(1, Redecode.Window(1_000, 8_000, 7_000, settled = true)))
        // A new stretch starts anew.
        assertEquals(20_000L, cursor.from(2, Redecode.Window(20_000, 22_000, 20_000, settled = false)))
    }

    @Test
    fun `runs merge spans that touch or overlap, in order, and keep those apart that do not`() {
        assertEquals(
            listOf(0L until 2_000L, 2_500L until 4_000L),
            PiecePlan.runs(listOf(2_500L until 3_000L, 1_000L until 2_000L, 0L until 1_000L, 2_900L until 4_000L, 5L until 5L)),
        )
        assertTrue(PiecePlan.runs(emptyList()).isEmpty())
    }

    @Test
    fun `a heard stretch is as long as its own voice talked, not the time between its first and last`() {
        assertEquals(3_000L, Heard(1_000, 4_000, Voice.HIM, null, null, null, false).millis)
        assertEquals(8_000L, Heard(0, 10_000, Voice.HIM, null, null, null, false, millis = 8_000).millis)
    }

    @Test
    fun `slivers between two cuts are left out`() {
        val plan = PiecePlan.of(0, 3_000, listOf(0L until 1_000L, 1_030L until 3_000L), null, enrolled = false)
        assertTrue(plan.his.isEmpty())
    }

    @Test
    fun `his words over her voice are marked as over hers`() {
        val spells = listOf(spell(2_000, 3_000))
        assertTrue(PiecePlan.overHer(listOf(2_500L until 4_000L), spells, now = 9_000))
        assertFalse(PiecePlan.overHer(listOf(3_000L until 4_000L), spells, now = 9_000))
        assertTrue(PiecePlan.overHer(listOf(8_000L until 8_500L), listOf(spell(7_000, null)), now = 9_000))
    }

    @Test
    fun `the windows of his voiceprint are told apart by time`() {
        val prints = PrintWindows(startedAt = 500)
        assertEquals(500L until 1_500L, prints.span(0))
        assertEquals(0..2, prints.indicesIn(600, 3_400))
        assertEquals(1..1, prints.indicesIn(1_500, 2_500))
        assertTrue(prints.indicesIn(2_000, 2_000).isEmpty())
        assertEquals(Voice.HIM, prints.judged(1, Voice.HIM))
        // A window keeps its first verdict.
        assertEquals(Voice.HIM, prints.judged(1, Voice.OTHER))
        assertTrue(prints.firstTold(1))
        assertFalse(prints.firstTold(1))
        assertFalse(prints.judgeable(0))
        prints.addSpeech(0, 300)
        prints.addSpeech(0, 200)
        assertEquals(500L, prints.speechMillis(0))
        assertTrue(prints.judgeable(0))
    }

    @Test
    fun `his speech now`() {
        // No speech, never.
        assertFalse(HisVoiceNow.of(speech = false, herPlaying = false, herVoiceInRoomNow = false, enrolled = true, verdict = Voice.HIM, overHerFound = false))
        // Enrolled: only once his voiceprint accepts the newest of it.
        assertFalse(HisVoiceNow.of(true, false, false, enrolled = true, verdict = null, overHerFound = false))
        assertTrue(HisVoiceNow.of(true, false, false, enrolled = true, verdict = Voice.HIM, overHerFound = false))
        assertFalse(HisVoiceNow.of(true, false, false, enrolled = true, verdict = Voice.OTHER, overHerFound = false))
        // Before enrolment any speech, but not her own echo on the loudspeaker.
        assertTrue(HisVoiceNow.of(true, false, herVoiceInRoomNow = false, enrolled = false, verdict = null, overHerFound = false))
        assertFalse(HisVoiceNow.of(true, false, herVoiceInRoomNow = true, enrolled = false, verdict = null, overHerFound = false))
        // While her voice plays, only once his voice was found over hers...
        assertFalse(HisVoiceNow.of(true, herPlaying = true, herVoiceInRoomNow = true, enrolled = true, verdict = Voice.HIM, overHerFound = false))
        assertTrue(HisVoiceNow.of(true, herPlaying = true, herVoiceInRoomNow = true, enrolled = true, verdict = Voice.HIM, overHerFound = true))
        // ...and after that only while his voiceprint's newest verdict is his: her own echo in the VAD's speech is not him.
        assertFalse(HisVoiceNow.of(true, herPlaying = true, herVoiceInRoomNow = true, enrolled = true, verdict = Voice.OTHER, overHerFound = true))
        assertFalse(HisVoiceNow.of(true, herPlaying = true, herVoiceInRoomNow = true, enrolled = true, verdict = Voice.UNSURE, overHerFound = true))
    }

    @Test
    fun `on earbuds his voiceprint looks at his voice over hers sooner than the loudspeaker's 600 ms rule`() {
        assertTrue(HisVoiceNow.earlyMillis(buds) < HearingRules.BARGE_IN_MILLIS)
        assertTrue(HisVoiceNow.earlyMillis(buds) >= 500)
        assertEquals(HisVoiceNow.EARLY_MILLIS, HisVoiceNow.earlyMillis(loud))
        // Frame by frame on a fake clock: her line plays from 0; he talks over it from 1 s, and the VAD hears it 250 ms in.
        val run = SpeechRun()
        val barge = HearingRules.BargeIn()
        var budsAt: Long? = null
        var loudAt: Long? = null
        var t = 0L
        while (t < 3_000) {
            t += 32
            val speech = t >= 1_000 + Redecode.ONSET_LAG_MILLIS
            if (run.step(t, speech, HisVoiceNow.earlyMillis(buds)) && budsAt == null) budsAt = t
            if (barge.step(t, playingSince = 0, speech = speech, echoCancelled = true) != null && loudAt == null) loudAt = t
        }
        // Earbuds: half a second into his voice. Loudspeaker: 600 ms after the VAD heard it, 850 ms into his voice.
        assertTrue("earbuds at $budsAt", budsAt!! in 1_500L..1_540L)
        assertTrue("loudspeaker at $loudAt", loudAt!! in 1_850L..1_890L)
        assertTrue(budsAt < loudAt)
    }

    @Test
    fun `a run of speech gets one first look, and a new run a new one`() {
        val run = SpeechRun()
        assertFalse(run.step(100, speech = false, earlyMillis = 500))
        assertEquals(null, run.from)
        // The VAD hears speech at 1.25 s: the run began 250 ms before.
        assertFalse(run.step(1_250, speech = true, earlyMillis = 500))
        assertEquals(1_000L, run.from)
        assertEquals(1L, run.id)
        assertFalse(run.step(1_400, true, 500))
        assertTrue(run.step(1_500, true, 500))
        assertFalse(run.step(1_600, true, 500))
        // A pause, and a new run.
        assertFalse(run.step(2_000, false, 500))
        assertFalse(run.step(3_000, true, 500))
        assertEquals(2L, run.id)
        assertTrue(run.step(3_250, true, 500))
        // Forgotten (paused): the next speech is a new run.
        run.reset()
        assertFalse(run.step(3_300, true, 500))
        assertEquals(3L, run.id)
    }
}
