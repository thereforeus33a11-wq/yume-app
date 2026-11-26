package com.opendroid.ai.core.mind

import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.eyes.CameraLook
import com.opendroid.ai.core.life.eyes.Describe
import com.opendroid.ai.core.life.eyes.EyesImage
import com.opendroid.ai.core.life.eyes.FoldState
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.core.life.eyes.HerSight
import com.opendroid.ai.core.life.eyes.HisLook
import com.opendroid.ai.core.life.eyes.HisLooks
import com.opendroid.ai.core.life.eyes.Shot
import com.opendroid.ai.core.life.eyes.Shutter
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.mind.MindRig.Companion.BASE
import com.opendroid.ai.core.mind.MindRig.Companion.HOUR
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.CameraWhich
import com.opendroid.ai.data.models.ChatMessage
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * A look at his asking in her stream (HER_PRINCIPLES gate 4): he asks her to look, she writes
 * `>> look` in a beat, and she sees with her own eyes in her next beat. The look is the app's one
 * look path as it is ([HisLooks] with [HerSight] behind it), and her mind on the bench, so that
 * what is asserted is what a request of hers really carries: no picture reaches her model before
 * her ages check has passed it, and a picture rides on one beat and is gone.
 */
class HerMindLookTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val ledger by lazy { OwnLedger({ File(folder.root, "own_ledger.json") }, { BASE }) }

    /** Her brain sees, her eyes and the camera are on, front and back. */
    private val settings = AtomicReference(
        HerBrain.move(
            BuildDefaults.fresh().copy(
                apiKeys = mapOf(BuildDefaults.PROVIDER to "not-a-real-key"),
                personaOwnLife = true,
                personaCheckInsEnabled = true,
                personaCameraLooks = true,
                personaCameraWhich = CameraWhich.FRONT_AND_BACK,
                personaEyes = true,
                personaEyesConsentAt = 1L,
                personaEyesConsentBrain = true
            )
        )
    )

    /** What her ages check says of the picture: her own model's first pass, asked with the picture and nothing else. */
    private var ages: () -> String = { "ages: adult" }
    private val checks = CopyOnWriteArrayList<LLMRequest>()
    private val shots = CopyOnWriteArrayList<ByteArray>()
    private val phone = CameraLook.Phone(screenOn = true, unlocked = true, inCall = false, cameraInUse = false, batteryPercent = 80, thermalStatus = 0)

    private fun sight(): HerSight = HerSight(
        eyes = HerEyes(
            base = OkHttpClient(),
            settings = { settings.get() },
            save = { update -> settings.set(update(settings.get())) },
            ledger = ledger,
            clock = { BASE },
            // The describer is never asked here: an address nothing answers at.
            chatUrl = "http://127.0.0.1:9/none",
            listUrl = "http://127.0.0.1:9/none",
            prepare = { bytes -> EyesImage.Prepared.Jpeg(bytes.copyOf(), 640, 480) }
        ),
        settings = { settings.get() },
        complete = { _, request ->
            checks += request
            LLMResponse(ages(), 903, "m", "p", 1L)
        },
        ledger = ledger,
        clock = { BASE },
        prepare = { bytes -> EyesImage.Prepared.Jpeg(bytes.copyOf(), 640, 480) }
    )

    /** The app's look path, with a camera that hands back one bright picture. */
    private fun looks(): HisLooks {
        val sight = sight()
        return HisLooks(
            sight = { jpeg -> sight.see(jpeg, Describe.Source.CAMERA, forHim = true) },
            eyesShut = { null },
            shutter = object : Shutter {
                override suspend fun take(lens: FoldState.Lens, keepGoing: () -> Boolean): Shot {
                    val bytes = ByteArray(48) { (it + 1).toByte() }
                    shots += bytes
                    return Shot.Taken(bytes, CameraLook.Light(mean = 120, spread = 40))
                }
            },
            phoneNow = { phone },
            posture = { FoldState.Posture.OPEN },
            near = { false },
            ready = { true },
            armed = { true },
            settings = { settings.get() },
            clock = { BASE }
        )
    }

    private val picture: String = Base64.getEncoder().encodeToString(ByteArray(48) { (it + 1).toByte() })

    /** Her mind on the bench, with the look taken as the app takes it: [HisLooks.look], then [HisLook.forStream]. */
    private fun rig(scope: TestScope, base: Long, body: BodyFacts = BodyFacts(screenOnUnlocked = true, chatInFront = true), mind: MindSettings = MindSettings(ownLife = true)): MindRig {
        val rig = MindRig(scope, base, body = body, settings = mind)
        val looks = looks()
        // The camera and her ages check use real threads: the bench waits for them here.
        rig.self.looker = { at, _ -> runBlocking { HisLook.forStream(looks.look(at), takes = 4).let { Looked(it.lines, it.pictures) } } }
        rig.link.answer = { request ->
            val world = request.messages.last().text
            when {
                world.contains("he typed: \"look at me\"") -> "say: one sec\n>> look"
                world.contains("you looked through the") -> "say: nice shirt"
                else -> "hush"
            }
        }
        return rig.start()
    }

    private fun pictures(message: ChatMessage): List<String> = listOfNotNull(message.imageBase64) + message.moreImagesBase64

    private fun carried(rig: MindRig): List<String> = rig.link.requests.flatMap { request -> request.messages.flatMap(::pictures) }

    @Test
    fun `a picture he sends rides on her next beat with his words, once, and is gone after it`() = runTest {
        val rig = MindRig(this, BASE).start()
        rig.link.answer = { "hush" }
        advanceTimeBy(3_000)
        val before = rig.link.requests.size
        val at = rig.now()
        assertTrue(rig.mind.show(listOf(com.opendroid.ai.core.agent.StreamDoor.PICTURE_SHOWN), listOf("PIC"), "rate it", at))
        advanceTimeBy(2_000)
        // The beat comes at once, with the picture on its newest world, his words and what it is beside them.
        val beat = rig.link.requests[before]
        assertTrue(rig.link.startedAt[before] - at < 2_000)
        assertEquals("PIC", beat.messages.last().imageBase64)
        assertTrue(beat.messages.last().text, beat.messages.last().text.contains(com.opendroid.ai.core.agent.StreamDoor.PICTURE_SHOWN))
        assertTrue(beat.messages.last().text, beat.messages.last().text.contains("rate it"))
        // It rides on that beat and on no other.
        rig.says("well?")
        advanceTimeBy(6_000)
        assertEquals(listOf("PIC"), carried(rig))
        assertTrue(rig.link.requests.last().messages.all { pictures(it).isEmpty() })
        // A beat that gets no answer takes it with it, and she is told she did not see it.
        rig.link.failWhen = { request -> request.messages.last().imageBase64 == "PIC2" }
        rig.mind.show(listOf(com.opendroid.ai.core.agent.StreamDoor.PICTURE_SHOWN), listOf("PIC2"), null, rig.now())
        advanceTimeBy(60_000)
        assertTrue(rig.link.allWorlds().contains(HerMind.SHOWN_LOST))
        assertEquals(listOf("PIC", "PIC2"), carried(rig))
    }

    @Test
    fun `he asks her to look, she writes the look in a beat, and she sees with her own eyes in her next beat, once`() = runTest {
        val rig = rig(this, BASE)
        rig.mind.sink.offer(Typed(rig.now(), "look at me"))
        advanceTimeBy(6_000)
        // One picture was taken, her ages check ran on it first with nothing but the picture, and the camera's own copy is zeroed.
        assertEquals(1, shots.size)
        assertTrue(shots.single().all { it == 0.toByte() })
        assertEquals(Describe.AGES_ONLY, checks.single().systemPrompt)
        assertEquals(picture, checks.single().messages.single().imageBase64)
        // Her next beat came at once, with the picture on its newest world and what it is beside it.
        val at = rig.link.requests.indexOfFirst { it.messages.last().text.contains("you looked through the") }
        assertEquals(1, at)
        val beat = rig.link.requests[at]
        assertEquals(picture, beat.messages.last().imageBase64)
        assertTrue(beat.messages.last().moreImagesBase64.isEmpty())
        assertTrue(
            beat.messages.last().text,
            beat.messages.last().text.contains(
                "you looked through the front camera, which faces him, at his asking. the picture is in front of you in this beat, as the camera took it: " +
                    "you see it yourself. if you say anything of it, say only what is really in it. it is not kept: after this beat it is gone."
            )
        )
        assertTrue(rig.link.startedAt[at] - rig.link.startedAt[0] < 2_000)
        // A beat with room to speak: she answers what she sees.
        assertEquals(BeatPrompt.SPEAKING_TOKENS, beat.maxTokens)
        assertTrue(rig.voice.spoken.contains("nice shirt"))
        // Only that one beat carried it: her window keeps the words about the look, and no picture.
        rig.mind.sink.offer(Typed(rig.now(), "well?"))
        advanceTimeBy(4_000)
        assertEquals(listOf(picture), carried(rig))
        assertTrue(rig.link.requests.last().messages.dropLast(1).any { it.text.contains("you looked through the front camera") })
        assertTrue(rig.link.requests.last().messages.all { pictures(it).isEmpty() })
        // The look is no command for the phone's planner.
        assertTrue(rig.self.acts.none { it is MindAct.Command })
    }

    @Test
    fun `a picture her ages check did not pass never reaches a request of hers - a kid as kid only, a check that cannot tell, a check that fails`() = runTest {
        // A child in the picture.
        ages = { "ages: child" }
        val kid = rig(this, BASE)
        kid.mind.sink.offer(Typed(kid.now(), "look at me"))
        advanceTimeBy(6_000)
        assertEquals(1, shots.size)
        assertEquals(1, checks.size)
        assertTrue(carried(kid).isEmpty())
        val told = kid.link.allWorlds()
        assertTrue(told, told.contains("you looked through the front camera, which faces him, at his asking. kid: the app marks what the camera saw kid (the age check saw a child), so it does not show it to you or say what is in it."))
        // She is told in her next beat all the same: it comes at once, with no picture on it.
        assertTrue(kid.link.requests[1].messages.last().text.contains("kid: the app marks what the camera saw kid"))
        kid.mind.stop()

        // A teen.
        ages = { "ages: teen" }
        val teen = rig(this, BASE - HOUR)
        teen.mind.sink.offer(Typed(teen.now(), "look at me"))
        advanceTimeBy(6_000)
        assertTrue(carried(teen).isEmpty())
        assertTrue(teen.link.allWorlds().contains("kid: the app marks what the camera saw kid (the age check saw a teen)"))
        teen.mind.stop()

        // The check says "adult" and its other words name a kid: it is taken at those words.
        ages = { "a teenage girl in a school uniform\nages: adult" }
        val words = rig(this, BASE - 2 * HOUR)
        words.mind.sink.offer(Typed(words.now(), "look at me"))
        advanceTimeBy(6_000)
        assertTrue(carried(words).isEmpty())
        assertTrue(words.link.allWorlds().contains("kid: the app marks what the camera saw kid"))
        words.mind.stop()

        // The check does not say.
        ages = { "a room" }
        val unsure = rig(this, BASE - 3 * HOUR)
        unsure.mind.sink.offer(Typed(unsure.now(), "look at me"))
        advanceTimeBy(6_000)
        assertTrue(carried(unsure).isEmpty())
        assertTrue(unsure.link.allWorlds(), unsure.link.allWorlds().contains("the age check could not tell whether anyone in it is a child or a teen, so the app does not show it to you."))
        unsure.mind.stop()

        // The check itself fails.
        ages = { throw IOException("no network") }
        val failed = rig(this, BASE - 4 * HOUR)
        failed.mind.sink.offer(Typed(failed.now(), "look at me"))
        advanceTimeBy(6_000)
        assertTrue(carried(failed).isEmpty())
        assertTrue(failed.link.allWorlds(), failed.link.allWorlds().contains("at his asking. the picture did not reach you: "))
        // Five looks, five pictures taken, five checks, and not one picture in any request.
        assertEquals(5, shots.size)
        assertTrue(shots.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test
    fun `a look is at his asking only - not on her own, not for a voice the phone is not sure of, and once for each time he asks`() = runTest {
        // Alone, with nothing said to her: no picture is taken, she is told, and the chat keeps why.
        val alone = rig(this, BASE, body = BodyFacts())
        var asked = false
        alone.link.answer = {
            if (!asked) {
                asked = true
                ">> look"
            } else {
                "hush"
            }
        }
        advanceTimeBy(Tempo.ALONE_COLD_DEFAULT_MILLIS * 2 + 5_000)
        assertTrue(shots.isEmpty())
        val notAsked = "a look with >> look is at his asking, and he had not spoken or written to you in the 20 s before that beat; on your own it is go: look"
        assertTrue(alone.link.allWorlds(), alone.link.allWorlds().contains("you asked to look, but no picture was taken: $notAsked."))
        assertEquals(listOf("look" to notAsked), alone.self.looksNotTaken)
        assertTrue(alone.self.acts.none { it is MindAct.Command })
        alone.mind.stop()

        // A voice the phone could not be sure is his asks: no look goes on it.
        val unsure = rig(this, BASE - HOUR)
        unsure.link.answer = { request -> if (request.messages.last().text.contains("\"look at me\"")) ">> look" else "hush" }
        val at = unsure.now()
        unsure.mind.sink.offer(HeardChunk(at, at, "look at me", settled = true, overHerVoice = false, sinceMillis = at, unsure = HeardChunk.Unsure.NOT_ENROLLED))
        advanceTimeBy(6_000)
        assertTrue(shots.isEmpty())
        assertTrue(unsure.link.allWorlds().contains("you asked to look, but no picture was taken: ${HisLook.NOT_HIS_ASKING}."))
        unsure.mind.stop()

        // He asks once and she writes the look twice: the second has no asking of its own.
        val twice = rig(this, BASE - 2 * HOUR)
        twice.link.answer = { request ->
            val world = request.messages.last().text
            if (world.contains("he typed: \"look at me\"") || world.contains("you looked through the")) ">> look" else "hush"
        }
        twice.mind.sink.offer(Typed(twice.now(), "look at me"))
        advanceTimeBy(60_000)
        assertEquals(1, shots.size)
        assertTrue(twice.link.allWorlds(), twice.link.allWorlds().contains("you asked to look, but no picture was taken: one look goes with each time he asks, and this one had its look."))
        // He asks again: she looks again.
        twice.mind.sink.offer(Typed(twice.now(), "look at me"))
        advanceTimeBy(6_000)
        assertEquals(2, shots.size)
        // The 20 s she is told are the 20 s that hold.
        assertEquals(HisLook.ASKED_WITHIN_SECONDS * 1_000L, HerMind.REPLY_WINDOW_MILLIS)
    }

    @Test
    fun `where she may not use the phone a look is a command like any other, and a search that starts with look is never a look`() = runTest {
        val off = rig(this, BASE, mind = MindSettings(ownLife = true, actions = false))
        off.mind.sink.offer(Typed(off.now(), "look at me"))
        advanceTimeBy(6_000)
        assertTrue(shots.isEmpty())
        assertEquals(listOf("look"), off.self.acts.filterIsInstance<MindAct.Command>().map { it.command })
        off.mind.stop()

        val search = rig(this, BASE - HOUR)
        search.link.answer = { request -> if (request.messages.last().text.contains("he typed")) ">> look up the weather in tokyo" else "hush" }
        search.mind.sink.offer(Typed(search.now(), "is it raining there"))
        advanceTimeBy(6_000)
        assertTrue(shots.isEmpty())
        assertEquals(listOf("look up the weather in tokyo"), search.self.acts.filterIsInstance<MindAct.Command>().map { it.command })
    }

    @Test
    fun `when the beat her picture rode on gets no answer the picture is gone, and she is told she did not see it`() = runTest {
        val rig = rig(this, BASE)
        // Her brain does not answer the beat that carries the picture.
        rig.link.failWhen = { request -> request.messages.last().imageBase64 != null }
        rig.mind.sink.offer(Typed(rig.now(), "look at me"))
        advanceTimeBy(60_000)
        assertEquals(1, rig.mind.counts.failed.get())
        // Sent once, never again.
        assertEquals(listOf(picture), carried(rig))
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains(HerMind.LOOK_LOST))
    }

    @Test
    fun `her rules say how to look and you-now says what works, and both follow his settings`() = runTest {
        val looks = looks()
        val facts = looks.streamFacts(settings.get(), makesPictures = false)!!
        val self = RigSelf().apply { look = StreamLook(facts.rule, facts.sight) }
        val rig = MindRig(this, BASE, self = self, settings = MindSettings(ownLife = true)).start()
        rig.mind.sink.offer(Typed(rig.now(), "hi"))
        advanceTimeBy(3_000)
        val start = rig.link.requests[0].systemPrompt
        assertTrue(start, start.contains(facts.rule))
        assertTrue(
            facts.rule,
            facts.rule.startsWith(
                "- looking: when he asks you to look at him or at something, whether you can see him, or what you see, you can look for real through the phone's camera. " +
                    "write it as the last line of a beat: >> look   (the front camera, which faces him)   or   >> look back   (the back camera, away from him). " +
                    "the app takes one picture, only while his screen is on and unlocked, and it is in front of you in your next beat: you see it yourself. " +
                    "until then you have seen nothing, so say nothing yet about what is there. nothing of it is kept. " +
                    "it is at his asking only: he spoke or wrote to you in the 20 s before that beat, and one look goes with each time he asks. " +
                    "it is not taken from your own time or your looks of the day; on your own it is go: look. "
            )
        )
        assertTrue(facts.rule.endsWith("looking is seeing what is really there now; it is not a picture of yourself."))
        assertTrue(start.contains("- sight: you see when you look: >> look when he asks you to, go: look on your own\n"))
        // His screen going off is for the moment: it is said when she looks, not as a standing fact.
        val dark = HisLooks(
            sight = { HerEyes.Seen.NotSeen(HerEyes.Why.EMPTY) }, eyesShut = { null },
            shutter = object : Shutter {
                override suspend fun take(lens: FoldState.Lens, keepGoing: () -> Boolean): Shot = Shot.Failed(Shot.Fail.entries.first())
            },
            phoneNow = { phone.copy(screenOn = false, unlocked = false) }, posture = { FoldState.Posture.OPEN }, near = { false },
            ready = { true }, armed = { true }, settings = { settings.get() }, clock = { BASE }
        )
        assertEquals(facts.sight, dark.streamFacts(settings.get(), makesPictures = false)!!.sight)
        assertEquals(HisLooks.Outcome.NotTaken(HisLook.Why.SCREEN_OFF), dark.look(OutingKind.LookAt.FRONT))
        // He switches camera looks off: her rules no longer offer a look of her own, so the start of her stream is made
        // again with what is true now, and she is told.
        val off = looks.streamFacts(settings.get().copy(personaCameraLooks = false), makesPictures = false)!!
        assertEquals("a look does not work now, because ${HisLook.Why.CAMERA_OFF.words}", off.sight)
        assertFalse(off.rule.contains("on your own it is go: look"))
        self.look = StreamLook(off.rule, off.sight)
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS)
        rig.mind.sink.offer(Typed(rig.now(), "and now"))
        advanceTimeBy(3_000)
        assertTrue(rig.link.allWorlds(), rig.link.allWorlds().contains("what you can do changed: his settings, or what the phone lets the app do: your notes, your pages, your feel lines and your thoughts in front of you are as they stand now."))
        assertTrue(rig.link.requests.last().systemPrompt.contains(off.rule))
        assertTrue(rig.link.requests.last().systemPrompt.contains("- sight: a look does not work now, because ${HisLook.Why.CAMERA_OFF.words}\n"))
        assertEquals(2, self.prompts)
        // Camera looks back on and her eyes off: her rules read the same, and what holds a look now is told as a change of "you, now".
        val blindfold = looks.streamFacts(settings.get().copy(personaEyes = false), makesPictures = false)!!
        assertEquals(off.rule, blindfold.rule)
        self.look = StreamLook(blindfold.rule, blindfold.sight)
        advanceTimeBy(HerMind.BODY_EVERY_MILLIS)
        rig.mind.sink.offer(Typed(rig.now(), "and now?"))
        advanceTimeBy(3_000)
        val world = rig.link.worlds().last { it.contains("you, now: sight") }
        assertTrue(
            world,
            world.contains(
                "you, now: sight: a look does not work now, because ${HisLook.Why.EYES_OFF.words}, was a look does not work now, because ${HisLook.Why.CAMERA_OFF.words}"
            )
        )
        assertEquals(2, self.prompts)
        // Where she may not use the phone at all, nothing is said about looking.
        assertNull(looks.streamFacts(settings.get().copy(personaActionsEnabled = false), makesPictures = false))
        // A brain that cannot see gets a describer's words, and is told so.
        val blind = HisLook.streamRule(ownEyes = false, tellsHim = true, frontToo = false, makesPictures = true, ownLooks = false)
        assertTrue(blind.contains(">> look back   (the back camera, away from him; his settings keep the front one off)"))
        assertTrue(blind.contains("it is in front of you in your next beat: a describer that is not you looks at it, and you get its words."))
        assertTrue(blind.contains("android shows its camera light, and the app tells him each time."))
        assertTrue(blind.endsWith("looking is not a picture of yourself: >> make a picture of me makes a new picture of you from one you have, and shows nothing of what is really there."))
    }

    @Test
    fun `what a look comes to for her stream - only pictures that came back as shown, and no more than her brain takes`() {
        val front = FoldState.Pick.Use(FoldState.Side.FRONT, FoldState.Lens.FRONT, "front camera")
        val back = FoldState.Pick.Use(FoldState.Side.BACK, FoldState.Lens.BACK, "back camera")
        val kidFlag = com.opendroid.ai.core.life.KidGuard.Flag(com.opendroid.ai.core.life.KidGuard.Group.CHILD, "the age check saw a child")
        val kid = CameraLook.Result.Described("KID_WORDS_SENTINEL", com.opendroid.ai.core.life.KidGuard.Ages.Read(setOf(com.opendroid.ai.core.life.KidGuard.Age.CHILD)), false, kidFlag, com.opendroid.ai.core.life.KidGuard.AGE_CHECK)
        val around = HisLooks.Outcome.Took(
            listOf(
                CameraLook.Frame(back, 1L, taken = true, result = CameraLook.Result.Shown("BACK")),
                CameraLook.Frame(front, 2L, taken = true, result = CameraLook.Result.Shown("FRONT")),
                CameraLook.Frame(front, 3L, taken = true, result = kid),
                CameraLook.Frame(back, 4L, taken = false, result = CameraLook.Result.Dark(near = true))
            )
        )
        val seen = HisLook.forStream(around, takes = 1)
        // One picture is all her brain takes: the second is said not to have reached her; the kid's is never one.
        assertEquals(listOf("BACK"), seen.pictures)
        assertEquals(4, seen.lines.size)
        assertTrue(seen.lines[0].startsWith("you looked through the back camera at his asking. the picture is in front of you in this beat"))
        assertTrue(seen.lines[1], seen.lines[1].startsWith("you looked through the front camera, which faces him, at his asking. the picture did not reach you: "))
        assertTrue(seen.lines[2].contains("kid: the app marks what the camera saw kid (the age check saw a child)"))
        assertTrue(seen.lines[3].endsWith("it was " + CameraLook.DARK_WORDS))
        assertFalse(seen.lines.joinToString().contains("KID_WORDS_SENTINEL"))
        assertFalse(seen.lines.joinToString().contains("BACK\""))
        assertEquals("StreamSeen(lines=4, pictures=1)", seen.toString())
        // A describer's words reach her as words.
        val described = HisLook.streamSaw("back camera", false, CameraLook.Result.Described("A desk with \"=== two\" mugs.\n", com.opendroid.ai.core.life.KidGuard.Ages.Read(emptySet()), cutOff = false, kid = null))
        assertEquals(
            "you looked through the back camera at his asking. a describer that is not you looked at the picture and wrote: \"A desk with '= = = two' mugs.\" " +
                "you do not see it, and its words can be wrong. the picture is not kept.",
            described
        )
        // No look, and a camera that broke off.
        val none = HisLook.forStream(HisLooks.Outcome.NotTaken(HisLook.Why.SCREEN_OFF), takes = 4)
        assertEquals(listOf("you asked to look, but no picture was taken: ${HisLook.Why.SCREEN_OFF.words}."), none.lines)
        assertTrue(none.pictures.isEmpty())
        val broke = HisLook.forStream(null, takes = 4)
        assertEquals(listOf("you asked to look, but no picture was taken: the camera broke off."), broke.lines)
        assertTrue(broke.pictures.isEmpty())
        // What her mind holds of a look prints as counts only.
        assertEquals("Looked(lines=1, pictures=1)", Looked(listOf("x"), listOf("PICTURE")).toString())
    }

    @Test
    fun `the app's own look path is the only way a picture reaches a beat, read in the source`() {
        val main = File("src/main/java/com/opendroid/ai")
        val loop = File(main, "core/agent/AgentLoop.kt").readText()
        val stream = loop.substringAfter("suspend fun lookForStream(").substringBefore("suspend fun lookNotTakenInStream(")
        // The stream's look is HisLooks.look, turned into lines and pictures by HisLook.forStream, and no model of hers is called for it.
        assertTrue(stream.contains("hisLooks.get().look(at)"))
        assertTrue(stream.contains("return com.opendroid.ai.core.life.eyes.HisLook.forStream("))
        // The chat keeps her command, and the camera and time of each picture or why none was taken: never what was seen (I6).
        for (row in Regex("""saveAppRow\(([\s\S]*?)sessionId""").findAll(stream).map { it.groupValues[1] }) {
            assertTrue(row, row.contains("HisLook.row(") || row.contains("HisLook.notTakenRow("))
            assertFalse(row, row.contains("jpegBase64") || row.contains("lines") || row.contains("result"))
        }
        assertEquals(3, Regex("""saveAppRow\(""").findAll(stream).count())
        assertFalse(stream.contains("executeSimpleQuery"))
        assertFalse(stream.contains("chatProvider"))
        val self = File(main, "core/mind/EngineMindSelf.kt").readText()
        assertTrue(self.contains("agentLoop.get().lookForStream(at, command).let { Looked(it.lines, it.pictures) }"))
        // In her mind, the only pictures a beat is given are the ones a look came back with.
        val mind = File(main, "core/mind/HerMind.kt").readText()
        assertEquals(1, Regex("""lookPictures = looked\.pictures""").findAll(mind).count())
        assertEquals(2, Regex("""lookPictures = emptyList\(\)""").findAll(mind).count())
        assertEquals(1, Regex("""pictures = pictures""").findAll(mind).count())
        val prompt = File(main, "core/mind/BeatPrompt.kt").readText()
        assertEquals(1, Regex("""imageBase64 =""").findAll(prompt).count())
        // And the one look path shows a picture only after the check: HerSight, where her brain sees.
        val looks = File(main, "core/life/eyes/HisLook.kt").readText()
        assertTrue(looks.contains("sight = { jpeg -> sight.see(jpeg, Describe.Source.CAMERA, forHim = true) }"))
        assertEquals(1, Regex("""is HerEyes\.Seen\.Shown -> CameraLook\.Result\.Shown\(""").findAll(looks).count())
    }
}
