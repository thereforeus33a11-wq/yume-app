package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.Tempo.State
import com.opendroid.ai.core.mind.Tempo.Why
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The pure rules of when her next beat starts (§2.4): her four states, no rhythm with him, what settles, silences, events and calls. */
class TempoTest {

    private val now = 10_000_000L

    @Test
    fun `asleep only his voice or a message of his that reached her sleep brings a beat, at once`() {
        val now = 1_000_000L
        assertEquals(Tempo.Next(Tempo.State.ASLEEP, null, null), Tempo.next(Tempo.Facts(now = now, asleep = true, typedSinceBeat = true, calledSinceBeat = true)))
        assertEquals(Tempo.Next(Tempo.State.ASLEEP, now, Tempo.Why.STIRRED), Tempo.next(Tempo.Facts(now = now, asleep = true, stirredSinceBeat = true)))
    }

    @Test
    fun `her state follows him, the screen and her sleep`() {
        assertEquals(State.ALONE, Tempo.state(Tempo.Facts(now)))
        assertEquals(State.NEAR, Tempo.state(Tempo.Facts(now, screenOnUnlocked = true)))
        assertEquals(State.NEAR, Tempo.state(Tempo.Facts(now, openOnStand = true)))
        assertEquals(State.WITH_HIM, Tempo.state(Tempo.Facts(now, heLastAt = now - 3 * 60_000)))
        assertEquals(State.NEAR, Tempo.state(Tempo.Facts(now, heLastAt = now - 5 * 60_000, screenOnUnlocked = true)))
        assertEquals(State.WITH_HIM, Tempo.state(Tempo.Facts(now, chatInFront = true)))
        assertEquals(State.WITH_HIM, Tempo.state(Tempo.Facts(now, earbudsWithSession = true)))
        assertEquals(State.WITH_HIM, Tempo.state(Tempo.Facts(now, hisSpeechNow = true)))
        assertEquals(State.ASLEEP, Tempo.state(Tempo.Facts(now, asleep = true, hisSpeechNow = true)))
        assertEquals(Tempo.Next(State.ASLEEP, null, null), Tempo.next(Tempo.Facts(now, asleep = true, typedSinceBeat = true)))
    }

