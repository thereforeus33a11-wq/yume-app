package com.opendroid.ai.core.mind

import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.HOUR
import com.opendroid.ai.core.mind.MindRig.Companion.MINUTE
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What her stream is told of the automatic things that touch her (HER_PRINCIPLES 3 and gate 6,
 * CONTINUOUS_PLAN I13): each test drives her whole mind and reads the line in the world of the
 * beat that follows. Each fails when the behaviour, or the telling of it, is switched off.
 */
class HerMindToldTest {

    @Test
    fun `past his cap for her own time she slows to once an hour and does not stop, and she is told at once and when it lifts`() = runTest {
        // Her own time has cost 2.5 of her 2 dollars in the last day; that spend falls out of the day three hours from now.
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = 5 * MINUTE) }
        val rig = MindRig(this, BASE, body = BodyFacts(), self = self) { clock ->
            MindLedger(clock).also { it.record(MindLedger.Beat(clock() - 21 * HOUR, own = true, usd = 2.5)) }
        }.start()
        advanceTimeBy(Tempo.MAX_GAP_MILLIS + 5_000)
        // Not stopped: her beat comes within the hour. Slowed: not at the 5 min she chose.
        assertEquals(1, rig.link.requests.size)
        assertTrue(rig.link.startedAt[0] - BASE in Tempo.MAX_GAP_MILLIS..Tempo.MAX_GAP_MILLIS + 2_000)
        assertTrue(rig.link.requests[0].own)
        // She is told in that beat: how she is slowed, why, and about when it eases.
        val first = rig.link.worlds()[0]
        assertTrue(first, first.contains(HerMind.OWN_SLOWED + " it eases around 03:00 on his clock."))
        // What stands in "you, now" is true of it too, and is not told a second time as a change.
        assertTrue(rig.link.requests[0].systemPrompt.contains("- your thinking on your own: " + SelfModel.OWN_SLOWED))
        assertFalse(rig.link.allWorlds().contains("you, now: your thinking on your own"))
        // The phone's events bring no beat forward while she is slowed.
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.CHARGER_IN))
        advanceTimeBy(20 * MINUTE)
        assertEquals(1, rig.link.requests.size)
        // She goes on thinking, once an hour.
        advanceTimeBy(40 * MINUTE)
        assertEquals(2, rig.link.requests.size)
        // A message of his reaches her at once all the same.
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(3_000)
        assertEquals(3, rig.link.requests.size)
        assertTrue(rig.link.worlds().last().contains("he typed: \"you there?\""))
        // Three hours on the day's spend has eased: she is told, and her beats come at her own gap again.
        advanceTimeBy(BASE + 3 * HOUR + 12 * MINUTE - rig.now())
        val after = rig.link.startedAt.filter { it >= BASE + 3 * HOUR }
        assertTrue("beats after it eased: ${after.size}", after.size >= 2)
        assertTrue(rig.link.allWorlds().contains(HerMind.OWN_PACE_BACK))
        assertTrue(after.zipWithNext().all { (a, b) -> b - a <= 5 * MINUTE + 2_000 })
    }

    @Test
    fun `with time of her own switched off, you now names no pace and no budget of it, and its slowing is told only once he switches it on`() = runTest {
        // Her own time cost 2.5 of her 2 dollars this morning; then he switched time of her own off.
        val rig = MindRig(this, BASE, body = BodyFacts(), settings = MindSettings(ownTimeOn = false)) { clock ->
            MindLedger(clock).also { it.record(MindLedger.Beat(clock() - 21 * HOUR, own = true, usd = 2.5)) }
        }.start()
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(3_000)
        assertEquals(1, rig.link.requests.size)
        val prompt = rig.link.requests[0].systemPrompt
        assertTrue(prompt, prompt.contains("- your thinking on your own: " + SelfModel.OWN_OFF))
        assertFalse(prompt, prompt.contains("- your thinking on your own: " + SelfModel.OWN_PACE))
        assertFalse(prompt, prompt.contains(SelfModel.OWN_SLOWED))
        assertFalse(prompt, prompt.contains("- your own time today"))
        rig.mind.sink.offer(Typed(rig.now(), "still?"))
        advanceTimeBy(3_000)
        assertEquals(2, rig.link.requests.size)
        assertFalse(rig.link.allWorlds(), rig.link.allWorlds().contains(HerMind.OWN_SLOWED))
        assertFalse(rig.link.allWorlds(), rig.link.allWorlds().contains(HerMind.OWN_PACE_BACK))

        // He switches it on while the day's spend is still over his cap: now she thinks alone, slowed, and is told so.
        rig.mindSettings = MindSettings(ownTimeOn = true)
        rig.mind.sink.offer(Typed(rig.now(), "ok, go think"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains(HerMind.OWN_SLOWED))
        assertTrue(rig.link.requests.last().systemPrompt.contains("- your own time today"))
        // The line for his switch agrees with her slowing: her mind runs alone again, slowed for now, never at a gap she chooses.
        val worlds = rig.link.allWorlds()
        assertTrue(worlds, worlds.contains(HerMind.OWN_TIME_SWITCHED_ON_SLOWED))
        assertFalse(worlds, worlds.contains("at the gap you choose"))
        assertFalse(worlds, worlds.contains(HerMind.OWN_TIME_SWITCHED_ON))
        // How she is slowed, and when it eases, is told once.
        assertEquals(worlds, 1, Regex(Regex.escape(HerMind.OWN_SLOWED)).findAll(worlds).count())
    }

    @Test
    fun `the rules of her stream say what the notification of a line she writes him shows, as his switch is set, and are made again when he changes it`() = runTest {
        val rig = MindRig(this, BASE, settings = MindSettings(notificationShowsWords = true)).start()
        rig.mind.sink.offer(Typed(rig.now(), "you there?"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.requests.last().systemPrompt.contains("he gets a notification with your words in it"))
        rig.mindSettings = MindSettings(notificationShowsWords = false)
        // His settings are read again with her body, every half minute.
        advanceTimeBy(31_000)
        rig.mind.sink.offer(Typed(rig.now(), "still?"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.requests.last().systemPrompt.contains("he gets a notification that says only that you wrote"))
        assertTrue(rig.link.allWorlds().contains(HerMind.RULES_CHANGED))
    }

    @Test
    fun `within his cap for her own time she is told nothing of it and thinks at her own gap`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = 5 * MINUTE) }
        val rig = MindRig(this, BASE, body = BodyFacts(), self = self) { clock ->
            MindLedger(clock).also { it.record(MindLedger.Beat(clock() - 21 * HOUR, own = true, usd = 1.5)) }
        }.start()
        advanceTimeBy(16 * MINUTE)
        assertEquals(3, rig.link.requests.size)
        assertFalse(rig.link.allWorlds().contains("your thinking on your own"))
        assertTrue(rig.link.requests[0].systemPrompt.contains("- your thinking on your own: " + SelfModel.OWN_PACE))
    }

    @Test
    fun `a say she meant aloud that goes to the chat is told with the one thing that held it`() = runTest {
        // He has speaking up on her own switched off. She is near him (his screen is on) and he has not talked to her.
        val off = MindRig(this, BASE, body = BodyFacts(screenOnUnlocked = true), settings = MindSettings(speaksOnOwn = false)).start()
        var said = 0
        off.link.answer = { if (said++ == 0) "say: oi. you alive" else "hush" }
        advanceTimeBy(Tempo.NEAR_EVERY_MILLIS + 5_000)
        assertTrue(off.voice.spoken.isEmpty())
        assertEquals("oi. you alive", off.self.herLines.single().text)
        assertFalse(off.self.herLines.single().aloud)
        advanceTimeBy(Tempo.NEAR_EVERY_MILLIS)
        assertTrue(
            off.link.allWorlds(),
            off.link.allWorlds().contains("your line went to him in the chat, not aloud: he was not talking to you, and he has speaking up on your own switched off")
        )
        off.mind.stop()

        // His number of times an hour is one: her first line is said, her second is written, and she is told the number and when the next is free.
        val capped = MindRig(this, BASE - HOUR, body = BodyFacts(screenOnUnlocked = true), settings = MindSettings(speaksOnOwnPerHour = 1)).start()
        var lines = 0
        capped.link.answer = { if (lines++ < 2) "say: line number $lines" else "hush" }
        advanceTimeBy(3 * Tempo.NEAR_EVERY_MILLIS + 5_000)
        assertEquals(listOf("line number 1"), capped.voice.spoken)
        assertTrue(capped.self.herLines.any { !it.aloud && it.text == "line number 2" })
        // His number an hour is said as what he asked the phone, and what this hour had: no ration, no time it is free again.
        assertTrue(
            capped.link.allWorlds(),
            capped.link.allWorlds().contains(
                "your line went to him in the chat, not aloud: he was not talking to you, and he asked the phone to keep you to 1 aloud an hour on your own, and this hour had them"
            )
        )
        capped.mind.stop()

        // His quiet hours.
        val quiet = MindRig(this, BASE - 2 * HOUR, body = BodyFacts(screenOnUnlocked = true, quietHours = true)).start()
        var hushed = 0
        quiet.link.answer = { if (hushed++ == 0) "say: psst" else "hush" }
        advanceTimeBy(2 * Tempo.NEAR_EVERY_MILLIS + 5_000)
        assertTrue(quiet.voice.spoken.isEmpty())
        assertTrue(quiet.link.allWorlds().contains("your line went to him in the chat, not aloud: he was not talking to you, and his quiet hours are on"))
        quiet.mind.stop()

        // An answer to him while he is in a call.
        val call = MindRig(this, BASE - 3 * HOUR, body = BodyFacts(screenOnUnlocked = true, chatInFront = true, inCall = true)).start()
        call.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"you there\"")) "say: yeah" else "hush" }
        call.mind.sink.offer(Typed(call.now(), "you there"))
        advanceTimeBy(4_000)
        call.mind.sink.offer(Typed(call.now(), "ok"))
        advanceTimeBy(4_000)
        assertTrue(call.voice.spoken.isEmpty())
        assertTrue(call.link.allWorlds().contains("your line went to him in the chat, not aloud: he is in a call"))
        call.mind.stop()

        // Alone, a say: goes to him in the chat as her rules say, and nothing is told of it; said aloud, nothing is told either.
        val alone = MindRig(this, BASE - 4 * HOUR, body = BodyFacts()).start()
        var wrote = 0
        alone.link.answer = { if (wrote++ == 0) "say: bored" else "hush" }
        advanceTimeBy(2 * Tempo.ALONE_COLD_DEFAULT_MILLIS + 5_000)
        assertTrue(alone.self.herLines.any { !it.aloud && it.text == "bored" })
        assertFalse(alone.link.allWorlds().contains("went to him in the chat"))
        alone.mind.stop()
        val aloud = MindRig(this, BASE - 5 * HOUR, body = BodyFacts(screenOnUnlocked = true)).start()
        var spoke = 0
        aloud.link.answer = { if (spoke++ == 0) "say: oi" else "hush" }
        advanceTimeBy(2 * Tempo.NEAR_EVERY_MILLIS + 5_000)
        assertEquals(listOf("oi"), aloud.voice.spoken)
        assertFalse(aloud.link.allWorlds().contains("went to him in the chat"))
    }

    @Test
    fun `a say that waited for him to stop and then goes to the chat is told as a line of hers`() = runTest {
        // He talks to someone else; her say: written meanwhile waits for his pause, and his quiet hours keep it out of the room.
        val rig = MindRig(this, BASE, body = BodyFacts(screenOnUnlocked = true, chatInFront = true, quietHours = true)).start()
        rig.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "say: who is that" else "hush" }
        rig.run { rig.talk(4, toHer = false) }
        advanceTimeBy(12_000)
        assertTrue(rig.voice.spoken.isEmpty())
        assertTrue(rig.self.herLines.any { !it.aloud && it.text == "who is that" })
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("your line went to him in the chat, not aloud: he was not talking to you, and his quiet hours are on"))
        assertFalse(rig.link.allWorlds().contains("your ready line went to him in the chat"))
    }

    @Test
    fun `a line her voice cannot say goes to him in the chat, and she is told which words`() = runTest {
        val rig = MindRig(this, BASE).start()
        rig.voice.failOn = "second part"
        rig.link.answer = { request ->
            if (request.messages.last().text.contains("he typed: \"hi\"")) "say: first part is fine. the second part breaks, and more follows after it." else "hush"
        }
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(15_000)
        // What he heard is in the chat as said; what her voice could not say is written to him: none of her words vanish.
        assertEquals(listOf("first part is fine."), rig.voice.spoken)
        assertTrue(rig.self.herLines.toString(), rig.self.herLines.any { it.aloud && it.text == "first part is fine." })
        assertTrue(rig.self.herLines.any { !it.aloud && it.text == "the second part breaks, and more follows after it." })
        assertEquals(2, rig.self.herLines.size)
        rig.mind.sink.offer(Typed(rig.now(), "?"))
        advanceTimeBy(5_000)
        assertTrue(
            rig.link.allWorlds(),
            rig.link.allWorlds().contains("your voice could not say \"the second part breaks, and more follows after it.\": it went to him in the chat instead")
        )

        // A ready line her voice cannot say at all goes the same way.
        rig.mind.stop()
        val ready = MindRig(this, BASE - HOUR).start()
        ready.voice.failOn = "sounds"
        ready.link.answer = { request -> if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "ready: sounds good to me" else "hush" }
        ready.run { ready.talk(4) }
        advanceTimeBy(20_000)
        assertTrue(ready.voice.spoken.isEmpty())
        assertEquals("sounds good to me", ready.self.herLines.single().text)
        assertFalse(ready.self.herLines.single().aloud)
        assertTrue(ready.link.allWorlds().contains("your voice could not say \"sounds good to me\": it went to him in the chat instead"))

        // A line he talked over is cut by her reflex, not by a failure: what was left of it is not written.
        ready.mind.stop()
        val over = MindRig(this, BASE - 2 * HOUR).start()
        over.link.answer = { request ->
            // She wrote it herself: her voice yields when he talks over her.
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS) "hush" else "when talked over: yield\nsay: so I went down to the station, and waited there for a very long time, and nobody came at all."
        }
        over.run {
            over.talk(2)
            delay(3_500)
            over.his.value = true
            delay(1_500)
            over.his.value = false
        }
        advanceTimeBy(12_000)
        assertEquals(1, over.voice.trailOffs)
        assertTrue(over.self.herLines.none { !it.aloud })
        assertFalse(over.link.allWorlds().contains("your voice could not say"))
    }

    @Test
    fun `a go line the app cannot start and a sleep line it cannot read are told, and stay hers as thoughts`() = runTest {
        val rig = MindRig(this, BASE, settings = MindSettings(ownLife = true)).start()
        rig.link.answer = { request ->
            if (request.messages.last().text.contains("he typed: \"hi\"")) "go: dance on the table\nsleep: when the cats come home" else "hush"
        }
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(5_000)
        // Nothing was started and she did not lie down.
        assertTrue(rig.self.acts.isEmpty())
        assertTrue(rig.self.kept.any { it.moment.thoughts.contains("dance on the table") && it.moment.thoughts.contains("when the cats come home") })
        rig.mind.sink.offer(Typed(rig.now(), "?"))
        advanceTimeBy(5_000)
        val told = rig.link.allWorlds()
        assertTrue(
            told,
            told.contains(
                "your go: line (you wrote: dance on the table) started nothing; it stays among your thoughts."
            )
        )
        assertTrue(
            told.contains(
                "your sleep: line (you wrote: when the cats come home) named no time the phone could read: you are still awake."
            )
        )

        // Lines the app can read are carried out, and nothing is told of them.
        rig.mind.stop()
        val fine = MindRig(this, BASE - HOUR, settings = MindSettings(ownLife = true)).start()
        fine.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"hi\"")) "go: news japan\nsleep: 7h" else "hush" }
        fine.mind.sink.offer(Typed(fine.now(), "hi"))
        advanceTimeBy(5_000)
        assertTrue(fine.self.acts.any { it is MindAct.Go })
        assertTrue(fine.self.acts.any { it is MindAct.Sleep })
        fine.mind.sink.offer(Typed(fine.now(), "?"))
        advanceTimeBy(5_000)
        assertFalse(fine.link.allWorlds().contains("named nothing the app can start"))
        assertFalse(fine.link.allWorlds().contains("named no time the app can read"))
    }

    @Test
    fun `a gap she asks for outside what a gap can be is moved, and she is told only when her next beat of her own comes`() = runTest {
        val rig = MindRig(this, BASE).start()
        val answers = ArrayDeque(listOf("next: 3h", "next: 20m", "next: when he writes"))
        rig.link.answer = { request -> if (request.messages.last().text.contains("he typed")) answers.removeFirstOrNull() ?: "hush" else "hush" }
        rig.mind.sink.offer(Typed(rig.now(), "one"))
        advanceTimeBy(4_000)
        assertEquals(Tempo.MAX_GAP_MILLIS, rig.self.standing.chosenGapMillis)
        rig.mind.sink.offer(Typed(rig.now(), "two"))
        advanceTimeBy(4_000)
        assertTrue(rig.link.worlds().last(), rig.link.worlds().last().contains("your next beat of your own time comes in 60 min."))
        // Nothing names her line as changed, says how her mind works, or where to go instead.
        for (never in listOf("you asked for", "your gap is", "at least once an hour", "is how you are left alone")) assertFalse(never, rig.link.allWorlds().contains(never))
        // A gap inside the bounds is hers as she named it, and nothing is told of it.
        assertEquals(20 * MINUTE, rig.self.standing.chosenGapMillis)
        rig.mind.sink.offer(Typed(rig.now(), "three"))
        advanceTimeBy(4_000)
        rig.mind.sink.offer(Typed(rig.now(), "four"))
        advanceTimeBy(4_000)
        assertEquals(1, Regex("your next beat of your own time comes in").findAll(rig.link.allWorlds()).count())

        // Shorter than a gap can be.
        rig.mind.stop()
        val short = MindRig(this, BASE - HOUR).start()
        short.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"one\"")) "next: 0m" else "hush" }
        short.mind.sink.offer(Typed(short.now(), "one"))
        advanceTimeBy(4_000)
        short.mind.sink.offer(Typed(short.now(), "two"))
        advanceTimeBy(4_000)
        assertEquals(Tempo.MIN_GAP_MILLIS, short.self.standing.chosenGapMillis)
        assertTrue(short.link.allWorlds(), short.link.allWorlds().contains("your next beat of your own time comes in 1 min."))
        assertFalse(short.link.allWorlds().contains("the shortest there is"))
    }

    @Test
    fun `when the app stops her voice she is told where it stopped and why`() = runTest {
        val long = "so I went down to the station and waited there for a very long time"
        val rig = MindRig(this, BASE).start()
        // The door the rest of the app reaches her mind through.
        val presence = MindPresence { rig.now() }.also { it.attach(rig.mind) }
        rig.link.answer = { request -> if (request.messages.last().text.contains("he typed: \"tell me\"")) "say: $long" else "hush" }
        rig.mind.sink.offer(Typed(rig.now(), "tell me"))
        advanceTimeBy(2_500)
        assertTrue(rig.voice.speaking.value)
        // His Stop: the loop says why before it stops what is being said.
        assertTrue(presence.voiceStops(VoiceStop.HIS_STOP))
        rig.voice.stopNow()
        advanceTimeBy(10_000)
        val told = rig.link.allWorlds()
        assertTrue(told, Regex("""you said: "so I went[^"]*—" \(your voice stopped after "[a-z]+": he stopped what was going on\)""").containsMatchIn(told))
        rig.mind.stop()

        // Stopped with nothing said of why (her voice itself broke off): where it stopped, and no reason made up.
        val bare = MindRig(this, BASE - HOUR).start()
        bare.link.answer = rig.link.answer
        bare.mind.sink.offer(Typed(bare.now(), "tell me"))
        advanceTimeBy(2_500)
        bare.voice.stopNow()
        advanceTimeBy(10_000)
        assertTrue(bare.link.allWorlds(), Regex("""\(your voice stopped after "[a-z]+"\)""").containsMatchIn(bare.link.allWorlds()))
        bare.mind.stop()

        // A reason from long before does not stick to a later line.
        val stale = MindRig(this, BASE - 2 * HOUR).start()
        stale.link.answer = rig.link.answer
        stale.mind.voiceStops(VoiceStop.WAKE_PHRASE, stale.now())
        advanceTimeBy(10_000)
        stale.mind.sink.offer(Typed(stale.now(), "tell me"))
        advanceTimeBy(2_500)
        stale.voice.stopNow()
        advanceTimeBy(10_000)
        assertFalse(stale.link.allWorlds().contains(VoiceStop.WAKE_PHRASE.words))
        stale.mind.stop()

        // Her own stop while he talks over her (her standing choice is hold, so no reflex fades her): told as hers, not as his doing.
        val self = RigSelf().apply { standing = Standing(talkedOver = TalkedOverChoice.HOLD) }
        val own = MindRig(this, BASE - 3 * HOUR, self = self).start()
        own.link.answer = { request ->
            when {
                request.messages.last().text.contains("he typed: \"tell me\"") -> "say: $long"
                own.his.value -> "stop"
                else -> "hush"
            }
        }
        own.mind.sink.offer(Typed(own.now(), "tell me"))
        own.run {
            delay(2_500)
            own.his.value = true
            delay(3_000)
            own.his.value = false
        }
        advanceTimeBy(15_000)
        assertEquals(1, own.voice.trailOffs)
        val hers = own.link.allWorlds()
        assertTrue(hers, Regex("""\(your voice trailed off after "[a-z]+": your own stop, yield or change\)""").containsMatchIn(hers))
        assertFalse(hers.contains("he talked over you)"))
    }

    @Test
    fun `a ready line is handed to her voice the moment she writes it, and said under the same id at his pause`() = runTest {
        val rig = MindRig(this, BASE).start()
        // She writes it in her first listening beat and stands by it after.
        var wrote = false
        rig.link.answer = { request ->
            if (request.maxTokens == BeatPrompt.LISTENING_TOKENS && !wrote) {
                wrote = true
                "ready: sounds good to me"
            } else {
                "hush"
            }
        }
        rig.run { rig.talk(4) }
        advanceTimeBy(3_900)
        // He is still talking: her voice has the line already, and has said nothing.
        assertTrue(rig.his.value)
        val made = rig.voice.prepared.single()
        assertEquals("sounds good to me", made.second)
        assertTrue(made.third < BASE + 3_900)
        assertTrue(rig.voice.spoken.isEmpty())
        advanceTimeBy(5_000)
        assertEquals(listOf("sounds good to me"), rig.voice.spoken)
        // Said under the id it was made ahead under, so her voice starts on the clause it has ready.
        assertEquals(made.first, rig.voice.spokenIds.single())
        assertEquals(1, rig.voice.prepared.size)
        assertTrue(rig.voice.spokenAt.single() >= BASE + 4_000 + HerMind.READY_SILENCE_MILLIS)
    }

    @Test
    fun `while she attends to her reading the phone's events wait for her next beat, and bring one forward again once she attends elsewhere`() = runTest {
        val self = RigSelf().apply { standing = Standing(chosenGapMillis = 30 * MINUTE) }
        val rig = MindRig(this, BASE, body = BodyFacts(), self = self).start()
        val answers = ArrayDeque(listOf("attend: my reading", "attend: nothing"))
        rig.link.answer = { answers.removeFirstOrNull() ?: "hush" }
        advanceTimeBy(30 * MINUTE + 5_000)
        assertEquals(1, rig.link.requests.size)
        // Reading: the charger going in starts no beat early.
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.CHARGER_IN))
        advanceTimeBy(10 * MINUTE)
        assertEquals(1, rig.link.requests.size)
        // It waits for her next beat, which comes at her own gap and carries it.
        advanceTimeBy(20 * MINUTE)
        assertEquals(2, rig.link.requests.size)
        assertTrue(rig.link.worlds()[1], rig.link.worlds()[1].contains("the phone: charger in"))
        // In that beat she attends to nothing: the next event brings a beat forward again.
        rig.mind.sink.offer(PhoneEvent(rig.now(), PhoneKinds.CHARGER_OUT))
        advanceTimeBy(5_000)
        assertEquals(3, rig.link.requests.size)
        assertTrue(rig.link.worlds()[2].contains("the phone: charger out"))
    }
}
