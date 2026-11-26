package com.opendroid.ai.core.mind

import com.opendroid.ai.core.persona.PersonaOwnTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/**
 * The small pure parts the wiring of her mind rests on: her `next:` line as her stream keeps it
 * (the old own-time plan, moved into [Tempo]), "think slowly until he writes" near him as well as
 * alone, the phone's events as kinds ([PhoneSenses]), and the door the rest of the app reaches her
 * by ([MindPresence]).
 */
class MindPartsTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 1_800_000_000_000L - (1_800_000_000_000L % 86_400_000L)

    @Test
    fun `her next line becomes her standing gap, inside the bounds, and when he writes never stops her`() {
        val standing = Standing()
        assertEquals(20 * 60_000L, Tempo.afterWish(standing, PersonaOwnTime.Wish.After(20 * 60_000L), day, utc)!!.chosenGapMillis)
        // A span past the bounds is brought inside them.
        assertEquals(Tempo.MAX_GAP_MILLIS, Tempo.afterWish(standing, PersonaOwnTime.Wish.After(5 * 3_600_000L), day, utc)!!.chosenGapMillis)
        assertEquals(Tempo.MIN_GAP_MILLIS, Tempo.afterWish(standing, PersonaOwnTime.Wish.After(5_000L), day, utc)!!.chosenGapMillis)
        // A time on his clock: the gap until then (10:00 to 10:30 is 30 min).
        val at = Tempo.afterWish(standing, PersonaOwnTime.Wish.At(10, 30), day + 10 * 3_600_000L, utc)!!
        assertEquals(30 * 60_000L, at.chosenGapMillis)
        assertFalse(at.untilHeWrites)
        // "when he writes": she thinks slowly until he does, keeping the gap she had.
        val waiting = Tempo.afterWish(Standing(chosenGapMillis = 7 * 60_000L), PersonaOwnTime.Wish.WhenHeWrites, day, utc)!!
        assertTrue(waiting.untilHeWrites)
        assertEquals(7 * 60_000L, waiting.chosenGapMillis)
        // A named gap ends the wait.
        assertFalse(Tempo.afterWish(waiting, PersonaOwnTime.Wish.After(15 * 60_000L), day, utc)!!.untilHeWrites)
        // Nothing the app can read: her gap stays.
        assertNull(Tempo.afterWish(standing, null, day, utc))
        // The wish reads as the old own-time plan read it.
        assertEquals(PersonaOwnTime.Wish.WhenHeWrites, PersonaOwnTime.parseWish("when he writes"))
    }

    @Test
    fun `while she thinks slowly until he writes, near him and alone her beats are an hour apart, and events still come`() {
        val start = day + 9 * 3_600_000L
        val near = Tempo.Facts(now = start + 60_000L, screenOnUnlocked = true, lastBeatStartAt = start, untilHeWrites = true)
        val next = Tempo.next(near)
        assertEquals(Tempo.State.NEAR, next.state)
        assertEquals(start + Tempo.UNTIL_HE_WRITES_MILLIS, next.atMillis)
        val alone = Tempo.next(near.copy(screenOnUnlocked = false))
        assertEquals(Tempo.State.ALONE, alone.state)
        assertEquals(start + Tempo.UNTIL_HE_WRITES_MILLIS, alone.atMillis)
        // Without the wait, near him is every 45 s.
        assertEquals(start + Tempo.NEAR_EVERY_MILLIS, Tempo.next(near.copy(untilHeWrites = false, now = start + 1_000L)).atMillis)
        // His unlock still brings a beat forward while she waits.
        val unlocked = Tempo.next(near.copy(eventSinceBeat = PhoneKinds.UNLOCKED))
        assertEquals(Tempo.Why.EVENT, unlocked.why)
        assertEquals(near.now, unlocked.atMillis)
        // His voice ends it: with him, she beats as he talks.
        assertEquals(Tempo.State.WITH_HIM, Tempo.state(near.copy(hisSpeechNow = true)))
    }

    @Test
    fun `the phone's broadcasts and changes are her body's events, by kind only`() {
        assertEquals(PhoneKinds.UNLOCKED, PhoneSenses.kindOf(android.content.Intent.ACTION_USER_PRESENT))
        assertEquals(PhoneKinds.SCREEN_OFF, PhoneSenses.kindOf(android.content.Intent.ACTION_SCREEN_OFF))
        assertEquals(PhoneKinds.CHARGER_IN, PhoneSenses.kindOf(android.content.Intent.ACTION_POWER_CONNECTED))
        assertEquals(PhoneKinds.CHARGER_OUT, PhoneSenses.kindOf(android.content.Intent.ACTION_POWER_DISCONNECTED))
        assertNull(PhoneSenses.kindOf("com.example.SOMETHING"))
        assertNull(PhoneSenses.kindOf(null))
        assertEquals(PhoneSenses.ACTIONS.size, PhoneSenses.ACTIONS.mapNotNull(PhoneSenses::kindOf).size)
        assertEquals(PhoneKinds.EARBUDS_IN, PhoneSenses.earbuds(before = false, after = true))
        assertEquals(PhoneKinds.EARBUDS_OUT, PhoneSenses.earbuds(before = true, after = false))
        assertNull(PhoneSenses.earbuds(before = true, after = true))
        assertEquals(PhoneKinds.CHAT_OPENED, PhoneSenses.chat(true))
        assertEquals(PhoneKinds.CHAT_CLOSED, PhoneSenses.chat(false))
        // An unlock is an event of the phone's: it brings her next beat forward at the event rate and cuts nothing.
        val unlock = PhoneSenses.kindOf(android.content.Intent.ACTION_USER_PRESENT)!!
        assertEquals(Tempo.Why.EVENT, Tempo.next(Tempo.Facts(now = day, eventSinceBeat = unlock, lastBeatStartAt = day - 1_000)).why)
    }

    @Test
    fun `the door into her mind is open only while her mind runs, and a stopped mind never shuts a newer one out`() {
        val presence = MindPresence()
        assertFalse(presence.live)
        assertFalse(presence.offer(Typed(day, "hi")))
        assertFalse(presence.tell(day, "a line"))
        fun mind(timeline: LiveTimeline) = HerMind(
            link = object : MindLink {
                override suspend fun beat(request: BeatPrompt.Request, onPiece: suspend (String) -> Unit) = MindLink.Result(MindUsage())
                override suspend fun brain() = SelfModel.Brain("m", "r", "w")
                override suspend fun hears() = false
            },
            voice = object : com.opendroid.ai.core.voice.own.HerVoice {
                override suspend fun speak(lineId: Long, text: String, style: Int) = com.opendroid.ai.core.voice.own.SpokenResult(lineId, 0, true, false)
                override fun trailOff() = Unit
                override fun stopNow() = Unit
                override val speaking = kotlinx.coroutines.flow.MutableStateFlow(false)
                override fun heardUntil(): Pair<Long, Int>? = null
            },
            timeline = timeline,
            hisSpeechNow = kotlinx.coroutines.flow.MutableStateFlow(false),
            self = object : MindSelf {
                override suspend fun prompt(nowMillis: Long) = HerPrompt("", "")
                override suspend fun asleepUntil(nowMillis: Long): Long? = null
                override suspend fun awakeSince(): Long? = null
                override suspend fun kidInFront(nowMillis: Long) = false
                override suspend fun standing() = Standing()
                override suspend fun saveStanding(standing: Standing) = Unit
                override suspend fun keep(kept: Kept) = Unit
                override suspend fun herLine(line: HerLine) = Unit
                override suspend fun hisRows(rows: List<HisRow>) = Unit
                override suspend fun act(act: MindAct) = Unit
                override suspend fun recall(words: String, nowMillis: Long) = emptyList<String>()
            },
            body = MindBody { BodyFacts() },
            ledger = MindLedger { day },
            settings = { MindSettings() }
        )
        val oldTimeline = LiveTimeline { utc }
        val old = mind(oldTimeline)
        presence.attach(old)
        assertTrue(presence.live)
        assertTrue(presence.tell(day, "the app's line"))
        assertTrue(presence.offer(Typed(day, "hi")))
        assertTrue(oldTimeline.hasPending())
        val newer = mind(LiveTimeline { utc })
        presence.attach(newer)
        presence.detach(old)
        assertTrue(presence.live)
        presence.detach(newer)
        assertFalse(presence.live)
    }
}
