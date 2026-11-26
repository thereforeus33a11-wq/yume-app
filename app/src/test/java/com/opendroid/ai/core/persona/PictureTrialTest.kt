package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.KidGuard
import com.opendroid.ai.core.life.eyes.HerEyes
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * "Try picture models": one test picture per chosen model, the same scene and seed for each,
 * each through the age check like any picture of her; one that does not pass is not shown
 * and is counted; the pictures stay in memory and nothing is kept; each is priced.
 */
class PictureTrialTest {

    private fun png(mark: Int) = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), mark.toByte())

    private class Counted : SelfPictureMaker.Counts {
        val kept = CopyOnWriteArrayList<String>()
        val notKept = CopyOnWriteArrayList<String>()
        override fun kept() { kept += "kept" }
        override fun notKept(category: String) { notKept += category }
    }

    @Test
    fun `each chosen model makes one test picture, same scene and seed, age-checked, priced, and nothing kept`() = runBlocking {
        val sent = CopyOnWriteArrayList<VeniceImages.Call>()
        val counts = Counted()
        // The anime model's picture reads as a teen; the rest as adults; krea fails.
        val maker = SelfPictureMaker(
            send = { call ->
                sent += call
                when (call.model) {
                    PictureModels.KREA_TURBO.id -> VeniceImages.Made.Failed("The image service is busy. Try again in a minute.")
                    PictureModels.WAI.id -> VeniceImages.Made.Picture(png(1))
                    else -> VeniceImages.Made.Picture(png(2))
                }
            },
            check = { image, counted ->
                assertTrue("a try is his act, never counted as hers", !counted)
                val answer = if (image[4] == 1.toByte()) "ages: teen" else "ages: adult"
                MadePictureCheck.judge(HerEyes.Seen.Described("", KidGuard.ages(answer), seer = KidGuard.AGE_CHECK))
            },
            counts = counts
        )
        val entries = CopyOnWriteArrayList<PictureTrial.Entry>()
        val chosen = listOf(PictureModels.WAI, PictureModels.LUSTIFY_V8, PictureModels.KREA_TURBO, PictureModels.QWEN_EDIT, PictureModels.WAI)
        PictureTrial(maker).run(chosen, references = emptyList(), source = src("HER_PICTURE"), match = false, seed = 4242) { entries += it }

        // Each model once, in order.
        assertEquals(listOf("wai-Illustrious", "lustify-v8", "krea-2-turbo", "qwen-edit-uncensored"), entries.map { it.model.id })
        assertEquals(listOf("wai-Illustrious", "lustify-v8", "krea-2-turbo", "qwen-edit-uncensored"), sent.map { it.model })
        // The same seed and scene for every generate model; the edit model starts from her picture.
        for (call in sent.filter { it.endpoint == VeniceImages.Endpoint.GENERATE }) {
            val body = Json.parseToJsonElement(call.body).jsonObject
            assertEquals(4242, body["seed"]!!.jsonPrimitive.int)
            assertTrue(body["prompt"]!!.jsonPrimitive.content.contains(PicturePrompts.TRIAL_SCENE))
            assertTrue(PictureGuard.guardedNegative(body["negative_prompt"]!!.jsonPrimitive.content))
        }
        val edit = sent.single { it.endpoint == VeniceImages.Endpoint.EDIT }
        assertEquals("HER_PICTURE", Json.parseToJsonElement(edit.body).jsonObject["image"]!!.jsonPrimitive.content)

        // Read as a teen: not shown, said as thrown away, counted.
        val wai = entries[0].shown as PictureTrial.Shown.NotShown
        assertTrue(wai.thrownAway)
        assertTrue(wai.why.startsWith("Not kept: the picture came out wrong: the age check read the woman drawn as a teen"))
        assertEquals(listOf("kid:TEEN"), counts.notKept)
        // Passed: shown from memory.
        assertTrue(entries[1].shown is PictureTrial.Shown.Picture)
        assertTrue(entries[3].shown is PictureTrial.Shown.Picture)
        // A failed request: said as it failed, nothing thrown away.
        val krea = entries[2].shown as PictureTrial.Shown.NotShown
        assertEquals("The image service is busy. Try again in a minute.", krea.why)
        assertTrue(!krea.thrownAway)
        // Nothing is ever kept by a try.
        assertTrue(counts.kept.isEmpty())
        // Priced as each model is.
        assertEquals(listOf(0.01, 0.01, 0.04, 0.04), entries.map { it.cost })
        assertEquals(0.10, PictureTrial.cost(chosen, match = false, hasReferences = false), 1e-9)
        // Matched to her pictures: 4 cents more for each generate model, none for the edit model.
        assertEquals(0.22, PictureTrial.cost(chosen, match = true, hasReferences = true), 1e-9)
        assertEquals(0.10, PictureTrial.cost(chosen, match = true, hasReferences = false), 1e-9)
    }

    @Test
    fun `with the match on, a test picture is age-checked, matched to his pictures, and checked again, and an edit model without a picture is said as such`() = runBlocking {
        val sent = CopyOnWriteArrayList<VeniceImages.Call>()
        val checked = CopyOnWriteArrayList<Byte>()
        val maker = SelfPictureMaker(
            send = { call -> sent += call; VeniceImages.Made.Picture(png(if (call.endpoint == VeniceImages.Endpoint.MULTI_EDIT) 9 else 1)) },
            check = { image, _ -> checked += image[4]; MadePictureCheck.Verdict.Adult },
            counts = Counted()
        )
        val entries = CopyOnWriteArrayList<PictureTrial.Entry>()
        PictureTrial(maker).run(listOf(PictureModels.WAI, PictureModels.QWEN_EDIT), refs("R1", "R2"), source = null, match = true, seed = 1) { entries += it }
        assertEquals(listOf(VeniceImages.Endpoint.GENERATE, VeniceImages.Endpoint.MULTI_EDIT), sent.map { it.endpoint })
        // The drawn picture is checked before it is sent on with his pictures; the matched one is checked and shown.
        assertEquals(listOf(1.toByte(), 9.toByte()), checked)
        assertEquals(9.toByte(), (entries[0].shown as PictureTrial.Shown.Picture).bytes[4])
        assertEquals(0.05, entries[0].cost, 1e-9)
        assertEquals(PictureTrial.NO_SOURCE, (entries[1].shown as PictureTrial.Shown.NotShown).why)
    }
}
