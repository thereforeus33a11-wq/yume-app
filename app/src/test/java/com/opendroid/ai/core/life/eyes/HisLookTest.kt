package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OutingKind
import com.opendroid.ai.data.models.CameraWhich
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * A look he asks for (`>> look`, `>> look back`): what is a look and what is not, why one
 * cannot be had and what he would switch on, what she is told of it, and the look itself
 * with fakes: one frame through the camera the fold allows, the frame zeroed, he told where
 * his settings say so, and it goes to her as his act.
 */
class HisLookTest {

    private val ready = LLMConfig(
        personaOwnLife = true,
        personaCheckInsEnabled = true,
        personaCameraLooks = true,
        personaEyes = true,
        personaEyesConsentAt = 1L,
        personaCameraWhich = CameraWhich.FRONT_AND_BACK
    )
    private val phone = CameraLook.Phone(screenOn = true, unlocked = true, inCall = false, cameraInUse = false, batteryPercent = 80, thermalStatus = 0)

    @Test
    fun `a look is the look commands, and nothing that only starts with look`() {
        for (front in listOf("look", "Look.", "look at you", "look at him", "look at me", "look front", "look through the front camera")) {
            assertEquals(front, OutingKind.LookAt.FRONT, HisLook.parse(front))
        }
        for (back in listOf("look back", "look behind", "look away", "look with the back camera")) {
            assertEquals(back, OutingKind.LookAt.BACK, HisLook.parse(back))
        }
        assertEquals(OutingKind.LookAt.AROUND, HisLook.parse("look around"))
        for (not in listOf("look up the weather in Tokyo", "look at my screen", "look for a cafe", "make a picture of me", "lookback", "")) {
            assertNull(not, HisLook.parse(not))
        }
    }

    @Test
    fun `why a look cannot be had says what he would switch on`() {
        fun why(config: LLMConfig = ready, at: OutingKind.LookAt = OutingKind.LookAt.FRONT, p: CameraLook.Phone = phone, r: Boolean = true, a: Boolean = true, e: Boolean = true) =
            HisLook.whyNot(config, at, p, r, a, e, plan = null)
        assertNull(why())
        // With her own life off, the camera is not hers to open, whatever else is on.
        assertEquals(HisLook.Why.OWN_LIFE_OFF, why(ready.copy(personaOwnLife = false)))
        assertEquals(HisLook.Why.OWN_LIFE_OFF, why(ready.copy(personaCheckInsEnabled = false)))
        // Her words are what is so; what he would switch on is in his row only.
        assertEquals("your own life is off in his settings", HisLook.Why.OWN_LIFE_OFF.words)
        assertTrue(HisLook.Why.OWN_LIFE_OFF.row.contains("\"Her own life\""))
        assertEquals(HisLook.Why.CAMERA_OFF, why(ready.copy(personaCameraLooks = false)))
        assertEquals(HisLook.Why.EYES_OFF, why(ready.copy(personaEyes = false)))
        assertEquals(HisLook.Why.EYES_OFF, why(ready.copy(personaEyesConsentAt = 0L)))
        assertEquals(HisLook.Why.OWN_HARDWARE, why(ready.copy(routePolicy = RoutePolicy.OWN_HARDWARE)))
        assertEquals(HisLook.Why.NO_CAMERA_PERMISSION, why(r = false))
        assertEquals(HisLook.Why.NEEDS_A_TAP, why(a = false))
        assertEquals(HisLook.Why.FRONT_OFF, why(ready.copy(personaCameraWhich = CameraWhich.BACK_ONLY)))
        assertNull(why(ready.copy(personaCameraWhich = CameraWhich.BACK_ONLY), at = OutingKind.LookAt.BACK))
        assertEquals(HisLook.Why.NO_EYES_NOW, why(e = false))
        assertEquals(HisLook.Why.SCREEN_OFF, why(p = phone.copy(unlocked = false)))
        assertEquals(HisLook.Why.CALL, why(p = phone.copy(inCall = true)))
        assertEquals(HisLook.Why.IN_USE, why(p = phone.copy(cameraInUse = true)))
        assertEquals(
            HisLook.Why.FOLDED_NO_BACK,
            HisLook.whyNot(ready, OutingKind.LookAt.BACK, phone, true, true, true, CameraLook.Plan.Refused(FoldState.Refusal.FOLDED_NO_BACK))
        )
        // What he would do is in his row, each time, and never in her words: no switch, card or button is named to her.
        assertTrue(HisLook.Why.CAMERA_OFF.row.contains("\"Camera looks\""))
        assertTrue(HisLook.Why.EYES_OFF.row.contains("\"Her eyes\""))
        assertTrue(HisLook.Why.NEEDS_A_TAP.row.contains("\"Eyes and ears\""))
        assertTrue(HisLook.Why.FRONT_OFF.row.contains("\"Front and back\""))
        for (why in HisLook.Why.entries) {
            assertFalse(why.name, why.words.contains('"'))
            assertFalse(why.name, Regex("""\b[A-Z]{3,}\b""").containsMatchIn(why.words))
            assertFalse(why.name, Regex("""\bhe (switches|taps|chooses|allows|would)\b""").containsMatchIn(why.words))
        }
        // A low battery does not refuse a look he asks for.
        assertNull(why(p = phone.copy(batteryPercent = 5)))
    }

