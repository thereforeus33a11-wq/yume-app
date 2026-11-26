package com.opendroid.ai.ui.screens

import com.opendroid.ai.core.life.OwnLedger
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.life.eyes.EyesModels
import com.opendroid.ai.core.life.eyes.HerEyes
import com.opendroid.ai.data.models.EyesBounds
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.ui.viewmodel.OwnLifeViewModel
import com.opendroid.ai.ui.viewmodel.eyesStatusLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What the card says about her eyes is what the code does: the consent sheet says plainly
 * that pictures go to Venice unencrypted on the Private tier, the switch needs it, the
 * choices are his, and the status line holds counts and a price only.
 */
class EyesWordingTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `the consent sheet says plainly where pictures go and that they are not encrypted`() {
        assertTrue(EYES_CONSENT_TITLE.contains("unencrypted"))
        val describer = eyesConsentText(brainSees = false)
        assertTrue(describer.contains("to a vision model on Venice's Private tier"))
        assertTrue(describer.contains("This is not end-to-end encrypted"))
        assertTrue(describer.contains("With the picture goes one fixed instruction, and nothing else: not her card, not her notes, nothing about you."))
        assertTrue(describer.contains("Her chat stays on her encrypted model"))
        for (brainSees in listOf(false, true)) {
            assertTrue(eyesHint(brainSees).contains("not end-to-end encrypted"))
            assertTrue(eyesHint(brainSees).contains("The picture is never stored on the phone."))
        }
        // Without his consent her eyes stay shut, whatever the switch says.
        val eyes = HerEyes(okhttp3.OkHttpClient(), { LLMConfig() }, {}, OwnLedger({ File("unused") }, { 0L }), { 0L })
        assertEquals(HerEyes.Why.OFF, eyes.gate(LLMConfig(personaEyes = true, personaEyesConsentAt = 0L)))
        // The card asks first, the first time, and again when where pictures go is no longer what he said yes to.
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("onCheckedChange = { on -> if (on && !HerEyes.consentCovers(config, brainSees)) asking = true else viewModel.updatePersonaEyes(on) }"))
        assertTrue(card.contains("viewModel.acceptPersonaEyesConsent()"))
        assertTrue(card.contains("text = { Text(eyesConsentText(brainSees)) }"))
        val settings = source("ui/viewmodel/SettingsViewModel.kt")
        assertTrue(settings.contains("val on = enabled && com.opendroid.ai.core.life.eyes.HerEyes.consentCovers(_llmConfig.value)"))
        assertTrue(settings.contains("personaEyesConsentBrain = brain"))
    }

    @Test
    fun `where her own model sees, the sheet says the picture goes inside her prompt, and a yes for the describer is asked again`() {
        // Her own model sees: the sheet does not say that nothing of hers or his goes.
        val brain = eyesConsentText(brainSees = true)
        assertTrue(brain.contains("This is not end-to-end encrypted"))
        assertTrue(brain.contains("The picture goes inside her prompt"))
        assertTrue(brain.contains("her card, her notes and what she knows of you"))
        assertFalse(brain.contains("nothing about you"))
        assertFalse(eyesHint(brainSees = true).contains("Her chat model gets only the words"))
        assertFalse(cameraHint(brainSees = true).contains("describer"))
        assertTrue(cameraHint(brainSees = false).contains("She gets the describer's words at once"))

        // A yes given on the describer's sheet covers the describer, not her own model.
        val describerYes = LLMConfig(personaEyes = true, personaEyesConsentAt = 1L)
        assertTrue(HerEyes.consentCovers(describerYes, brainSees = false))
        assertFalse(HerEyes.consentCovers(describerYes, brainSees = true))
        // A yes on her own model's sheet covers both: the describer sends less.
        val brainYes = describerYes.copy(personaEyesConsentBrain = true)
        assertTrue(HerEyes.consentCovers(brainYes, brainSees = true))
        assertTrue(HerEyes.consentCovers(brainYes, brainSees = false))
        assertFalse(HerEyes.consentCovers(LLMConfig(personaEyes = true, personaEyesConsentBrain = true), brainSees = true))
        // The gate of her own model's looks holds them shut on a describer's yes.
        val eyes = HerEyes(okhttp3.OkHttpClient(), { LLMConfig() }, {}, OwnLedger({ File("unused") }, { 0L }), { 0L })
        assertEquals(HerEyes.Why.OFF, eyes.gate(describerYes, brainSees = true))
        // A consent kept from before this build was given on the describer's sheet.
        assertFalse(LLMConfig().personaEyesConsentBrain)
        // The card says so where it is shut for that, and says the describer is unused while she sees.
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("if (config.personaEyes && !HerEyes.consentCovers(config, brainSees)) {"))
        assertTrue(card.contains("if (brainSees) Text(text = EYES_MODEL_UNUSED"))
    }

    @Test
    fun `his choices for her eyes`() {
        assertFalse(LLMConfig().personaEyes)
        assertEquals(0L, LLMConfig().personaEyesConsentAt)
        assertEquals(60, LLMConfig().personaEyesPerDay)
        assertEquals(6, LLMConfig().personaEyesPerOuting)
        assertEquals(EyesModels.CHOICES, eyesModelChoices(EyesBounds.DEFAULT_MODEL).map { it.first })
        assertEquals("google-gemma-4-31b-it (default)", eyesModelChoices(EyesBounds.DEFAULT_MODEL).first().second)
        assertTrue(eyesModelChoices("google-gemma-3-27b-it").any { it.first == "google-gemma-3-27b-it" })
        assertEquals(listOf(20, 40, 60, 100, 150), eyesPerDayChoices(60).map { it.first })
        assertTrue(eyesPerDayChoices(75).any { it.first == 75 })
        assertTrue(eyesPerOutingChoices(6).any { it.first == 6 })
        assertTrue(EYES_MODEL_HINT.contains("claude-, openai- or gemini-"))
        assertTrue(OWN_LIFE_CALLS_HINT.contains("the pictures her eyes look at"))
        assertTrue(OWN_TIME_KEY_HINT.contains("sent to api.venice.ai only, never with your own calls"))
        assertTrue(OwnLifeViewModel.eyesVerdictText("x", EyesModels.Verdict.Refused("Venice does not list that model now.")).startsWith("Not saved: "))
    }

    @Test
    fun `her day and her next moment say how many pictures she looked at, counts only`() {
        assertEquals("2 pictures looked at", com.opendroid.ai.ui.viewmodel.countsText(mapOf(com.opendroid.ai.core.life.OutingHost.PICTURES_LOOKED to 2)))
        assertEquals(
            "1 not described (balance), 2 pictures not shown (the describer gave no ages), 1 skipped as a kid's (teen)",
            com.opendroid.ai.ui.viewmodel.refusalsText(
                mapOf(com.opendroid.ai.core.life.OutingHost.EYES_PREFIX + "BALANCE" to 1, com.opendroid.ai.core.life.KidGuard.UNCHECKED to 2, "kid:TEEN" to 1)
            )
        )
        val outing = com.opendroid.ai.core.persona.PersonaOwnTime.LastOuting(
            kind = "read", words = "read about egg", startedAt = 0L, endedAt = 60_000L, minutes = 4, steps = 3, opened = 1,
            searches = 1, titles = listOf("Egg (magazine)"), ended = "DONE", said = false, looked = 2
        )
        val line = com.opendroid.ai.core.persona.PersonaOwnTime.lastOutingLine(outing, 120_000L, thoughtsLeftOut = false)
        assertTrue(line, line.contains("1 page opened (\"Egg (magazine)\"), 2 pictures looked at; it ended"))
        // Kept across a restart.
        val state = com.opendroid.ai.core.persona.PersonaOwnTime.State(lastOuting = outing)
        assertEquals(2, com.opendroid.ai.core.persona.PersonaOwnTime.decode(com.opendroid.ai.core.persona.PersonaOwnTime.encode(state)).lastOuting?.looked)
    }

    @Test
    fun `the status line says how many pictures and what they cost, and why the app stopped her eyes`() {
        val summary = OwnLedger.summaryOf(
            List(9) { OwnLedger.Call(1_000L, OwnPurpose.EYES, "google-gemma-4-31b-it", 1_000, 100) } +
                OwnLedger.Call(1_000L, OwnPurpose.MOMENT, "e2ee-her-model", 14_000, 600),
            150, 2_000L
        )
        assertEquals("Eyes: 9 pictures in 24 h, of 60. About $0.00.", eyesStatusLine(LLMConfig(personaEyes = true), summary))
        assertNull(eyesStatusLine(LLMConfig(), OwnLedger.summaryOf(emptyList(), 150, 2_000L)))
        assertEquals("Eyes: 9 pictures in 24 h, of 40. About $0.00.", eyesStatusLine(LLMConfig(personaEyesPerDay = 40), summary))
        assertEquals("Eyes: stopped. ${HerEyes.KEY_OFF_WHY}", eyesStatusLine(LLMConfig(personaEyesStoppedWhy = HerEyes.KEY_OFF_WHY), summary))
        assertEquals((9 * (1_000 * 0.15 + 100 * 0.60)) / 1_000_000.0, summary.eyesUsd, 1e-12)
        assertTrue(summary.statusLine().contains("eyes 9"))
    }
}
