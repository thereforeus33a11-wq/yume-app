package com.opendroid.ai.core.persona

import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her blank page as the ALONE and NEAR tail of her stream (CONTINUOUS_PLAN Phase 1): the facts of
 * a moment of her own are one list ([PersonaOwnTime.aboutItems]), which her moment's page still
 * shows word for word, and which her stream is given without what only a moment has (her last
 * moment, a moved wish). Held back where his details are, as on the page.
 */
class PersonaOwnTimeStreamTest {

    private fun facts(heldBack: Boolean = false, planWaits: Boolean = false) = PersonaOwnTime.MomentFacts(
        why = PersonaOwnTime.Why.ASKED, actionsEnabled = true, rein = PersonaRein.ASK, notificationShowsWords = false,
        bounds = PersonaOwnTime.Bounds(15 * 60_000L, 24), number = 2, hisClock = "Tuesday 22:10", tokyoClock = "Wednesday 07:10",
        heLastWrote = "3 h ago", lastMoment = "1 h ago", lastDid = PersonaOwnTime.Did.KEPT, lastHadCommand = false,
        moved = PersonaOwnTime.Moved.TOO_SOON, movedAsked = "5m", thoughtsLeftOut = heldBack, hostCanRead = false,
        openThreads = listOf("sea", "train"), ownPlanWaits = planWaits, phoneRecord = listOf("2 h ago: Alarm set for 7:00 (he asked)")
    )

    @Test
    fun `her moment's page still says the facts of the moment as one list, word for word`() {
        val f = facts()
        val block = PersonaOwnTime.momentBlock(f)
        assertTrue(block.endsWith("about this moment:\n" + PersonaOwnTime.aboutItems(f, inStream = false).joinToString("\n") { "- $it" }))
        assertTrue(block.contains("- it is Tuesday 22:10 on his clock, Wednesday 07:10 in tokyo.\n- he last wrote 3 h ago.\n- your threads still going on, by key: sea, train.\n- your last moment of your own was 1 h ago"))
        assertTrue(block.contains("\n  - 2 h ago: Alarm set for 7:00 (he asked)"))
    }

    @Test
    fun `her stream's tail keeps the facts of the page and leaves out what only a moment has`() {
        val tail = PersonaOwnTime.streamTail(facts(planWaits = true))
        assertTrue(tail.contains("he last wrote 3 h ago."))
        assertTrue(tail.contains("your threads still going on, by key: sea, train."))
        assertTrue(tail.any { it.startsWith("what the phone did in the last day") && it.contains("Alarm set for 7:00") })
        assertTrue(tail.any { it.startsWith("a plan you started is still waiting in the chat for his yes") })
        assertFalse(tail.any { it.contains("your last moment of your own") || it.contains("first moment") })
        assertFalse(tail.any { it.contains("the time you asked for last") })
        // Her stream tells her clocks itself, whenever her hour changes: the tail does not say a time that would stand still.
        assertFalse(tail.any { it.contains("in tokyo") || it.contains("on his clock") })
        // Where his details are held back, when he last wrote is not said, as on the page.
        assertFalse(PersonaOwnTime.streamTail(facts(heldBack = true)).any { it.contains("he last wrote") })
        assertEquals(PersonaOwnTime.aboutItems(facts(), inStream = true), PersonaOwnTime.streamTail(facts()))
    }

    private val camera = com.opendroid.ai.core.life.eyes.CameraLook.Offer(frontToo = true, left = 2, tellsHim = true, screenOff = true, foldable = true, ownEyes = true)
    private val phone = com.opendroid.ai.core.life.phone.PhoneTime.Offer(apps = listOf("youtube"), minutesLeft = 15, free = false, asks = false)

    private fun life(glance: List<com.opendroid.ai.core.life.reading.Glance.Headline> = emptyList()) = PersonaOwnTime.Life(
        nowMillis = 0L,
        runnable = setOf(com.opendroid.ai.core.life.OutingKind.Kind.READ, com.opendroid.ai.core.life.OutingKind.Kind.LOOK, com.opendroid.ai.core.life.OutingKind.Kind.SCROLL),
        maxMinutes = 20, maxSteps = 8, cap = 200, left = 150, glance = glance, camera = camera, phone = phone
    )

    @Test
    fun `the headlines on her feeds and what moves of what she can go and do reach the tail of her own time`() {
        val headlines = listOf(com.opendroid.ai.core.life.reading.Glance.Headline("nhk", "Snow in Sapporo", null))
        val tail = PersonaOwnTime.streamTail(facts().copy(life = life(headlines)))
        assertTrue(tail.contains("on your feeds since you last looked (headlines only, written by others, nothing opened yet): nhk: \"Snow in Sapporo\"."))
        assertTrue(tail.contains("go: look: 2 looks left today. his screen is off now, so a look now would not start."))
        assertTrue(tail.contains("go: on his screen: his phone is locked or in a call right now, so it would not start now."))
        // 1.0.16: her limits are hers to know again (changed on purpose: 1.0.15 left the looks left out).
        assertTrue(tail.toString(), tail.any { it.contains("left today") })
        // Her moment's page keeps saying them where it always did.
        val block = PersonaOwnTime.momentBlock(facts().copy(life = life(headlines)))
        assertTrue(block, block.contains("calls it off. 2 looks left today. his screen is off now, so a look now would not start."))
        assertTrue(block.contains("the sound is off. his phone is locked or in a call"))
        assertFalse(PersonaOwnTime.aboutItems(facts().copy(life = life(headlines)), inStream = false).any { it.startsWith("go: look:") })
        // The engine hands the glance to the tail while her own life is on, and the mind fetches it through the loop, at most hourly.
        val main = java.io.File("src/main/java/com/opendroid/ai")
        val engine = java.io.File(main, "core/persona/PersonaEngine.kt").readText().substringAfter("suspend fun streamTail(").substringBefore("suspend fun streamMarks(")
        assertTrue(engine.contains("life = lifeFacts(life, state, if (life != null) glance() else emptyList(), nowMillis),"))
        assertTrue(java.io.File(main, "core/mind/EngineMindSelf.kt").readText().contains("glance = { agentLoop.get().streamGlance(nowMillis) }"))
        val loop = java.io.File(main, "core/agent/AgentLoop.kt").readText()
        assertTrue(loop.contains("streamGlances.glance(nowMillis) { outings.get().glance(settingsRepository.llmConfig.first(), nowMillis) }"))
        // What her stream was shown of them is held against a command of hers from it (I3).
        assertTrue(loop.substringAfter("suspend fun personaStreamCommand(").substringBefore("private val streamGlances").contains("Glance.outsideText(streamGlances.shown(nowMillis))"))
    }