    /** Builders' words that never stand in a line said to her about her eyes. */
    private val builders = Regex("""(?i)\b(keys?|models?|route|venice|balance|tokens?|frames?|encoder)\b""")

    @Test
    fun `why no picture can reach her is the eyes gate's own reason, in her world's words, in every line her stream is told`() {
        // The describer's service was busy, so her eyes rest; or they are stopped; or the describer is not set up.
        assertEquals(HisLook.Why.EYES_RESTING, HisLook.whyNot(ready, OutingKind.LookAt.FRONT, phone, true, true, false, plan = null, eyes = HerEyes.Why.RESTING))
        assertEquals(HisLook.Why.EYES_STOPPED, HisLook.whyNot(ready, OutingKind.LookAt.FRONT, phone, true, true, false, plan = null, eyes = HerEyes.Why.STOPPED))
        assertEquals(HisLook.Why.NO_EYES_NOW, HisLook.whyNot(ready, OutingKind.LookAt.FRONT, phone, true, true, false, plan = null, eyes = HerEyes.Why.NO_KEY))
        assertEquals(HisLook.Why.NO_EYES_NOW, HisLook.whyNot(ready, OutingKind.LookAt.FRONT, phone, true, true, false, plan = null, eyes = HerEyes.Why.MODEL_REFUSED))
        assertTrue(HisLook.Why.EYES_RESTING.words.contains("is resting a few minutes: its service was busy"))
        assertFalse(HisLook.Why.EYES_RESTING.words.contains("not set up"))

        // His looks, wired: a resting describer is said as resting in "you, now", not as not set up.
        val resting = HisLooks(
            sight = { HerEyes.Seen.NotSeen(HerEyes.Why.RESTING) }, eyesShut = { HerEyes.Why.RESTING },
            shutter = object : Shutter {
                override suspend fun take(lens: FoldState.Lens, keepGoing: () -> Boolean): Shot = Shot.Failed(Shot.Fail.ERROR)
            },
            phoneNow = { phone }, posture = { FoldState.Posture.OPEN }, near = { false }, ready = { true }, armed = { true },
            settings = { ready }, clock = { 1L }
        )
        assertEquals("a look does not work now, because " + HisLook.Why.EYES_RESTING.words, resting.streamFacts(ready, makesPictures = false)?.sight)
        assertEquals(HisLook.Why.EYES_RESTING, resting.standing(ready, OutingKind.LookAt.FRONT))

        // Every line her stream can be told of sight and of a look, over every reason there is.
        val lines = ArrayList<String>()
        HisLook.Why.entries.forEach { lines += HisLook.streamSight(it, ownLooks = false); lines += HisLook.streamNotTaken(it.words) }
        lines += HisLook.streamSight(null, ownLooks = true)
        lines += HisLook.streamNotTaken(HisLook.BROKE_OFF)
        val results = ArrayList<CameraLook.Result>()
        HerEyes.Why.entries.forEach { results += CameraLook.Result.NotSeen(it) }
        Shot.Fail.entries.forEach { results += CameraLook.Result.Failed(it) }
        results += CameraLook.Result.Shown("AAAA")
        results += CameraLook.Result.Dark(near = true)
        results += CameraLook.Result.Blank
        results += CameraLook.Result.Described("a desk", KidGuard.Ages.Read(emptySet()), cutOff = false, kid = null)
        results += CameraLook.Result.Described("a desk", KidGuard.Ages.Unchecked, cutOff = false, kid = null, seer = KidGuard.AGE_CHECK)
        results += CameraLook.Result.Described("x", KidGuard.Ages.Read(setOf(KidGuard.Age.CHILD)), false, KidGuard.Flag(KidGuard.Group.CHILD, "the age check saw a child"), KidGuard.AGE_CHECK)
        for (result in results) {
            lines += HisLook.streamSaw("front camera", facesHim = true, result = result)
            lines += HisLook.sawLine("front camera", true, 0L, result) { "14:05" }
        }
        for (line in lines) assertFalse(line, builders.containsMatchIn(line))
    }

