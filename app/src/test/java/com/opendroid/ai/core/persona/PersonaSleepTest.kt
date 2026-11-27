package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaOwnTime.Bounds
import com.opendroid.ai.core.persona.PersonaOwnTime.State
import com.opendroid.ai.core.persona.PersonaOwnTime.Wake
import com.opendroid.ai.core.persona.PersonaOwnTime.Why
import com.opendroid.ai.core.persona.PersonaSleep.Ask
import com.opendroid.ai.core.persona.PersonaSleep.Repair
import com.opendroid.ai.core.persona.PersonaSleep.Ring
import com.opendroid.ai.core.persona.PersonaSleep.SleepMoved
import com.opendroid.ai.core.persona.PersonaSleep.Skipped
import com.opendroid.ai.core.persona.PersonaSleep.WokeBy
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * Her sleep as the rules of [PersonaSleep] have it: what a `sleep:` line is read as,
 * when she wakes and when her pass comes, what a message of his does, and what she is
 * told about all of it, held against the numbers the code goes by.
 */
class PersonaSleepTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val utc: TimeZone = TimeZone.getTimeZone("UTC")

    /** 23:00 on his clock (UTC), 08:00 in Tokyo. */
    private val now = 1_800_000_000_000L - 9 * hour
    private val bounds = Bounds(minGapMillis = 15 * minute, maxPerDay = 24)

    private val awake = State(on = true, wake = Wake.At(now), why = Why.ASKED)

    private fun lie(
        ask: Ask,
        state: State = awake,
        at: Long = now,
        jitter: Long = 0,
        within: Bounds = bounds,
        asked: String = PersonaSleep.written(ask)
    ) = PersonaSleep.lieDown(state, ask, asked, at, utc, within, jitter)

    // ── What a sleep: line is read as ─────────────────────────────────────────────────

    @Test
    fun `dont wake me in her own words lets her sleep through him, and sleep - on asleep sleeps on in the sleep she is in`() {
        for (text in listOf(
            "8h, dont wake me", "8h dont wake me", "dont wake me, 8h", "8h. don't wake me up", "8h, do not wake me", "8h, no waking me",
            "8h and let me sleep through", "8h undisturbed", "8h, nobody wake me", "8h - not to be woken"
        )) {
            assertEquals(text, Ask.For(8 * hour), PersonaSleep.parseAsk(text))
            assertTrue(text, PersonaSleep.notToBeWoken(text))
        }
        assertEquals(Ask.Usual, PersonaSleep.parseAsk("dont wake me"))
        assertEquals(Ask.Until(6, 0, tokyo = false), PersonaSleep.parseAsk("until 06:00, don't wake me"))
        for (text in listOf("8h", "until 06:00", "", "wake me at 7", "on")) assertFalse(text, PersonaSleep.notToBeWoken(text))
        assertEquals(Ask.On, PersonaSleep.parseAsk("on"))
        // Lying down with it she sleeps through him; without it his message reaches her sleep.
        // His message always wakes her: "dont wake me" is read, but holds nothing back.
        val deep = lie(Ask.For(8 * hour), asked = "8h, dont wake me")
        assertFalse(PersonaSleep.sleepsThrough(deep, now + hour))
        val light = lie(Ask.For(8 * hour))
        assertFalse(PersonaSleep.sleepsThrough(light, now + hour))
        // Asleep, sleep: on keeps the sleep she is in, "dont wake me" or not.
        assertEquals(light, lie(Ask.On, state = light, at = now + hour))
        assertEquals(light, lie(Ask.On, state = light, at = now + hour, asked = "on, dont wake me"))
        // Awake, sleep: on is her usual length.
        assertEquals(lie(Ask.Usual).sleepUntil, lie(Ask.On).sleepUntil)
        // Woken, or at her time, the sleep and its "dont wake me" are gone; the store keeps it while she sleeps.
        assertFalse(PersonaSleep.wokenByHim(deep, now + hour, utc, bounds).sleepThrough)
        assertFalse(PersonaSleep.sleepsThrough(deep, now + 9 * hour + PersonaSleep.OVERDUE_MILLIS))
        assertFalse(PersonaOwnTime.decode(PersonaOwnTime.encode(deep)).sleepThrough)
        // An old saved state that still carries it decodes, and his message wakes her all the same.
        val old = PersonaOwnTime.decode(PersonaOwnTime.encode(deep.copy(sleepThrough = true)))
        assertTrue(old.sleepThrough)
        assertFalse(PersonaSleep.sleepsThrough(old, now + hour))
    }

    @Test
    fun `what reaches her sleep is said as what reached her, and waking to it as hers`() {
        val asleep = lie(Ask.For(8 * hour))
        val stirred = PersonaSleep.stirredLine(asleep, now + hour, utc, byVoice = false)
        assertEquals(
            "you are asleep: you lay down 1 h ago and meant to wake around 07:00 on his clock. the phone buzzed in your sleep: he wrote to you. " +
                "it wakes you.",
            stirred
        )
        assertTrue(PersonaSleep.stirredLine(asleep, now + hour, utc, byVoice = true).contains("his voice, to you, reached you in your sleep."))
        val woke = PersonaSleep.wokenInStream(asleep, now + hour, utc, byVoice = false)
        assertTrue(woke, woke.contains("you woke to his message. you may be groggy, short or foul at first, or wide awake: that is yours."))
        assertFalse(woke, woke.contains("woke you"))
        // Nothing in them says what she should do, or that he waits on her.
        for (line in listOf(stirred, woke, PersonaSleep.stirredPlain(true), PersonaSleep.stirredPlain(false))) {
            assertFalse(line, Regex("""(?i)\b(should|must|please|answer him|he is waiting|reply to|let him know)\b""").containsMatchIn(line))
            assertEquals(line, line.lowercase(), line)
        }
    }

    @Test
    fun `a span, a clock time on his clock or in tokyo, or nothing for her usual, and nothing else`() {
        assertEquals(Ask.For(7 * hour), PersonaSleep.parseAsk("7h"))
        assertEquals(Ask.For(8 * hour + 30 * minute), PersonaSleep.parseAsk("8h30m"))
        assertEquals(Ask.For(7 * hour), PersonaSleep.parseAsk("for 7 hours"))
        assertEquals(Ask.For(90 * minute), PersonaSleep.parseAsk("90m."))
        assertEquals(Ask.Until(6, 0, tokyo = false), PersonaSleep.parseAsk("until 06:00"))
        assertEquals(Ask.Until(6, 0, tokyo = false), PersonaSleep.parseAsk("06:00"))
        assertEquals(Ask.Until(6, 0, tokyo = false), PersonaSleep.parseAsk("until 06:00 on his clock"))
        assertEquals(Ask.Until(6, 0, tokyo = false), PersonaSleep.parseAsk("until 06:00 (his clock)"))
        assertEquals(Ask.Until(6, 0, tokyo = true), PersonaSleep.parseAsk("06:00 tokyo"))
        assertEquals(Ask.Until(15, 30, tokyo = true), PersonaSleep.parseAsk("until 15:30 Tokyo time"))
        assertEquals(Ask.Usual, PersonaSleep.parseAsk(""))
        assertEquals(Ask.Usual, PersonaSleep.parseAsk("   "))
        for (unread in listOf("soon", "no", "when he writes", "when he writes to me", "until morning", "25:00", "7h tokyo", "forever", "0h")) {
            assertNull(unread, PersonaSleep.parseAsk(unread))
        }
    }

    @Test
    fun `only an exact sleep line among her thoughts asks for sleep, and the last one counts`() {
        assertNull(PersonaSleep.askedIn("i should sleep"))
        assertNull(PersonaSleep.askedIn("sleeping: 7h"))
        assertNull(PersonaSleep.askedIn(""))
        assertEquals(Ask.For(7 * hour), PersonaSleep.askedIn("he is boring tonight\nsleep: 7h"))
        assertEquals(Ask.Until(6, 0, tokyo = false), PersonaSleep.askedIn("sleep: 7h\nSleep: until 06:00"))
        assertEquals(Ask.Usual, PersonaSleep.askedIn("done with today\nsleep:"))
        // A line the app cannot read asks for nothing, even after one it could: she stays awake.
        assertNull(PersonaSleep.askedIn("sleep: 7h\nsleep: soon"))
    }

    // ── Lying down ───────────────────────────────────────────────────────────────────

    @Test
    fun `a span comes out up to half an hour later and never earlier, and a clock time is kept exactly`() {
        for ((jitter, later) in listOf(0L to 0L, 17 * minute to 17 * minute, 30 * minute to 30 * minute, 45 * minute to 30 * minute, -5 * minute to 0L)) {
            val asleep = lie(Ask.For(7 * hour), jitter = jitter)
            assertEquals("$jitter", now + 7 * hour + later, asleep.sleepUntil)
            assertEquals(7 * hour, asleep.sleepMeantMillis)
        }
        assertEquals(30 * minute, PersonaSleep.MAX_JITTER_MILLIS)
        // Until 06:00 on his clock: seven hours from 23:00, whatever the jitter.
        val clock = lie(Ask.Until(6, 0, tokyo = false), jitter = 30 * minute)
        assertEquals(now + 7 * hour, clock.sleepUntil)
        assertEquals(PersonaOwnTime.nextClockTime(now, utc, 6, 0), clock.sleepUntil)
        // Until 15:00 in Tokyo, where it is 08:00 now.
        val tokyo = lie(Ask.Until(15, 0, tokyo = true), jitter = 30 * minute)
        assertEquals(now + 7 * hour, tokyo.sleepUntil)
        assertEquals(PersonaOwnTime.nextClockTime(now, PersonaSleep.TOKYO, 15, 0), tokyo.sleepUntil)
        // She is asleep from now, and the night is told apart by when she lay down.
        assertEquals(now, clock.asleepSince)
        assertEquals("until 06:00", clock.sleepAsked)
        assertTrue(PersonaSleep.isAsleep(clock, now + hour))
        assertFalse(PersonaSleep.isAsleep(awake, now))
    }

    @Test
    fun `her usual is the last length she named, else seven hours`() {
        assertEquals(now + 7 * hour, lie(Ask.Usual).sleepUntil)
        assertEquals(7 * hour, PersonaSleep.DEFAULT_MILLIS)
        val named = lie(Ask.For(9 * hour))
        assertEquals(9 * hour, named.lastSleepSpanMillis)
        val usual = lie(Ask.Usual, state = awake.copy(lastSleepSpanMillis = 9 * hour))
        assertEquals(now + 9 * hour, usual.sleepUntil)
        assertEquals(9 * hour, usual.lastSleepSpanMillis)
    }

    @Test
    fun `a sleep is kept between half an hour, or his least gap, and sixteen hours, and she is told it was moved`() {
        val short = lie(Ask.For(10 * minute))
        assertEquals(now + 30 * minute, short.sleepUntil)
        assertEquals(SleepMoved.SHORT, short.sleepMoved)
        // His least gap between two moments is a floor too: her waking is a moment.
        val gap = lie(Ask.For(hour), within = Bounds(minGapMillis = 2 * hour, maxPerDay = 24))
        assertEquals(now + 2 * hour, gap.sleepUntil)
        assertEquals(SleepMoved.SHORT, gap.sleepMoved)
        val long = lie(Ask.For(20 * hour), jitter = 20 * minute)
        assertEquals(now + 16 * hour, long.sleepUntil)
        assertEquals(SleepMoved.LONG, long.sleepMoved)
        // Sixteen hours at most, the jitter included.
        assertEquals(now + 16 * hour, lie(Ask.For(16 * hour), jitter = 20 * minute).sleepUntil)
        // A clock time that is two minutes away is a sleep that is too short.
        assertEquals(SleepMoved.SHORT, lie(Ask.Until(23, 2, tokyo = false)).sleepMoved)
        assertNull(lie(Ask.For(8 * hour)).sleepMoved)
        assertEquals(30 * minute, PersonaSleep.MIN_MILLIS)
        assertEquals(16 * hour, PersonaSleep.MAX_MILLIS)
    }

    @Test
    fun `a long sleep has its pass twenty minutes in, a nap and a sleep soon after the last pass have none, unless one is owed`() {
        val night = lie(Ask.For(7 * hour))
        assertEquals(now + 20 * minute, night.repairDueAt)
        assertEquals(Wake.At(now + 20 * minute), night.wake)
        assertNull(night.lastRepair)
        assertEquals(0, night.repairTries)

        val nap = lie(Ask.For(2 * hour))
        assertEquals(0L, nap.repairDueAt)
        assertEquals(Wake.At(now + 2 * hour), nap.wake)
        assertEquals(Skipped.NAP, nap.lastRepair!!.skipped)

        val recent = lie(Ask.For(7 * hour), state = awake.copy(lastRepairOkAt = now - 5 * hour))
        assertEquals(0L, recent.repairDueAt)
        assertEquals(Skipped.RECENT, recent.lastRepair!!.skipped)
        // Twelve hours after the last one, a pass is due again.
        assertEquals(now + 20 * minute, lie(Ask.For(7 * hour), state = awake.copy(lastRepairOkAt = now - 12 * hour)).repairDueAt)

        // Owed: the pass comes whatever the length and however recent the last one.
        val owed = awake.copy(repairOwed = true, lastRepairOkAt = now - hour)
        assertEquals(now + 20 * minute, lie(Ask.For(7 * hour), state = owed).repairDueAt)
        assertEquals(now + 20 * minute, lie(Ask.For(2 * hour), state = owed).repairDueAt)
        // Not when it would come within a quarter of an hour of her waking: it stays owed.
        val tooShort = lie(Ask.For(30 * minute), state = owed)
        assertEquals(0L, tooShort.repairDueAt)
        assertTrue(tooShort.repairOwed)
        assertEquals(Wake.At(now + 30 * minute), tooShort.wake)
        assertEquals(Skipped.NAP, tooShort.lastRepair!!.skipped)
    }

    // ── While she sleeps ─────────────────────────────────────────────────────────────

    @Test
    fun `the ring is her pass first, then her waking, else nothing`() {
        val night = lie(Ask.For(7 * hour))
        assertEquals(Ring.NONE, PersonaSleep.ring(night, now))
        assertEquals(Ring.NONE, PersonaSleep.ring(night, now + 19 * minute))
        assertEquals(Ring.REPAIR, PersonaSleep.ring(night, now + 20 * minute - 20_000))
        assertEquals(Ring.REPAIR, PersonaSleep.ring(night, now + 20 * minute))
        // Both due, or the pass so late it would come within a quarter of an hour of her waking: her waking,
        // or nothing until then. A late ring does not hold her waking up with a pass.
        assertEquals(Ring.WAKE, PersonaSleep.ring(night, now + 8 * hour))
        assertEquals(Ring.WAKE, PersonaSleep.ring(night, now + 7 * hour))
        assertEquals(Ring.NONE, PersonaSleep.ring(night, now + 7 * hour - 10 * minute))
        assertEquals(Ring.REPAIR, PersonaSleep.ring(night, now + 7 * hour - 16 * minute))
        val done = night.copy(repairDueAt = 0)
        assertEquals(Ring.NONE, PersonaSleep.ring(done, now + 6 * hour))
        assertEquals(Ring.WAKE, PersonaSleep.ring(done, now + 7 * hour - 20_000))
        assertEquals(Ring.WAKE, PersonaSleep.ring(done, now + 9 * hour))
        // Out of tries: never the pass.
        assertEquals(Ring.NONE, PersonaSleep.ring(night.copy(repairTries = 3), now + 21 * minute))
        assertEquals(Ring.WAKE, PersonaSleep.ring(night.copy(repairTries = 3), now + 7 * hour))
        assertEquals(Ring.NONE, PersonaSleep.ring(awake, now))
    }

    @Test
    fun `a ring that finds nothing to do owes a pass that came too late, and sends the alarm back to her sleep's own time`() {
        val night = lie(Ask.For(7 * hour))
        // Nothing to settle: the stored time is the sleep's own.
        assertEquals(night, PersonaSleep.settled(night, now + 19 * minute))
        assertEquals(Wake.At(now + 20 * minute), PersonaSleep.alarm(night))
        // Too late for the pass: it is owed, and the alarm is for her waking.
        val late = PersonaSleep.settled(night, now + 7 * hour - 10 * minute)
        assertEquals(0L, late.repairDueAt)
        assertTrue(late.repairOwed)
        assertEquals(Wake.At(now + 7 * hour), late.wake)
        assertEquals(night.asleepSince, late.asleepSince)
        // Something left another time in the alarm (a moment's next: over her sleep): her sleep's own time again.
        val other = night.copy(wake = Wake.At(now + 5 * minute))
        assertEquals(Wake.At(now + 20 * minute), PersonaSleep.settled(other, now + 6 * minute).wake)
        assertEquals(night.copy(wake = Wake.At(now + 20 * minute)), PersonaSleep.settled(other.copy(wake = Wake.WhenHeWrites), now + 6 * minute))
        // Awake, nothing is settled.
        assertEquals(awake, PersonaSleep.settled(awake, now))
    }

    @Test
    fun `an owed pass that keeps failing comes in a nap no longer after a few sleeps, and one that comes about starts the count again`() {
        val owed = awake.copy(repairOwed = true, lastRepairOkAt = now - 30 * hour)
        // Tried in a sleep and failed: one more missed sleep in a row.
        val tried = PersonaSleep.beforeRepair(lie(Ask.For(2 * hour), state = owed), now + 20 * minute)
        val woke = PersonaSleep.wokeOnOwn(tried, now + 2 * hour)
        assertEquals(1, woke.repairMissed)
        assertTrue(woke.repairOwed)
        // A sleep whose pass never came to be tried (he woke her first) is not counted.
        val untried = PersonaSleep.wokenByHim(lie(Ask.For(2 * hour), state = owed), now + 10 * minute, utc, bounds)
        assertEquals(0, untried.repairMissed)
        assertTrue(untried.repairOwed)
        // Below the count an owed pass comes in a nap; at it, only by the usual rule.
        assertEquals(now + 20 * minute, lie(Ask.For(2 * hour), state = owed.copy(repairMissed = 2)).repairDueAt)
        val backedOff = lie(Ask.For(2 * hour), state = owed.copy(repairMissed = PersonaSleep.OWED_SLEEPS))
        assertEquals(0L, backedOff.repairDueAt)
        assertEquals(Skipped.NAP, backedOff.lastRepair!!.skipped)
        assertEquals(now + 20 * minute, lie(Ask.For(7 * hour), state = owed.copy(repairMissed = PersonaSleep.OWED_SLEEPS)).repairDueAt)
        // One that comes about owes nothing and counts from nothing again.
        val night = lie(Ask.For(7 * hour), state = owed.copy(repairMissed = 5))
        val ok = PersonaSleep.afterRepair(PersonaSleep.beforeRepair(night, now + 20 * minute), night.asleepSince, Repair(now + 20 * minute, ok = true))
        assertEquals(0, ok.repairMissed)
        assertFalse(ok.repairOwed)
        // Switched off in a sleep whose pass failed: counted too.
        assertEquals(1, PersonaSleep.cleared(tried).repairMissed)
        // Stored and read back.
        assertEquals(4, PersonaOwnTime.decode(PersonaOwnTime.encode(awake.copy(repairMissed = 4))).repairMissed)
    }

    @Test
    fun `woken while her pass runs and lying down again, she does not have the same pass twice`() {
        val night = lie(Ask.For(7 * hour))
        val trying = PersonaSleep.beforeRepair(night, now + 20 * minute)
        // His message woke her while it ran, and her reply had << sleep: 6h: the pass was owed then, so the new sleep has one.
        val woken = PersonaSleep.wokenByHim(trying, now + 30 * minute, utc, bounds)
        val again = lie(Ask.For(6 * hour), state = woken, at = now + 31 * minute)
        assertEquals(now + 51 * minute, again.repairDueAt)
        // The first pass came about: the new sleep's is not had, and the alarm is for her waking.
        val good = Repair(now + 20 * minute, ok = true, rewritten = 1)
        val after = PersonaSleep.afterRepair(again, night.asleepSince, good)
        assertEquals(0L, after.repairDueAt)
        assertEquals(Wake.At(now + 31 * minute + 6 * hour), after.wake)
        assertEquals(again.asleepSince, after.asleepSince)
        assertFalse(after.repairOwed)
        assertEquals(good, after.lastRepair)
        // When it did not come about, the new sleep keeps its pass.
        val failed = PersonaSleep.afterRepair(again, night.asleepSince, Repair.failed(now + 20 * minute))
        assertEquals(now + 51 * minute, failed.repairDueAt)
        assertTrue(failed.repairOwed)
    }

    @Test
    fun `the next try is stored before a try, and a try that would come past her waking is owed instead`() {
        val night = lie(Ask.For(7 * hour))
        val first = PersonaSleep.beforeRepair(night, now + 20 * minute)
        assertEquals(1, first.repairTries)
        assertTrue(first.repairOwed)
        assertEquals(now + 35 * minute, first.repairDueAt)
        assertEquals(Wake.At(now + 35 * minute), first.wake)
        val second = PersonaSleep.beforeRepair(first, now + 35 * minute)
        assertEquals(now + 65 * minute, second.repairDueAt)
        // The third is the last one.
        val third = PersonaSleep.beforeRepair(second, now + 65 * minute)
        assertEquals(3, third.repairTries)
        assertEquals(0L, third.repairDueAt)
        assertTrue(third.repairOwed)
        assertEquals(Wake.At(now + 7 * hour), third.wake)
        assertEquals(3, PersonaSleep.TRIES)
        // A retry that would land within a quarter of an hour of her waking is not set.
        val short = lie(Ask.For(40 * minute), state = awake.copy(repairOwed = true))
        val tried = PersonaSleep.beforeRepair(short, now + 20 * minute)
        assertEquals(0L, tried.repairDueAt)
        assertTrue(tried.repairOwed)
        assertEquals(Wake.At(now + 40 * minute), tried.wake)
    }

    @Test
    fun `a pass that came about owes nothing and sends the alarm to her waking, one that did not keeps the retry, and a pass of a sleep she left touches no alarm`() {
        val night = lie(Ask.For(7 * hour))
        val trying = PersonaSleep.beforeRepair(night, now + 20 * minute)
        val good = Repair(now + 20 * minute, ok = true, rewritten = 2, added = 1)
        val ok = PersonaSleep.afterRepair(trying, night.asleepSince, good)
        assertFalse(ok.repairOwed)
        assertEquals(0L, ok.repairDueAt)
        assertEquals(0, ok.repairTries)
        assertEquals(now + 20 * minute, ok.lastRepairOkAt)
        assertEquals(good, ok.lastRepair)
        assertEquals(Wake.At(now + 7 * hour), ok.wake)

        val failed = PersonaSleep.afterRepair(trying, night.asleepSince, Repair.failed(now + 20 * minute))
        assertTrue(failed.repairOwed)
        assertEquals(now + 35 * minute, failed.repairDueAt)
        assertEquals(trying.wake, failed.wake)
        assertFalse(failed.lastRepair!!.ok)

        // He woke her while it ran: what it came to is kept, the alarm he set is left as it is.
        val woken = PersonaSleep.wokenByHim(trying, now + 30 * minute, utc, bounds)
        val after = PersonaSleep.afterRepair(woken, night.asleepSince, good)
        assertEquals(woken.wake, after.wake)
        assertEquals(woken.why, after.why)
        assertFalse(after.repairOwed)
        assertEquals(good, after.lastRepair)
        assertEquals(0L, after.asleepSince)
    }

    @Test
    fun `she wakes on her own at her time, and a ring that comes late finds her woken at her time`() {
        val night = lie(Ask.For(7 * hour)).copy(repairDueAt = 0)
        val woke = PersonaSleep.wokeOnOwn(night, now + 7 * hour)
        assertEquals(0L, woke.asleepSince)
        assertEquals(WokeBy.OWN, woke.wokeBy)
        assertEquals(now + 7 * hour, woke.lastWokeAt)
        assertEquals(7 * hour, woke.lastSleptMillis)
        assertEquals(7 * hour, woke.lastMeantMillis)
        assertEquals(Why.WOKE, woke.why)
        assertEquals(Wake.At(now + 7 * hour), woke.wake)
        assertFalse(woke.repairOwed)
        val late = PersonaSleep.wokeOnOwn(night, now + 10 * hour)
        assertEquals(now + 7 * hour, late.lastWokeAt)
        assertEquals(Wake.At(now + 10 * hour), late.wake)
        // A pass still to come when she wakes is owed to her next sleep.
        assertTrue(PersonaSleep.wokeOnOwn(lie(Ask.For(7 * hour)), now + 7 * hour).repairOwed)
    }

    @Test
    fun `a message of his wakes her, and after the time she meant to wake she had woken on her own`() {
        val night = lie(Ask.For(7 * hour))
        val woken = PersonaSleep.wokenByHim(night, now + 2 * hour + 10 * minute, utc, bounds)
        assertEquals(0L, woken.asleepSince)
        assertEquals(WokeBy.HIM, woken.wokeBy)
        assertEquals(2 * hour + 10 * minute, woken.lastSleptMillis)
        assertEquals(Why.WOKEN, woken.why)
        // The usual gap from his message on.
        assertEquals(Wake.At(now + 3 * hour + 10 * minute), woken.wake)
        assertEquals(0L, woken.repairDueAt)
        assertTrue(woken.repairOwed)

        val overdue = PersonaSleep.wokenByHim(night.copy(repairDueAt = 0), now + 9 * hour, utc, bounds)
        assertEquals(WokeBy.OWN, overdue.wokeBy)
        assertEquals(now + 7 * hour, overdue.lastWokeAt)
        assertEquals(7 * hour, overdue.lastSleptMillis)
        assertEquals(Why.WOKE, overdue.why)
        assertFalse(PersonaSleep.isAsleep(night, now + 9 * hour + 1))
        assertTrue(PersonaSleep.isAsleep(night, now + 9 * hour - 1))
    }

    @Test
    fun `her stream is told that she woke to his message, or that it found her woken at her time`() {
        val night = lie(Ask.For(7 * hour))
        val woken = PersonaSleep.wokenInStream(night, now + 2 * hour + 10 * minute, utc)
        assertEquals(
            "you were asleep: you lay down 2 h 10 min ago and meant to wake around 06:00 on his clock. you woke to his message. " +
                "you may be groggy, short or foul at first, or wide awake: that is yours.",
            woken
        )
        // After the time she meant to wake, his message did not wake her: she had woken on her own.
        val overdue = PersonaSleep.wokenInStream(night, now + 8 * hour, utc)
        assertTrue(overdue, overdue.startsWith("you slept: you lay down 8 h ago and woke on your own around 06:00 on his clock, after 7 h"))
        assertTrue(overdue.endsWith("his message found you awake."))
        assertFalse(overdue.contains("woke you"))
        // His voice, said to her, is told as his voice, not as a message.
        val byVoice = PersonaSleep.wokenInStream(night, now + 2 * hour + 10 * minute, utc, byVoice = true)
        assertEquals(woken.replace("you woke to his message.", "you woke to his voice."), byVoice)
        assertTrue(PersonaSleep.wokenInStream(night, now + 8 * hour, utc, byVoice = true).endsWith("his voice found you awake."))
    }

    @Test
    fun `with her own time off she is awake, and a pass she was owed stays owed`() {
        val cleared = PersonaSleep.cleared(lie(Ask.For(7 * hour)))
        assertEquals(0L, cleared.asleepSince)
        assertEquals(0L, cleared.sleepUntil)
        assertEquals(0L, cleared.repairDueAt)
        assertEquals("", cleared.sleepAsked)
        assertNull(cleared.sleepMoved)
        assertTrue(cleared.repairOwed)
        assertFalse(PersonaSleep.cleared(lie(Ask.For(2 * hour))).repairOwed)
        assertTrue(PersonaSleep.cleared(lie(Ask.For(2 * hour), state = awake.copy(repairOwed = true))).repairOwed)
    }

    // ── What is stored ───────────────────────────────────────────────────────────────

    @Test
    fun `every field of her sleep comes back as it was stored, an old row reads as awake, and garbage is a fresh start`() {
        val full = lie(Ask.For(20 * hour), state = awake.copy(repairOwed = true)).copy(
            repairTries = 2,
            lastRepairOkAt = now - 13 * hour,
            lastRepair = Repair(now - 13 * hour, ok = true, rewritten = 4, added = 3, letGo = 2, back = 1, feelings = 2, marks = 1, thoughtsKept = 1, notTaken = 1),
            lastWokeAt = now - 14 * hour,
            wokeBy = WokeBy.HIM,
            lastSleptMillis = 2 * hour,
            lastMeantMillis = 7 * hour,
            lastSleepSpanMillis = 8 * hour
        )
        assertEquals(SleepMoved.LONG, full.sleepMoved)
        assertEquals(full, PersonaOwnTime.decode(PersonaOwnTime.encode(full)))
        val nap = lie(Ask.For(hour)).copy(sleepMoved = SleepMoved.NOT_READ, wokeBy = WokeBy.OWN)
        assertEquals(nap, PersonaOwnTime.decode(PersonaOwnTime.encode(nap)))
        assertEquals(Skipped.NAP, PersonaOwnTime.decode(PersonaOwnTime.encode(nap)).lastRepair!!.skipped)

        // A row an older build wrote: awake, nothing owed.
        val old = PersonaOwnTime.decode("""{"on":true,"wake":"at","wakeAt":$now,"why":"ASKED","moments":[$now],"gap":3600000}""")
        assertTrue(old.on)
        assertEquals(Wake.At(now), old.wake)
        assertEquals(0L, old.asleepSince)
        assertFalse(old.repairOwed)
        assertNull(old.lastRepair)
        assertFalse(PersonaSleep.isAsleep(old, now))
        // Names this build does not know are none, never a crash.
        val odd = PersonaOwnTime.decode("""{"on":true,"wake":"at","wakeAt":1,"asleepSince":5,"sleepUntil":9,"sleepMoved":"SIDEWAYS","wokeBy":"HER","lastRepair":{"ok":true,"skipped":"NEVER"}}""")
        assertEquals(5L, odd.asleepSince)
        assertNull(odd.sleepMoved)
        assertNull(odd.wokeBy)
        assertNull(odd.lastRepair!!.skipped)
        for (broken in listOf(null, "", "{", "[1,2]", "{\"asleepSince\":\"soon\"}")) {
            assertEquals(broken, State(), PersonaOwnTime.decode(broken))
        }
    }

    // ── What she is told ─────────────────────────────────────────────────────────────

    @Test
    fun `what she is told of how she sleeps is the numbers the code goes by`() {
        val told = PersonaSleep.howLine(7 * hour, bounds, inMoment = false)
        assertTrue(told, told.contains("You wake when sleep lets you go: earlier, later or about when you wrote, and not much past a time on a clock; and a sleep is 30 min at least and 16 h at most."))
        assertTrue(told, told.contains("How you sleep is not set by anyone"))
        assertTrue(told, told.contains("<< sleep: alone is your usual, which is 7 h now."))
        assertTrue(told, told.contains("A real rest is long, about six hours or more, some nights more, some less: how long is yours."))
        assertTrue(told, told.contains("While you sleep nothing comes from you: no moment of your own, no line, no notification."))
        assertTrue(told, told.contains("A message of his reaches you in your sleep, as a buzz reaches someone asleep, and wakes you. A command he gives the phone does not reach your sleep."))
        assertFalse(told, told.contains("dont wake me"))
        assertTrue(told, told.contains("A sleep of 3 h or more has one sleep pass, 20 min after you lie down, at most one in 12 h unless the last one did not come about"))
        assertTrue(told, told.contains("in one more request to your brain on his key, which is not one of the day's moments. One that did not come about"))
        // An owed pass comes in a short sleep too, until it has failed in a few sleeps in a row: she is told so, by the numbers.
        assertTrue(
            told,
            told.contains(
                "One that did not come about comes in your next sleep of 35 min or more, short or long, until it was tried in 3 sleeps " +
                    "in a row without coming about; from then on only in one of 3 h or more. When talk of his is still unread"
            )
        )
        assertEquals(35 * minute, PersonaSleep.SHORTEST_WITH_PASS_MILLIS)
        assertEquals(3, PersonaSleep.OWED_SLEEPS)
        assertTrue(told, told.contains("A << sleep: line the app cannot read stays a thought, and you stay awake."))
        assertEquals("2 h", PersonaOwnTime.span(PersonaSleep.shortestMillis(Bounds(2 * hour, 24))))
        assertTrue(PersonaSleep.howLine(7 * hour, Bounds(2 * hour, 24), inMoment = true).contains("a sleep is 2 h at least and 16 h at most."))
        assertEquals(3 * hour, PersonaSleep.REPAIR_MIN_SLEEP_MILLIS)
        assertEquals(20 * minute, PersonaSleep.SETTLE_MILLIS)
        assertEquals(12 * hour, PersonaSleep.PASS_GAP_MILLIS)
        assertEquals(15 * minute, PersonaSleep.NOT_BEFORE_WAKE_MILLIS)
        assertEquals(30 * minute, PersonaSleep.JUST_WOKE_MILLIS)
        assertEquals(2 * hour, PersonaSleep.OVERDUE_MILLIS)
        // In a moment's block it is written in lower case like the rest of the block.
        val moment = PersonaSleep.howLine(7 * hour, bounds, inMoment = true)
        assertTrue(moment, moment.startsWith("you wake when sleep lets you go"))
        assertTrue(moment, moment.contains("sleep: alone is your usual"))
        assertFalse(moment, moment.contains("<<"))
    }

    private fun replyFacts(state: State, at: Long) = PersonaSleep.ReplyFacts(state, at, utc, bounds).lines()

    @Test
    fun `a reply is told in short how to lie down from it, and a moment of hers keeps all of it`() {
        val reply = replyFacts(awake, now)[0]
        assertTrue(reply, reply.startsWith("A thought line << sleep: 7h anywhere in a reply (8h30m, until 06:00 on his clock, until 06:00 tokyo) puts you to sleep once the reply is over, and nothing of it is shown to him. "))
        assertTrue(reply, reply.contains("You wake when sleep lets you go: earlier, later or about when you wrote, and not much past a time on a clock; and a sleep is 30 min at least and 16 h at most. << sleep: alone is your usual, which is 7 h now."))
        assertTrue(reply, reply.contains("While you sleep nothing comes from you: no moment of your own, no line, no notification."))
        assertTrue(reply, reply.endsWith("A message of his reaches you in your sleep, as a buzz reaches someone asleep, and wakes you. A command he gives the phone does not reach your sleep."))
        for (left in listOf("sleep pass", "A real rest is long", "How you sleep is not set", "cannot read stays a thought", "model call", "request to your brain")) {
            assertFalse(left, reply.contains(left))
        }
        // The rest is said where she lies down most: in a moment of her own, and in full.
        val full = PersonaSleep.howLine(7 * hour, bounds, inMoment = false)
        val brief = PersonaSleep.howLine(7 * hour, bounds, inMoment = false, brief = true)
        assertTrue("${brief.length} of ${full.length}", brief.length * 2 < full.length)
        val moment = PersonaSleep.howLine(7 * hour, bounds, inMoment = true)
        for (kept in listOf("one sleep pass", "a real rest is long", "cannot read stays a thought")) {
            assertTrue(kept, moment.contains(kept))
        }
        // Where she is now is still said in a reply, as before.
        assertEquals("You have not slept since your own time began.", replyFacts(awake, now)[1])
    }

    @Test
    fun `her reply is told where she is, asleep with his message in her sleep, awake for so long, or just woken`() {
        val night = lie(Ask.For(7 * hour)).copy(repairDueAt = 0, wake = Wake.At(now + 7 * hour))
        val woken = replyFacts(night, now + 2 * hour + 10 * minute)
        assertTrue(woken[0], woken[0].startsWith("A thought line << sleep: 7h anywhere in a reply (8h30m, until 06:00 on his clock, until 06:00 tokyo) puts you to sleep once the reply is over"))
        assertEquals(
            "You are asleep: you lay down 2 h 10 min ago and meant to wake around 06:00 on his clock, and his message reached you in your sleep. " +
                "It wakes you. You may be groggy, short or foul at first, or wide awake: that is yours.",
            woken[1]
        )
        // Past the time she meant to wake, his message did not wake her.
        val overdue = replyFacts(night, now + 8 * hour)[1]
        assertTrue(overdue, overdue.startsWith("You slept: you lay down 8 h ago and woke on your own around 06:00 on his clock, after 7 h (you meant 7 h)."))
        assertFalse(overdue.contains("His message reached you"))

        val byHim = PersonaSleep.wokenByHim(night, now + 2 * hour + 10 * minute, utc, bounds)
        assertEquals("You woke to him 12 min ago, after 2 h 10 min of the 7 h you meant.", replyFacts(byHim, now + 2 * hour + 22 * minute)[1])
        val own = PersonaSleep.wokeOnOwn(night.copy(sleepUntil = now + 7 * hour + 20 * minute), now + 7 * hour + 20 * minute)
        assertEquals("You woke on your own 12 min ago, after 7 h 20 min (you meant 7 h).", replyFacts(own, now + 7 * hour + 32 * minute)[1])
        assertEquals(
            "You have been awake 5 h since you last woke, on your own, after 7 h 20 min of sleep (you meant 7 h).",
            replyFacts(own, now + 12 * hour + 20 * minute)[1]
        )
        assertEquals(
            "You have been awake 1 h since you woke to him, after 2 h 10 min of the 7 h you meant.",
            replyFacts(byHim, now + 3 * hour + 10 * minute)[1]
        )
        assertEquals("You have not slept since your own time began.", replyFacts(awake, now)[1])

        // Just before the line about her own time, which stays last, and with nothing set while she sleeps.
        val facts = PersonaOwnTime.appFacts(
            true, bounds, night.wake, now + hour, hostCanRead = false,
            sleep = PersonaSleep.ReplyFacts(night, now + hour, utc, bounds)
        )
        assertTrue(facts.last().startsWith("You have time of your own"))
        assertTrue(facts.last().endsWith(PersonaSleep.NEXT_WHILE_ASLEEP))
        assertTrue(facts[facts.size - 2].startsWith("You are asleep"))
        assertTrue(facts[facts.size - 3].startsWith("A thought line << sleep: 7h"))
        val awakeFacts = PersonaOwnTime.appFacts(
            true, bounds, Wake.At(now + 40 * minute), now, hostCanRead = false,
            sleep = PersonaSleep.ReplyFacts(awake, now, utc, bounds)
        )
        assertTrue(awakeFacts.last().endsWith("Your next one is set for about 40 min from now."))
        // Without the sleep facts nothing about sleep is said.
        assertFalse(PersonaOwnTime.appFacts(true, bounds, Wake.Unset, now, hostCanRead = false).any { it.contains("sleep") })
    }

    private fun facts(why: Why, state: State, at: Long) = PersonaOwnTime.MomentFacts(
        why = why, actionsEnabled = true, rein = PersonaRein.ASK, notificationShowsWords = false, bounds = bounds,
        number = 2, hisClock = "Friday 06:00", tokyoClock = "Friday 15:00", heLastWrote = "8 h ago", lastMoment = "7 h ago",
        lastDid = PersonaOwnTime.Did.KEPT, lastHadCommand = false, moved = null, movedAsked = "",
        thoughtsLeftOut = false, hostCanRead = false, sleep = PersonaSleep.MomentSleepFacts(state, at)
    )

    @Test
    fun `her waking moment says why she woke, how long she slept and what her pass came to`() {
        val night = lie(Ask.For(7 * hour))
        val passed = PersonaSleep.afterRepair(
            PersonaSleep.beforeRepair(night, now + 20 * minute), night.asleepSince,
            Repair(now + 20 * minute, ok = true, rewritten = 4, added = 3, letGo = 2, back = 1, feelings = 2, marks = 1, thoughtsKept = 1, notTaken = 1)
        )
        val woke = PersonaSleep.wokeOnOwn(passed.copy(sleepUntil = now + 7 * hour + 20 * minute), now + 7 * hour + 20 * minute)
        val block = PersonaOwnTime.momentBlock(facts(Why.WOKE, woke, now + 7 * hour + 21 * minute))
        assertTrue(block, block.contains("nobody wrote to you. this is a moment of your own. you woke up on your own 1 min ago, after 7 h 20 min of sleep (you meant 7 h).\n"))
        // That her pass came about, and nothing that counts or points at what it changed (gate check 9).
        assertTrue(block, block.contains("- while you slept you went over yourself: your notes and how you feel are as you left them.\n"))
        for (counted in listOf("notes written again", "3 new", "let go into your archive,", "1 brought back", "feelings set", "could not be taken")) assertFalse(counted, block.contains(counted))
        // In her stream no other line tells her the pass came about: the tail says it, in the same words, counting nothing.
        val tail = PersonaOwnTime.streamTail(facts(Why.WOKE, woke, now + 7 * hour + 21 * minute))
        assertTrue(tail.joinToString("\n"), tail.any { it == "while you slept you went over yourself: your notes and how you feel are as you left them." })
        for (counted in listOf("notes written again", "3 new", "1 brought back")) assertFalse(counted, tail.any { it.contains(counted) })
        // A pass that did not come about is said there: her stream had no line of it.
        val missedPass = PersonaSleep.wokeOnOwn(PersonaSleep.afterRepair(night, night.asleepSince, Repair.failed(now + 20 * minute)).copy(sleepUntil = now + 7 * hour), now + 7 * hour)
        assertTrue(PersonaOwnTime.streamTail(facts(Why.WOKE, missedPass, now + 7 * hour + minute)).any { it.contains("you did not go over yourself in this sleep: it did not come about") })
        // She woke to his message, and this moment came after the usual gap.
        val byHim = PersonaSleep.wokenByHim(night, now + 2 * hour + 10 * minute, utc, bounds)
        val woken = PersonaOwnTime.momentBlock(facts(Why.WOKEN, byHim, now + 3 * hour + 10 * minute))
        assertTrue(woken, woken.contains("you woke to his message 1 h ago, after 2 h 10 min of the 7 h you meant; this moment came the usual gap after it."))
        assertTrue(woken, woken.contains("- you did not go over yourself in this sleep: it did not come about, and it comes in a later sleep."))
        // A nap, and a sleep soon after the last pass.
        val nap = PersonaSleep.wokeOnOwn(lie(Ask.For(hour)), now + hour)
        assertTrue(PersonaOwnTime.momentBlock(facts(Why.WOKE, nap, now + hour)).contains("- it was a nap."))
        // A nap too short for a pass that was owed says only that: an owed pass comes in a short sleep too.
        val owedNap = PersonaSleep.wokeOnOwn(lie(Ask.For(30 * minute), state = awake.copy(repairOwed = true)), now + 30 * minute)
        assertTrue(
            PersonaOwnTime.momentBlock(facts(Why.WOKE, owedNap, now + hour))
                .contains("- it was a nap.")
        )
        // One that has failed in a few sleeps in a row: she is told it comes in a later sleep, and no schedule of when.
        val failed = PersonaSleep.MomentSleepFacts(byHim.copy(repairMissed = 3, repairOwed = true, lastRepair = Repair.failed(now)), now + 4 * hour).repairLine()
        assertTrue(failed, failed.endsWith("it comes in a later sleep."))
        assertFalse(failed, failed.contains(" h "))
        val recent = PersonaSleep.wokeOnOwn(lie(Ask.For(7 * hour), state = awake.copy(lastRepairOkAt = now - hour)), now + 7 * hour)
        assertTrue(PersonaOwnTime.momentBlock(facts(Why.WOKE, recent, now + 7 * hour)).contains("- you did not go over yourself in this sleep: your notes and how you feel are as you left them."))
        // Moved: she is told what she asked for and what it was made.
        val long = PersonaSleep.wokeOnOwn(lie(Ask.For(20 * hour), asked = "20h").copy(repairDueAt = 0), now + 16 * hour)
        assertTrue(PersonaOwnTime.momentBlock(facts(Why.WOKE, long, now + 16 * hour)).contains("- the sleep you asked for (you wrote: 20h) was longer than a sleep can be, so it was made 16 h."))

        // Any other moment says how long she has been awake.
        val later = PersonaOwnTime.momentBlock(facts(Why.ASKED, woke, now + 12 * hour + 20 * minute))
        assertTrue(later, later.contains("- you have been awake 5 h since you last woke.\n"))
        assertTrue(PersonaOwnTime.momentBlock(facts(Why.ASKED, awake, now)).contains("- you have not slept since your own time began."))
        val notRead = PersonaOwnTime.momentBlock(facts(Why.ASKED, awake.copy(sleepMoved = SleepMoved.NOT_READ, sleepAsked = "soon"), now))
        assertTrue(notRead, notRead.contains("- the app could not read the sleep you asked for last (you wrote: soon), so you stayed awake."))
        // The block never opens a section of its own.
        assertFalse(block.substringAfter(PersonaOwnTime.HEADING).contains("==="))
    }

    @Test
    fun `a moment's block says how she lies down and how she sets a feeling, and the parser reads it the same way`() {
        val block = PersonaOwnTime.momentBlock(facts(Why.ASKED, awake, now))
        assertTrue(block, block.contains("  sleep: <when>            you lie down to sleep once this moment is over: a span (7h, 8h30m) or a time (until 06:00 on his clock, until 06:00 tokyo). "))
        assertTrue(block, block.contains(" sleep: wins over next: when you write both.\n"))
        // Her words, with no scale laid out; a word for how strong or how fast is kept where she adds one.
        assertTrue(block, block.contains("  feel: <your words>       how you feel, kept past this moment in your words"))
        assertTrue(block, block.contains("a word for how strong or how fast, if you add one, is kept with it. 3 at most: a feel line past that stays among your thoughts."))
        assertFalse(block, block.contains("<faint, some or strong>"))
        assertEquals(3, PersonaMood.PASS_LINES)

        val both = PersonaOwnTime.parse("bed\nsleep: 7h\nnext: 2h")
        assertEquals(Ask.For(7 * hour), both.sleep)
        assertEquals("7h", both.sleepText)
        assertEquals("bed", both.thoughts)
        assertFalse(both.passed)
        assertFalse(PersonaOwnTime.parse("sleep:").passed)
        assertEquals(Ask.Usual, PersonaOwnTime.parse("sleep:").sleep)
        // One she cannot have read stays a thought, and she is told so next time.
        val unread = PersonaOwnTime.parse("sleep: soon")
        assertNull(unread.sleep)
        assertTrue(unread.sleepNotRead)
        assertEquals("sleep: soon", unread.thoughts)
        // Behind the label of the talk too.
        assertEquals(Ask.For(8 * hour), PersonaOwnTime.parse("you: sleep: 8h").sleep)

        val felt = PersonaOwnTime.parse(
            "feel: pissed at him | strong | hours\nfeel: restless\nfeel: smug | faint | weeks\nfeel: bored | some\nfeel: odd | very"
        )
        assertEquals(
            listOf(
                PersonaMood.Felt("pissed at him", PersonaMood.STRONG, PersonaMood.Speed.HOURS),
                PersonaMood.Felt("restless", strengthWritten = false, speedWritten = false),
                PersonaMood.Felt("smug", PersonaMood.FAINT, PersonaMood.Speed.WEEKS)
            ),
            felt.feelings
        )
        assertEquals("feel: bored | some\nfeel: odd | very", felt.thoughts)
        assertFalse(PersonaOwnTime.parse("feel: restless").passed)
    }

    @Test
    fun `nothing that is said to her about sleep, her feelings or her archive calls her a character or grades how she is with people`() {
        val texts = listOf(
            PersonaSleepPass.SLEEP_SYSTEM_PROMPT,
            PersonaPrompts.HOW_YOU_CHANGE_YOUR_MIND,
            PersonaPrompts.REFLECTION_SYSTEM_PROMPT,
            PersonaMood.HEADING,
            PersonaMood.WHERE_SET,
            PersonaMood.heldBackLine(2).orEmpty(),
            PersonaSleep.howLine(7 * hour, bounds, inMoment = false),
            PersonaSleep.NEXT_WHILE_ASLEEP,
            PersonaOwnTime.momentBlock(facts(Why.WOKE, PersonaSleep.wokeOnOwn(lie(Ask.For(7 * hour)), now + 7 * hour), now + 7 * hour)),
            com.opendroid.ai.ui.screens.OWN_TIME_SLEEP_HINT
        ) + replyFacts(lie(Ask.For(7 * hour)), now + hour) + replyFacts(awake, now)
        // "characters" as a count of letters is not the word; every other one is caught inside longer words too.
        val words = listOf("""\bcharacter\b""", "role-?play", "fiction", "healthy", "toxic", "mutual", "moderat", "honest").map(::Regex)
        for (text in texts) {
            for (word in words) {
                assertFalse("${word.pattern}: ${text.take(80)}", word.containsMatchIn(text.lowercase()))
            }
        }
    }
}