    @Test
    fun `while he talks a listening beat comes with each new piece as soon as her last beat has ended, with no rhythm of its own`() {
        // No floor at full pace: the next beat starts as soon as the last has ended (one in flight is the caller's).
        assertEquals(0L, Tempo.FULL_PACE_MILLIS)
        assertEquals(Tempo.FULL_PACE_MILLIS, Tempo.Pace().listeningEveryMillis)
        val talking = Tempo.Facts(now, hisSpeechNow = true, heLastAt = now, heardSinceBeat = true, lastBeatStartAt = now - 500)
        // Half a second after her last beat began, with a new piece of his: due now, not at a beat of the clock.
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.LISTENING), Tempo.next(talking))
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.LISTENING), Tempo.next(talking.copy(lastBeatStartAt = now - 1)))
        // No new piece yet: the next piece brings it.
        assertEquals(Tempo.Next(State.WITH_HIM, null, null), Tempo.next(talking.copy(heardSinceBeat = false)))
        // The governor's floor, for his money or the host's limits: the one gap the rules keep.
        val slowed = talking.copy(pace = Tempo.Pace(listeningEveryMillis = 3_500))
        assertEquals(now + 3_000, Tempo.next(slowed).atMillis)
        assertEquals(now + 500, Tempo.next(talking.copy(pace = Tempo.Pace(listeningEveryMillis = 1_000))).atMillis)
    }

    @Test
    fun `when both speak an overlap beat comes as it begins and with each new piece of his, and while she speaks alone a beat comes for what reaches her`() {
        val over = Tempo.Facts(now, hisSpeechNow = true, herSpeaking = true, heLastAt = now, lastBeatStartAt = now - 300, overlapSince = now - 100)
        // The overlap began after her last beat: at once.
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.OVERLAP), Tempo.next(over))
        // A beat has had it and nothing new came: none for nothing.
        assertEquals(Tempo.Next(State.WITH_HIM, null, null), Tempo.next(over.copy(lastBeatStartAt = now - 50)))
        // A new piece of his while both speak: at once.
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.OVERLAP), Tempo.next(over.copy(lastBeatStartAt = now - 50, heardSinceBeat = true)))
        // She speaks and he does not: a beat when something of his reaches her, none otherwise.
        val speaking = over.copy(hisSpeechNow = false, overlapSince = null)
        assertEquals(Tempo.Next(State.WITH_HIM, null, null), Tempo.next(speaking))
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.LISTENING), Tempo.next(speaking.copy(heardSinceBeat = true)))
    }

    @Test
    fun `what came of a command or a look of hers is in front of her at once, while anyone speaks or not`() {
        val talking = Tempo.Facts(now, hisSpeechNow = true, heLastAt = now, lastBeatStartAt = now - 200, resultSinceBeat = true)
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.EVENT), Tempo.next(talking))
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.EVENT), Tempo.next(talking.copy(hisSpeechNow = false, herSpeaking = true)))
        assertEquals(Tempo.Next(State.ALONE, now, Why.EVENT), Tempo.next(Tempo.Facts(now, lastBeatStartAt = now - 1_000, resultSinceBeat = true)))
        // Past his cap for her own time, alone, it waits for her slowed beat with the rest.
        assertEquals(Why.ALONE, Tempo.next(Tempo.Facts(now, lastBeatStartAt = now - 1_000, resultSinceBeat = true, pace = Tempo.Pace(ownSlowed = true))).why)
    }

    @Test
    fun `when his speech ends a beat comes at once, then silence beats at 2_5, 6, 15 and 40 s with nothing new, then the pace of NEAR`() {
        val stopped = now - 100
        val base = Tempo.Facts(now, heLastAt = stopped, hisSpeechEndedAt = stopped, lastBeatStartAt = stopped - 1_000)
        // No pause of his is waited out: the beat that takes his last words is due the moment his speech ended.
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.CUE), Tempo.next(base))
        // A beat that began the very moment he stopped, while his speech was still on, did not have his pause: one at once all the same.
        assertEquals(Why.CUE, Tempo.next(base.copy(lastBeatStartAt = stopped, lastBeatInSpeech = true)).why)
        assertEquals(Why.SILENCE, Tempo.next(base.copy(lastBeatStartAt = stopped, lastBeatInSpeech = false)).why)
        // What he said last is still to be taken: a beat at once even after a beat in the silence.
        assertEquals(Why.CUE, Tempo.next(base.copy(lastBeatStartAt = stopped + 1_300, now = stopped + 1_400, heardSinceBeat = true)).why)
        val afterCue = base.copy(now = stopped + 300, lastBeatStartAt = stopped + 50)
        assertEquals(Tempo.Next(State.WITH_HIM, stopped + 2_500, Why.SILENCE), Tempo.next(afterCue))
        assertEquals(stopped + 6_000, Tempo.next(afterCue.copy(now = stopped + 2_600, lastBeatStartAt = stopped + 2_500)).atMillis)
        assertEquals(stopped + 15_000, Tempo.next(afterCue.copy(now = stopped + 6_100, lastBeatStartAt = stopped + 6_000)).atMillis)
        assertEquals(stopped + 40_000, Tempo.next(afterCue.copy(now = stopped + 15_100, lastBeatStartAt = stopped + 15_000)).atMillis)
        val pastAll = Tempo.next(afterCue.copy(now = stopped + 40_100, lastBeatStartAt = stopped + 40_000))
        assertEquals(Tempo.Next(State.WITH_HIM, stopped + 40_000 + Tempo.NEAR_EVERY_MILLIS, Why.NEAR), pastAll)
        // Slowed for his money: no 2.5, 6 or 15 s beats, and the beat at once still comes.
        val cuesOnly = afterCue.copy(pace = Tempo.Pace(cuesOnly = true))
        assertEquals(stopped + 40_000, Tempo.next(cuesOnly).atMillis)
        assertEquals(Why.CUE, Tempo.next(base.copy(pace = Tempo.Pace(cuesOnly = true))).why)
    }

    @Test
    fun `a line of hers that has been said is something settled, and a beat comes at once after it`() {
        val ended = now - 50
        val f = Tempo.Facts(now, heLastAt = now - 60_000, hisSpeechEndedAt = now - 60_000, herSpeechEndedAt = ended, lastBeatStartAt = ended - 4_000)
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.CUE), Tempo.next(f))
        // Once a beat has had it, the silence beats follow.
        assertEquals(Tempo.Next(State.WITH_HIM, ended + 2_500, Why.SILENCE), Tempo.next(f.copy(lastBeatStartAt = ended + 10)))
    }

    @Test
    fun `a message he typed is due at once`() {
        val f = Tempo.Facts(now, typedSinceBeat = true, lastBeatStartAt = now - 100)
        assertEquals(Tempo.Next(State.ALONE, now, Why.TYPED), Tempo.next(f))
    }

    @Test
    fun `near him every 45 s, and an event brings a beat forward once per kind in a while`() {
        val near = Tempo.Facts(now, screenOnUnlocked = true, lastBeatStartAt = now - 10_000)
        assertEquals(Tempo.Next(State.NEAR, now + 35_000, Why.NEAR), Tempo.next(near))
        assertEquals(Tempo.Next(State.NEAR, now, Why.EVENT), Tempo.next(near.copy(eventSinceBeat = PhoneKinds.CHARGER_IN)))
        val tooSoon = near.copy(eventSinceBeat = PhoneKinds.CHARGER_IN, eventLastBroughtAt = now - 30_000)
        assertEquals(Tempo.Next(State.NEAR, now + 35_000, Why.NEAR), Tempo.next(tooSoon))
        // Her own-time budget spent: near him every 10 min, and the event waits for that beat.
        val slowed = near.copy(pace = Tempo.Pace(ownSlowed = true), eventSinceBeat = PhoneKinds.CHARGER_IN)
        assertEquals(Tempo.Next(State.NEAR, now - 10_000 + Tempo.OWN_SLOWED_NEAR_MILLIS, Why.NEAR), Tempo.next(slowed))
    }

    @Test
    fun `alone at the gap she picks, within 1 to 60 min, and at most an hour while she waits for him`() {
        val alone = Tempo.Facts(now, lastBeatStartAt = now)
        assertEquals(now + Tempo.ALONE_DEFAULT_MILLIS, Tempo.next(alone).atMillis)
        assertEquals(now + Tempo.ALONE_COLD_DEFAULT_MILLIS, Tempo.next(alone.copy(pace = Tempo.Pace(aloneDefaultMillis = Tempo.ALONE_COLD_DEFAULT_MILLIS))).atMillis)
        assertEquals(now + 20 * 60_000L, Tempo.next(alone.copy(chosenGapMillis = 20 * 60_000L)).atMillis)
        assertEquals(now + Tempo.MIN_GAP_MILLIS, Tempo.next(alone.copy(chosenGapMillis = 5_000L)).atMillis)
        assertEquals(now + Tempo.MAX_GAP_MILLIS, Tempo.next(alone.copy(chosenGapMillis = 10 * 60 * 60_000L)).atMillis)
        assertEquals(now + Tempo.UNTIL_HE_WRITES_MILLIS, Tempo.next(alone.copy(untilHeWrites = true)).atMillis)
        // Reading: events wait for her next beat.
        assertEquals(Why.ALONE, Tempo.next(alone.copy(eventSinceBeat = "result", attendsReading = true)).why)
        assertEquals(Why.EVENT, Tempo.next(alone.copy(eventSinceBeat = "result")).why)
        // Her own-time budget spent: she slows to the longest gap there is and does not stop, whatever gap she chose,
        // and no event brings a beat forward.
        val slowed = alone.copy(pace = Tempo.Pace(ownSlowed = true), chosenGapMillis = 5 * 60_000L, eventSinceBeat = "result")
        assertEquals(Tempo.Next(State.ALONE, now + Tempo.MAX_GAP_MILLIS, Why.ALONE), Tempo.next(slowed))
        // A message he types still reaches her at once.
        assertEquals(Tempo.Next(State.ALONE, now, Why.TYPED), Tempo.next(slowed.copy(typedSinceBeat = true)))
    }

    @Test
    fun `nothing startles - a touch, an unlock or the phone asking him something is an event at its own rate, and her name in his voice reaches her at once`() {
        // The rules have no startle left: nothing in them ends a beat of hers early.
        assertFalse(Tempo::class.java.declaredMethods.any { it.name.startsWith("startles") })
        // A touch of his, an unlock, his opening the phone and a question the phone asks him are ordinary events of the phone's:
        // they bring a beat forward only at the event rate, and cut nothing.
        for (kind in listOf(PhoneKinds.TOUCH, PhoneKinds.UNLOCKED, PhoneKinds.OPENED, PhoneKinds.ASKS_HIM)) {
            val waiting = Tempo.Facts(now = now, eventSinceBeat = kind, lastBeatStartAt = now - 1_000)
            assertEquals(kind, Why.EVENT, Tempo.next(waiting).why)
            assertEquals(kind, Why.ALONE, Tempo.next(waiting.copy(eventLastBroughtAt = now - 1_000)).why)
        }
        assertTrue(Tempo.saysHerName("ねえ、ゆめ"))
        assertFalse(Tempo.saysHerName("you mean it"))
        // Her name in his voice, said to her as his wake phrase, reaches her at once, as a message he types does; nothing waits on it.
        val alone = Tempo.Facts(now = now, calledSinceBeat = true, lastBeatStartAt = now - 500)
        assertEquals(Tempo.Next(State.ALONE, now, Why.CALLED), Tempo.next(alone))
        assertEquals(Tempo.Next(State.NEAR, now, Why.CALLED), Tempo.next(alone.copy(screenOnUnlocked = true)))
        assertEquals(Tempo.Next(State.WITH_HIM, now, Why.CALLED), Tempo.next(alone.copy(heLastAt = now - 1_000, hisSpeechNow = true)))
        // A message he typed in the same moment still names the beat, and asleep no beat comes for a call.
        assertEquals(Why.TYPED, Tempo.next(alone.copy(typedSinceBeat = true)).why)
        assertEquals(Tempo.Next(State.ASLEEP, null, null), Tempo.next(alone.copy(asleep = true)))
        // Without a call the same facts wait for her own gap: the call is what brings the beat.
        assertTrue(Tempo.next(alone.copy(calledSinceBeat = false)).atMillis!! > now)
    }

    @Test
    fun `before her first beat, the gaps count from the start of her mind, so the beat is not put off as time goes on`() {
        val started = now - 30_000
        // ALONE: the first beat at the start plus her gap, asked at any moment before it.
        val alone = Tempo.Facts(now, startedAt = started)
        val first = Tempo.next(alone).atMillis
        assertEquals(started + Tempo.ALONE_DEFAULT_MILLIS, first)
        assertEquals(first, Tempo.next(alone.copy(now = now + 4 * 60_000)).atMillis)
        assertEquals(started + Tempo.ALONE_DEFAULT_MILLIS, Tempo.next(alone.copy(now = started + Tempo.ALONE_DEFAULT_MILLIS)).atMillis)
        // NEAR: 45 s from the start, then due at once once that has passed.
        val near = Tempo.Facts(now, startedAt = started, screenOnUnlocked = true)
        assertEquals(Tempo.Next(State.NEAR, started + Tempo.NEAR_EVERY_MILLIS, Why.NEAR), Tempo.next(near))
        assertEquals(now + 20_000, Tempo.next(near.copy(now = now + 20_000)).atMillis)
        // WITH HIM and nobody has spoken: the pace of NEAR from the start.
        val chat = Tempo.Facts(now, startedAt = started, chatInFront = true)
        assertEquals(Tempo.Next(State.WITH_HIM, started + Tempo.NEAR_EVERY_MILLIS, Why.NEAR), Tempo.next(chat))
        assertEquals(started + Tempo.NEAR_EVERY_MILLIS, Tempo.next(chat.copy(now = now + 10_000)).atMillis)
        // Once she has beaten, her last beat is what counts.
        assertEquals(now + Tempo.ALONE_DEFAULT_MILLIS, Tempo.next(alone.copy(lastBeatStartAt = now)).atMillis)
    }

    @Test
    fun `with him and nobody has spoken yet, the pace of NEAR`() {
        val f = Tempo.Facts(now, chatInFront = true, lastBeatStartAt = now - 1_000)
        assertEquals(Tempo.Next(State.WITH_HIM, now - 1_000 + Tempo.NEAR_EVERY_MILLIS, Why.NEAR), Tempo.next(f))
        assertNull(Tempo.next(Tempo.Facts(now, hisSpeechNow = true)).atMillis)
    }
}