    @Test
    fun `her fact line tells a look from a picture of herself, and says what does not work now`() {
        val line = HisLook.factLine(standing = null, ownEyes = true, tellsHim = true, frontToo = true, makesPictures = true)
        assertTrue(line.contains("When he asks you to look at him or at something, whether you can see him, or what you see, you can look for real"))
        assertTrue(line.contains(">> look   (the front camera, which faces him)   or   >> look back"))
        assertTrue(line.contains("you see it yourself"))
        assertTrue(line.contains("Until it comes you have seen nothing, so say nothing yet about what is there."))
        assertTrue(line.contains("A look at his asking is not taken from your own time or your looks of the day."))
        assertTrue(line.contains("Looking is not a picture of yourself: >> make a picture of me makes a new picture of you"))
        assertTrue(line.contains("and shows nothing of what is really there"))
        assertTrue(line.contains("the app tells him each time"))
        assertFalse(line.contains("Right now a look does not work"))
        assertFalse(line.contains("right now,"))
        // Where she cannot make a picture of herself, the command is not named at all.
        val plain = HisLook.factLine(standing = null, ownEyes = true, tellsHim = true, frontToo = true)
        assertFalse(plain.contains("make a picture of me"))
        assertTrue(plain.contains("Looking is seeing what is really there now; it is not a picture of yourself."))
        val off = HisLook.factLine(standing = HisLook.Why.CAMERA_OFF, ownEyes = false, tellsHim = false, frontToo = false)
        assertTrue(off.contains(">> look back   (the back camera, away from him; his settings keep the front one off)"))
        assertTrue(off.contains("a describer that is not you looks at it"))
        assertTrue(off.contains("Right now a look does not work, because " + HisLook.Why.CAMERA_OFF.words + ". If he asks you to look, that is why none comes; whether you say so, and how, is yours."))
        assertFalse(off.contains("tells him each time"))
        // No line of hers speaks of a model that is not her.
        assertFalse(HisLook.Why.NO_EYES_NOW.words.contains("your model"))
    }

    private val front = FoldState.Pick.Use(FoldState.Side.FRONT, FoldState.Lens.FRONT, "front camera")

    @Test
    fun `what she is told of a look - the picture itself, the describer's words, a kid as kid only - and what the chat keeps`() {
        val clock: (Long) -> String = { "14:05" }
        val shown = HisLook.sawLine("front camera", true, 0L, CameraLook.Result.Shown("AAAA"), clock)
        assertEquals(
            "At his asking you looked through the front camera, which faces him, at 14:05. The picture is attached to the last turn: you see it yourself, as the camera took it. If you say anything of it, say only what is really in it. Nothing of it is kept.",
            shown
        )
        assertFalse(shown.contains("AAAA"))
        val described = HisLook.sawLine(
            "back camera", false, 0L,
            CameraLook.Result.Described("A desk with \"=== two\" mugs.\n", KidGuard.Ages.Read(emptySet()), cutOff = false, kid = null), clock
        )
        assertTrue(described.contains("A describer that is not you looked at the picture and wrote: \"A desk with '= = = two' mugs.\" You do not see it"))
        assertTrue(described.endsWith("You do not see it, and its words can be wrong: what they do not say is not known."))
        assertFalse(described.contains("Do not"))
        val kid = HisLook.sawLine(
            "back camera", false, 0L,
            CameraLook.Result.Described("KID_WORDS_SENTINEL", KidGuard.Ages.Read(setOf(KidGuard.Age.CHILD)), false, KidGuard.Flag(KidGuard.Group.CHILD, "the age check saw a child"), KidGuard.AGE_CHECK),
            clock
        )
        assertTrue(kid.contains("kid: the app marks what the camera saw kid (the age check saw a child), so it does not show it to you"))
        assertFalse(kid.contains("KID_WORDS_SENTINEL"))
        assertTrue(HisLook.sawLine("back camera", false, 0L, CameraLook.Result.Dark(near = false), clock).contains(CameraLook.DARK_WORDS))
        // The chat keeps the camera and the time, never what was seen.
        assertEquals("Yume looked through the front camera at 14:05, at his asking. The picture is not kept.", HisLook.row("Yume", "front camera", 0L, clock))
        assertEquals("The app did not look through the camera: ${HisLook.Why.SCREEN_OFF.words}.", HisLook.notTakenRow(HisLook.Why.SCREEN_OFF.words))
        assertTrue(HisLook.TURN.startsWith("(not from him, and not a message"))
        assertTrue(HisLook.TURN.contains("this is what you saw through the camera just now"))
        assertTrue(HisLook.TURN_WITHOUT_PICTURE.startsWith("(not from him, and not a message"))
        assertTrue(HisLook.JUST_LOOKED_LINE.contains("One look goes with each message of his"))
        // The bound is said once: no ration slip that he has to ask again.
        assertFalse(HisLook.JUST_LOOKED_LINE.contains("he asks again"))
    }