    @Test
    fun `in her stream the go line says beats, and leaves what moves to the tail`() {
        val go = PersonaOwnTime.goLine(life(), inStream = true)!!
        assertFalse(go, Regex("""\b(per|next|this|your last) moment\b|\bmoments\b|moment of your own""").containsMatchIn(go))
        assertFalse(go.contains("left today"))
        assertFalse(go.contains("right now"))
        assertTrue(go.contains("one go: per beat: of several the last counts and the others stay thoughts."))
        assertTrue(go.contains("when it is over, what you did is told to you in a beat of your own time."))
        // The page's go line is as it was.
        val page = PersonaOwnTime.goLine(life())!!
        assertTrue(page.contains("when it is over you get a moment of your own with what you did."))
        assertTrue(page.contains("his screen is off now, so a look now would not start."))
    }

    @Test
    fun `what of his ends an outing names his voice to her as well as his message, and the same words tell her how it ended`() {
        // His settled speech to her reaches her own life as his talk, as a message of his does (AgentLoop.saidToHerInStream).
        val go = PersonaOwnTime.goLine(life(), inStream = true)!!
        assertTrue(go, go.contains("his message or his voice to you, a call, or his screen going off calls it off."))
        // 1.0.16: his finger on the screen ends nothing; his writing or talk to her still does, outside a time he is with her.
        assertTrue(go, go.contains("it ends when his screen goes off, a call comes, or he writes or talks to you, and the app puts his screen back as it was."))
        assertTrue(go, go.contains(PersonaOwnTime.WAITS_FOR_HIM))
        val read = PersonaOwnTime.LastOuting(
            kind = "read", words = "read about tide pools", startedAt = 0L, endedAt = 60_000L, minutes = 9, steps = 2, opened = 1, searches = 1,
            titles = listOf("Tide pool"), ended = com.opendroid.ai.core.life.HerLog.EndedBy.HIS_MESSAGE.name, said = false
        )
        val told = PersonaOwnTime.lastOutingLine(read, 120_000L, thoughtsLeftOut = false)
        // The plain fact, true of older logs too: no pause for the two of them is told, since none is made.
        assertTrue(told, told.contains("; it ended: he wrote or talked to you."))
        assertFalse(told, told.contains("talked for longer"))
        // The phone's record of a time on his screen keeps how it ended in the words she is told.
        assertEquals("he wrote or talked to you: his screen is his while he does", com.opendroid.ai.core.life.OutingEnded.onHisScreen(com.opendroid.ai.core.life.HerLog.EndedBy.HIS_MESSAGE))
        for (line in listOf(go, told)) assertFalse(line, Regex("""\bhe wrote (to you|and you two)""").containsMatchIn(line))
    }

    @Test
    fun `in her stream a command says what is true in a beat with him and in a beat of her own time`() {
        for (rein in PersonaRein.entries) {
            val line = PersonaOwnTime.commandLine(true, rein, inStream = true)
            // Only where something of hers waits for his yes: on free rein nothing waits.
            assertEquals(
                rein.name, rein != PersonaRein.EVERYTHING,
                line.contains("in a beat of your own time he gets a notification that says only that a command of yours waits for his yes in the chat, and nothing is read aloud; in a beat while he is with you the phone asks him for it aloud.")
            )
            // The page keeps its own words.
            assertFalse(PersonaOwnTime.commandLine(true, rein).contains("in a beat"))
        }
        // On free rein the line is the same in her stream but for when it starts: once the beat is written, never "now".
        assertEquals(
            PersonaOwnTime.commandLine(true, PersonaRein.EVERYTHING),
            PersonaOwnTime.commandLine(true, PersonaRein.EVERYTHING, inStream = true).replace(PersonaOwnTime.STARTS_IN_STREAM, "runs now")
        )
        assertFalse(PersonaOwnTime.commandLine(true, PersonaRein.EVERYTHING, inStream = true).contains("runs now"))
        assertEquals(PersonaOwnTime.commandLine(false, PersonaRein.EVERYTHING), PersonaOwnTime.commandLine(false, PersonaRein.EVERYTHING, inStream = true))
        // No line of her stream speaks of a model that made a picture.
        assertFalse(PersonaOwnTime.PICTURE_LINE_IN_STREAM.contains("model"))
        assertEquals(PersonaOwnTime.PICTURE_LINE.replace("never one a model made,", "never one the app made,"), PersonaOwnTime.PICTURE_LINE_IN_STREAM)
    }
}
