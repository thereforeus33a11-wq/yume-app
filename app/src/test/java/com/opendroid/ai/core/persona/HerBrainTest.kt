package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.eyes.SightProbe
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The one tap that gives her her own eyes, and the one that moves her back: her replies go to
 * the Private-tier model that sees, with the tier trusted and pictures on; the planner stays
 * on the encrypted model; what she had is kept and comes back as it was.
 */
class HerBrainTest {

    private val start = BuildDefaults.fresh().copy(
        apiKeys = mapOf(BuildDefaults.PROVIDER to "his-venice-key"),
        personaChatExtraBody = """{"reasoning_effort":"none"}"""
    )

    @Test
    fun `the tap moves her replies to the model that sees, and the planner stays encrypted`() {
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.personaRoute(start))
        assertFalse(PersonaEngine.imagesReachChatModel(start))
        assertNull(HerBrain.whyNotMove(start))

        val moved = HerBrain.move(start)
        assertTrue(HerBrain.moved(moved))
        assertEquals(VenicePrivateTier.SEEING_BRAIN, moved.personaChatModel)
        assertEquals(BuildDefaults.PROVIDER, moved.personaChatProvider)
        assertEquals(BuildDefaults.PROVIDER, moved.personaChatModelProvider)
        assertTrue(moved.trustVenicePrivate)
        assertTrue(moved.personaChatSeesImages)
        // That model takes no sound, as Venice lists it.
        assertFalse(moved.personaChatHearsAudio)
        assertEquals(RoutePrivacy.PRIVATE_TIER, RouteClassifier.personaRoute(moved))
        assertTrue(PersonaEngine.imagesReachChatModel(moved))
        assertFalse(PersonaEngine.soundReachesChatModel(moved))
        // The planner and the rest of the main provider are where they were.
        assertEquals(start.activeProvider, moved.activeProvider)
        assertEquals(start.selectedModels, moved.selectedModels)
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.mainRoute(moved))
        // His options for her stay his.
        assertEquals(start.personaChatExtraBody, moved.personaChatExtraBody)
    }

    @Test
    fun `the tap back puts her brain where it was, and a second tap forward keeps the first record`() {
        val moved = HerBrain.move(HerBrain.move(start))
        val back = HerBrain.moveBack(moved)
        assertEquals(start.personaChatProvider, back.personaChatProvider)
        assertEquals(start.personaChatModel, back.personaChatModel)
        assertEquals(start.personaChatModelProvider, back.personaChatModelProvider)
        assertEquals(start.personaChatSeesImages, back.personaChatSeesImages)
        assertEquals("", back.personaBrainBefore)
        assertEquals(RoutePrivacy.ENCRYPTED, RouteClassifier.personaRoute(back))
        // His trust is a switch of its own: going back leaves it as he set it.
        assertTrue(back.trustVenicePrivate)
        // Nothing kept, nothing changed.
        assertEquals(start, HerBrain.moveBack(start))
    }

    @Test
    fun `no tap without Venice to move to`() {
        val elsewhere = start.copy(customEndpoints = mapOf(BuildDefaults.PROVIDER to "http://192.168.1.20:11434/v1"))
        assertTrue(HerBrain.whyNotMove(elsewhere)!!.contains("is not pointed at https://api.venice.ai/api/v1"))
        assertEquals(elsewhere, HerBrain.move(elsewhere))
        val noKey = start.copy(apiKeys = emptyMap())
        assertTrue(HerBrain.whyNotMove(noKey)!!.contains("Enter your Venice key first"))
        assertEquals(noKey, HerBrain.move(noKey))
    }

    @Test
    fun `a model that hears gets her voice switch, and a probe that found her blind takes her eyes`() {
        val hearing = HerBrain.move(start).copy(personaChatModel = "xiaomi-mimo-v2-5", personaChatHearsAudio = true)
        assertTrue(PersonaEngine.soundReachesChatModel(hearing))
        assertTrue(PersonaEngine.imagesReachChatModel(hearing))
        // Venice lists a model as blind: no picture goes to it, whatever the switch says.
        val blind = hearing.copy(personaChatModel = "deepseek-v4-flash", trustVenicePrivate = true)
        assertTrue(SightProbe.brainBlind(blind))
        assertFalse(PersonaEngine.imagesReachChatModel(blind))
        assertFalse(PersonaEngine.soundReachesChatModel(blind))
        // The probe found the moved brain blind: the describer is used instead.
        val moved = HerBrain.move(start)
        val probed = SightProbe.withRecord(moved, SightProbe.Probe.BRAIN, SightProbe.Record(SightProbe.Result.NOT_SEEN, VenicePrivateTier.SEEING_BRAIN, 1L))
        assertFalse(PersonaEngine.imagesReachChatModel(probed))
        val seen = SightProbe.withRecord(moved, SightProbe.Probe.BRAIN, SightProbe.Record(SightProbe.Result.SEES, VenicePrivateTier.SEEING_BRAIN, 1L))
        assertTrue(PersonaEngine.imagesReachChatModel(seen))
        // A probe that could not be asked says nothing.
        val failed = SightProbe.withRecord(moved, SightProbe.Probe.BRAIN, SightProbe.Record(SightProbe.Result.FAILED, VenicePrivateTier.SEEING_BRAIN, 1L))
        assertTrue(PersonaEngine.imagesReachChatModel(failed))
    }

    @Test
    fun `the card says where her brain is and what Venice can read`() {
        assertTrue(HerBrain.routeLine(start).contains("end to end encrypted. That route carries text only"))
        assertTrue(HerBrain.routeLine(HerBrain.move(start)).contains("Venice's Private tier, trusted for her: Venice reads what it is sent to answer it and keeps nothing."))
        assertTrue(HerBrain.MOVE_LABEL.startsWith("Her own eyes: move her brain to deepseek-v4-1-flash-1017-uncensored"))
        assertTrue(HerBrain.MOVE_NOTE.contains("not end to end encrypted"))
        assertTrue(HerBrain.MOVE_NOTE.contains("One tap moves her back."))
    }

    @Test
    fun `a request of hers carries no more pictures than her model takes`() {
        val moved = HerBrain.move(start)
        assertEquals(10, PersonaEngine.picturesHerModelTakes(moved))
        assertEquals(1, PersonaEngine.picturesHerModelTakes(moved.copy(personaChatModel = "gemma-4-uncensored")))
        // A model Venice does not list: no limit is known here.
        assertEquals(Int.MAX_VALUE, PersonaEngine.picturesHerModelTakes(moved.copy(personaChatModel = "some-model-of-his")))
    }

    @Test
    fun `the move needs his Venice key for Venice, not a key typed for another host`() {
        val typedElsewhere = start.copy(apiKeyHosts = mapOf(BuildDefaults.PROVIDER to "openrouter.ai"))
        assertTrue(HerBrain.whyNotMove(typedElsewhere)!!.contains("Enter your Venice key first"))
        assertEquals(start, HerBrain.move(start.copy(apiKeys = emptyMap())).copy(apiKeys = start.apiKeys))
    }
}
