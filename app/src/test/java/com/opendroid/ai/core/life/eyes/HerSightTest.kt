package com.opendroid.ai.core.life.eyes

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.OwnCall
import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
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
 * Her own eyes ([HerSight]): where her brain sees, a picture goes to her own model, after the
 * age check run on that model first with nothing but the picture and one neutral instruction;
 * a child or a teen in it, or no readable ages, and it is withheld; her own looks are counted,
 * his are not; where her brain cannot see, the describer is used as before.
 */
class HerSightTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val ledger by lazy { OwnLedger({ File(folder.root, "own_ledger.json") }, { now }) }

    /** Her brain moved to the model that sees, eyes on, with things of his and hers that must never reach the age check. */
    private val settings = AtomicReference(
        HerBrain.move(
            BuildDefaults.fresh().copy(
                apiKeys = mapOf(BuildDefaults.PROVIDER to "his-venice-key"),
                personaOwnLife = true,
                personaEyes = true,
                personaEyesConsentAt = 1L,
                // He said yes on the sheet for her own model seeing ([HerEyes.consentCovers]).
                personaEyesConsentBrain = true,
                wakePhrases = "hey Ren SENTINEL_WAKE",
                elevenLabsVoiceId = "SENTINEL_VOICE"
            )
        )
    )

    private class Asked(val config: LLMConfig, val request: LLMRequest, val purpose: OwnPurpose?)

    private val asked = CopyOnWriteArrayList<Asked>()
    private var answer: () -> String = { "ages: adult" }

    private fun sight(): HerSight = HerSight(
        eyes = HerEyes(
            base = OkHttpClient(),
            settings = { settings.get() },
            save = { update -> settings.set(update(settings.get())) },
            ledger = ledger,
            clock = { now },
            // The describer is never asked in these tests: an address nothing answers at.
            chatUrl = "http://127.0.0.1:9/none",
            listUrl = "http://127.0.0.1:9/none",
            prepare = { bytes -> EyesImage.Prepared.Jpeg(bytes.copyOf(), 640, 480) }
        ),
        settings = { settings.get() },
        complete = { config, request ->
            val mark = currentCoroutineContext()[OwnCall]
            asked += Asked(config, request, mark?.purpose)
            // As the provider wrapper does: a call inside a mark of hers is written down.
            mark?.record(request.model ?: "", 900, 3, ok = true)
            LLMResponse(answer(), 903, "m", "p", 1L)
        },
        ledger = ledger,
        clock = { now },
        prepare = { bytes -> EyesImage.Prepared.Jpeg(bytes.copyOf(), 640, 480) }
    )

    private val picture = ByteArray(64) { 7 }

    @Test
    fun `her brain sees - the age check goes first with only the picture and one instruction, and then she sees it herself`() = runBlocking {
        val sight = sight()
        assertTrue(sight.brainSees(settings.get()))
        assertTrue(sight.ownEyes(settings.get()))
        assertTrue(sight.open(settings.get(), now))

        val seen = sight.see(picture, Describe.Source.PAGE_IMAGE)

        assertTrue(seen is HerEyes.Seen.Shown)
        seen as HerEyes.Seen.Shown
        assertEquals(Base64.getEncoder().encodeToString(picture), seen.jpegBase64)
        assertEquals(KidGuard.Ages.Read(setOf(KidGuard.Age.ADULT)), seen.ages)
        assertFalse(seen.toString().contains(seen.jpegBase64))
        val request = asked.single().request
        assertEquals(Describe.AGES_ONLY, request.systemPrompt)
        val turn = request.messages.single()
        assertEquals(Describe.AGES_TURN, turn.text)
        assertEquals(seen.jpegBase64, turn.imageBase64)
        assertTrue(turn.moreImagesBase64.isEmpty())
        assertNull(turn.audioBase64)
        // On her own model, with her thinking off, and nothing of his or hers.
        assertEquals(VenicePrivateTier.SEEING_BRAIN, request.modelOverride)
        assertTrue(request.thinkingOff)
        val everything = request.systemPrompt + request.messages.joinToString { it.text }
        for (sentinel in listOf("Ren", "SENTINEL", "Yume")) assertFalse(sentinel, everything.contains(sentinel))
        // Her own look: one call of hers, as a look.
        assertEquals(OwnPurpose.EYES, asked.single().purpose)
        assertEquals(listOf(OwnPurpose.EYES), ledger.calls()!!.map { it.purpose })
    }

    @Test
    fun `a look he asked for is his act - not counted, and her looks of the day do not limit it`() = runBlocking {
        settings.set(settings.get().copy(personaEyesPerDay = 0))
        val sight = sight()
        assertEquals(HerEyes.Seen.NotSeen(HerEyes.Why.DAY_USED_UP), sight.see(picture, Describe.Source.CAMERA))
        assertTrue(asked.isEmpty())

        val his = sight.see(picture, Describe.Source.CAMERA, forHim = true)
        assertTrue(his is HerEyes.Seen.Shown)
        assertNull(asked.single().purpose)
        assertTrue(ledger.calls()!!.isEmpty())
    }

    @Test
    fun `a child or a teen, or no readable ages, and the picture is withheld`() = runBlocking {
        val sight = sight()
        answer = { "ages: teen, adult" }
        val teen = sight.see(picture, Describe.Source.FEED_IMAGE)
        assertEquals(HerEyes.Seen.Described("", KidGuard.Ages.Read(setOf(KidGuard.Age.TEEN, KidGuard.Age.ADULT)), seer = KidGuard.AGE_CHECK), teen)
        teen as HerEyes.Seen.Described
        assertEquals("the age check saw a teen", KidGuard.flagOfPicture(teen.words, teen.ages, now, teen.seer)!!.why)

        answer = { "ages: child" }
        assertEquals(KidGuard.Group.CHILD, (sight.see(picture, Describe.Source.CAMERA) as HerEyes.Seen.Described).let { KidGuard.flagOfPicture(it.words, it.ages, now, it.seer)!!.group })

        answer = { "I can't tell." }
        val unread = sight.see(picture, Describe.Source.CAMERA) as HerEyes.Seen.Described
        assertEquals(KidGuard.Ages.Unchecked, unread.ages)
        assertEquals(KidGuard.NO_AGES_CHECKED, KidGuard.noAges(unread.seer))

        answer = { "ages: none" }
        assertTrue(sight.see(picture, Describe.Source.CAMERA) is HerEyes.Seen.Shown)
    }

    @Test
    fun `an age check that says more than its line is taken at its words - a teen or a child there and the picture is withheld`() = runBlocking {
        val sight = sight()
        answer = { "A teenage girl in a school uniform waves at the camera.\nages: adult" }
        val teen = sight.see(picture, Describe.Source.FEED_IMAGE) as HerEyes.Seen.Described
        assertEquals("", teen.words)
        assertEquals(KidGuard.Group.TEEN, KidGuard.flagOfPicture(teen.words, teen.ages, now, teen.seer)!!.group)
        assertEquals("the age check saw a teen", KidGuard.flagOfPicture(teen.words, teen.ages, now, teen.seer)!!.why)

        answer = { "A little boy on a swing.\nages: adult" }
        val child = sight.checked(settings.get(), "AAAA", forHim = true) as HerEyes.Seen.Described
        assertEquals(KidGuard.Group.CHILD, KidGuard.flagOfPicture(child.words, child.ages, now, child.seer)!!.group)

        answer = { "A woman with a coffee in a cafe.\nages: adult" }
        assertTrue(sight.see(picture, Describe.Source.CAMERA) is HerEyes.Seen.Shown)
    }

    @Test
    fun `an age check that fails shows nothing`() = runBlocking {
        val sight = sight()
        answer = { throw IOException("gone") }
        assertEquals(HerEyes.Seen.NotSeen(HerEyes.Why.AGE_CHECK_FAILED), sight.see(picture, Describe.Source.CAMERA))
        assertEquals(HerEyes.Seen.NotSeen(HerEyes.Why.AGE_CHECK_FAILED), sight.checked(settings.get(), "AAAA", forHim = true))
    }

    @Test
    fun `her eyes off - nothing goes anywhere`() = runBlocking {
        settings.set(settings.get().copy(personaEyes = false))
        assertEquals(HerEyes.Seen.NotSeen(HerEyes.Why.OFF), sight().see(picture, Describe.Source.CAMERA))
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `her brain cannot see - the describer is used as before, and her own model is not asked`() = runBlocking {
        settings.set(HerBrain.moveBack(settings.get()))
        val sight = sight()
        assertFalse(sight.brainSees(settings.get()))
        assertFalse(sight.ownEyes(settings.get()))
        // The describer's address answers nothing here: the request was made, and her own model was not asked.
        val seen = sight.see(picture, Describe.Source.PAGE_IMAGE)
        assertTrue(seen.toString(), seen is HerEyes.Seen.NotSeen)
        assertTrue(asked.isEmpty())
    }
}