    private val settings = AtomicReference(ready)
    private val told = CopyOnWriteArrayList<String>()
    private val shots = CopyOnWriteArrayList<ByteArray>()
    private val seenBytes = CopyOnWriteArrayList<ByteArray>()
    private var light = CameraLook.Light(mean = 120, spread = 40)
    private var sees: (ByteArray) -> HerEyes.Seen = { HerEyes.Seen.Shown("FRAME", KidGuard.Ages.Read(setOf(KidGuard.Age.ADULT))) }

    private fun looks(posture: FoldState.Posture = FoldState.Posture.OPEN, ready: Boolean = true, armed: Boolean = true) = HisLooks(
        sight = { jpeg ->
            seenBytes += jpeg.copyOf()
            sees(jpeg)
        },
        eyesShut = { null },
        shutter = object : Shutter {
            override suspend fun take(lens: FoldState.Lens, keepGoing: () -> Boolean): Shot {
                val bytes = ByteArray(16) { 5 }
                shots += bytes
                return Shot.Taken(bytes, light)
            }
        },
        phoneNow = { phone },
        posture = { posture },
        near = { false },
        ready = { ready },
        armed = { armed },
        settings = { settings.get() },
        clock = { 1L }
    ).also { it.tellHim = { camera -> told += camera } }

    @Test
    fun `a look he asks for takes one frame, tells him, zeroes it, and hands it to her`() = runBlocking {
        val outcome = looks().look(OutingKind.LookAt.FRONT)
        outcome as HisLooks.Outcome.Took
        val frame = outcome.frames.single()
        assertEquals(front, frame.use)
        assertTrue(frame.taken)
        assertEquals("FRAME", (frame.result as CameraLook.Result.Shown).jpegBase64)
        assertEquals(listOf("front camera"), told.toList())
        // Her eyes got the frame as it was taken; the frame is zeroed once done with.
        assertTrue(seenBytes.single().all { it == 5.toByte() })
        assertTrue(shots.single().all { it == 0.toByte() })
    }

    @Test
    fun `folded, the outer camera faces him, and a dark frame goes nowhere`() = runBlocking {
        light = CameraLook.Light(mean = 3, spread = 1)
        val outcome = looks(posture = FoldState.Posture.FOLDED).look(OutingKind.LookAt.FRONT) as HisLooks.Outcome.Took
        assertEquals(FoldState.OUTER_CAMERA, outcome.frames.single().use.words)
        assertEquals(CameraLook.Result.Dark(near = false), outcome.frames.single().result)
        assertTrue(seenBytes.isEmpty())
        // Folded, no camera faces away from him: no look back.
        assertEquals(HisLooks.Outcome.NotTaken(HisLook.Why.FOLDED_NO_BACK), looks(posture = FoldState.Posture.FOLDED).look(OutingKind.LookAt.BACK))
    }

    @Test
    fun `a kid in the frame is withheld, and no look at all where his settings or the phone say no`() = runBlocking {
        sees = { HerEyes.Seen.Described("", KidGuard.Ages.Read(setOf(KidGuard.Age.TEEN)), seer = KidGuard.AGE_CHECK) }
        val kid = (looks().look(OutingKind.LookAt.FRONT) as HisLooks.Outcome.Took).frames.single().result as CameraLook.Result.Described
        assertEquals("the age check saw a teen", kid.kid!!.why)
        assertFalse(CameraLook.shows(kid))

        shots.clear()
        settings.set(ready.copy(personaCameraLooks = false))
        assertEquals(HisLooks.Outcome.NotTaken(HisLook.Why.CAMERA_OFF), looks().look(OutingKind.LookAt.FRONT))
        settings.set(ready.copy(personaCameraTellMe = false))
        assertEquals(HisLooks.Outcome.NotTaken(HisLook.Why.NEEDS_A_TAP), looks(armed = false).look(OutingKind.LookAt.FRONT))
        assertTrue(shots.isEmpty())
        // Not told where his settings say not to.
        told.clear()
        looks().look(OutingKind.LookAt.BACK)
        assertTrue(told.isEmpty())
    }
}
