package com.opendroid.ai.core.life.eyes

import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.persona.HerBrain
import com.opendroid.ai.data.models.BuildDefaults
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference

/**
 * The in-app probes: one test picture made by the app and one fixed question, and nothing
 * else; what each answer says; what is kept; that a picture is never sent on a route that is
 * called encrypted (Venice documents no encrypted picture part); and that TEE-only mode is
 * asked in the clear and recorded as that.
 */
class SightProbeTest {

    private val settings = AtomicReference(
        HerBrain.move(
            BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "his-venice-key"), wakePhrases = "hey Ren SENTINEL")
        )
    )
    private val asked = CopyOnWriteArrayList<LLMRequest>()
    private val posted = CopyOnWriteArrayList<Triple<String, String, String>>()
    private var reply: () -> String = { "Red and blue." }
    private var postAnswer: Pair<Int, String> = 200 to """{"choices":[{"message":{"content":"red, blue"}}]}"""

    private fun prober() = SightProber(
        settings = { settings.get() },
        save = { update -> settings.set(update(settings.get())) },
        complete = { _, request ->
            asked += request
            LLMResponse(reply(), 10, "m", "p", 1L)
        },
        post = { url, key, body ->
            posted += Triple(url, key, body)
            postAnswer
        },
        clock = { 77L }
    )

    @Test
    fun `the test picture is a real small JPEG made by the app`() {
        val bytes = Base64.getDecoder().decode(SightProbe.TEST_JPEG)
        assertEquals(0xFF.toByte(), bytes[0])
        assertEquals(0xD8.toByte(), bytes[1])
        assertTrue(bytes.size in 200..4000)
    }

    @Test
    fun `the probe of her brain is the test picture and one question on her route, and its answer is kept`() = runBlocking {
        val record = prober().probeBrain()!!
        assertEquals(SightProbe.Result.SEES, record.result)
        assertEquals(VenicePrivateTier.SEEING_BRAIN, record.model)
        val request = asked.single()
        assertEquals(SightProbe.SYSTEM, request.systemPrompt)
        assertEquals(SightProbe.QUESTION, request.messages.single().text)
        assertEquals(SightProbe.TEST_JPEG, request.messages.single().imageBase64)
        assertEquals(VenicePrivateTier.SEEING_BRAIN, request.modelOverride)
        assertFalse((request.systemPrompt + request.messages.single().text).contains("Ren"))
        assertEquals(record, SightProbe.recorded(settings.get(), SightProbe.Probe.BRAIN))
        assertFalse(SightProbe.brainBlind(settings.get()))
        assertTrue(SightProbe.lines(settings.get()).first().contains("took the test picture and named its colours"))
    }

    @Test
    fun `on an end to end encrypted route there is no probe of her brain, no call and nothing kept`() = runBlocking {
        settings.set(BuildDefaults.fresh().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "his-venice-key")))
        assertFalse(SightProber.brainProbeMeansSomething(settings.get()))
        assertNull(prober().probeBrain())
        assertTrue(asked.isEmpty())
        assertNull(SightProbe.recorded(settings.get(), SightProbe.Probe.BRAIN))
        assertFalse(SightProbe.brainBlind(settings.get()))
        // Once her brain is moved to a route that carries pictures, the probe goes.
        assertTrue(SightProber.brainProbeMeansSomething(HerBrain.move(settings.get())))
    }

    @Test
    fun `an answer that names no colour, or a picture turned down, marks her brain blind`() = runBlocking {
        reply = { "I'm not able to see images." }
        assertEquals(SightProbe.Result.NOT_SEEN, prober().probeBrain()!!.result)
        assertTrue(SightProbe.brainBlind(settings.get()))
        assertEquals(SightProbe.Result.REFUSED, SightProbe.judgeFailure(400, """{"error":"This model does not support image input"}"""))
        assertEquals(SightProbe.Result.FAILED, SightProbe.judgeFailure(500, "image"))
        assertEquals(SightProbe.Result.FAILED, SightProbe.judgeFailure(401, "bad key"))
        assertEquals(SightProbe.Result.SEES, SightProbe.judge("<think>hmm</think>赤と青"))
        // Another model is another key: a probe of one says nothing of the next.
        val other = settings.get().copy(personaChatModel = "qwen-3-8-27b")
        assertNull(SightProbe.recorded(other, SightProbe.Probe.BRAIN))
        assertFalse(SightProbe.brainBlind(other))
    }

    @Test
    fun `no picture goes encrypted, since Venice documents no encrypted picture part, and TEE-only mode is asked in the clear`() = runBlocking {
        val model = VenicePrivateTier.E2EE_SEEING.first()
        val (e2ee, tee) = prober().probeEncrypted(model)
        assertEquals(SightProbe.Result.NOT_DOCUMENTED, e2ee.result)
        assertEquals(SightProbe.Result.SEES, tee!!.result)
        assertEquals(200, tee.code)
        // One request only, the TEE-only one: to Venice, with his key, in the clear, saying so.
        val (url, key, body) = posted.single()
        assertEquals("https://api.venice.ai/api/v1/chat/completions", url)
        assertEquals("his-venice-key", key)
        val json = JsonParser.parseString(body).asJsonObject
        assertEquals(model, json.get("model").asString)
        assertEquals(false, json.getAsJsonObject("venice_parameters").get("enable_e2ee").asBoolean)
        val messages = json.getAsJsonArray("messages")
        assertEquals(2, messages.size())
        assertEquals(SightProbe.SYSTEM, messages[0].asJsonObject.get("content").asString)
        val parts = messages[1].asJsonObject.getAsJsonArray("content")
        assertEquals(SightProbe.QUESTION, parts[0].asJsonObject.get("text").asString)
        assertEquals("data:image/jpeg;base64," + SightProbe.TEST_JPEG, parts[1].asJsonObject.getAsJsonObject("image_url").get("url").asString)
        assertFalse(body.contains("Ren"))
        // Her own route is not touched by it.
        assertTrue(asked.isEmpty())
        val lines = SightProbe.lines(settings.get(), model)
        assertTrue(lines.any { it.contains("A picture end to end encrypted to $model was not sent: Venice documents no encrypted picture part") })
        assertTrue(lines.any { it.contains("in TEE-only mode (readable by Venice, run in an enclave, not end to end encrypted) took the test picture") })
    }

    @Test
    fun `on his own hardware, or without a key, nothing is posted`() = runBlocking {
        settings.set(settings.get().copy(routePolicy = RoutePolicy.OWN_HARDWARE))
        assertNull(prober().probeEncrypted().second)
        settings.set(settings.get().copy(routePolicy = RoutePolicy.ENCRYPTED, apiKeys = emptyMap()))
        assertNull(prober().probeEncrypted().second)
        assertTrue(posted.isEmpty())
        postAnswer = 400 to """{"error":"Encrypted field is not valid hex"}"""
        settings.set(settings.get().copy(apiKeys = mapOf(BuildDefaults.PROVIDER to "k")))
        assertEquals(SightProbe.Result.FAILED, prober().probeEncrypted().second!!.result)
        postAnswer = 400 to """{"error":"Vision is not supported for this model"}"""
        assertEquals(SightProbe.Result.REFUSED, prober().probeEncrypted().second!!.result)
    }

    @Test
    fun `his key goes to Venice only while his Venice provider points there and the key was typed for it`() = runBlocking {
        // Pointed at another service: nothing is posted, and its key does not travel to Venice.
        val elsewhere = settings.get().copy(customEndpoints = mapOf(BuildDefaults.PROVIDER to "https://openrouter.ai/api/v1"))
        settings.set(elsewhere)
        assertNull(prober().probeEncrypted().second)
        assertNull(VenicePrivateTier.keyOf(elsewhere))
        // Pointed at Venice, but the key was typed for another host: not sent.
        val typedElsewhere = elsewhere.copy(
            customEndpoints = mapOf(BuildDefaults.PROVIDER to BuildDefaults.ENDPOINT),
            apiKeyHosts = mapOf(BuildDefaults.PROVIDER to "openrouter.ai")
        )
        settings.set(typedElsewhere)
        assertNull(prober().probeEncrypted().second)
        assertNull(VenicePrivateTier.keyOf(typedElsewhere))
        // Over plain http: not sent.
        assertNull(VenicePrivateTier.keyOf(typedElsewhere.copy(customEndpoints = mapOf(BuildDefaults.PROVIDER to "http://api.venice.ai/api/v1"), apiKeyHosts = emptyMap())))
        assertTrue(posted.isEmpty())
        // Tied to Venice: sent.
        settings.set(typedElsewhere.copy(apiKeyHosts = mapOf(BuildDefaults.PROVIDER to VenicePrivateTier.HOST)))
        assertEquals("his-venice-key", VenicePrivateTier.keyOf(settings.get()))
        assertEquals(SightProbe.Result.SEES, prober().probeEncrypted().second!!.result)
        assertEquals("his-venice-key", posted.single().second)
    }

    @Test
    fun `the TEE-only probe goes in the clear only where his privacy setting lets a request reach Venice readable`() = runBlocking {
        settings.set(settings.get().copy(routePolicy = RoutePolicy.ENCRYPTED, trustVenicePrivate = false))
        assertNull(prober().probeEncrypted().second)
        assertTrue(posted.isEmpty())
        settings.set(settings.get().copy(routePolicy = RoutePolicy.ENCRYPTED, trustVenicePrivate = true))
        assertTrue(prober().probeEncrypted().second != null)
        settings.set(settings.get().copy(routePolicy = RoutePolicy.ANY, trustVenicePrivate = false))
        assertTrue(prober().probeEncrypted().second != null)
        assertEquals(2, posted.size)
    }

    @Test
    fun `a brain probe is kept under the model it probed, even when her model changed while it was out`() = runBlocking {
        val probed = settings.get()
        reply = {
            // He picks another model while the probe is out.
            settings.set(settings.get().copy(personaChatModel = "qwen-3-8-27b"))
            "I cannot see pictures."
        }
        assertEquals(SightProbe.Result.NOT_SEEN, prober().probeBrain()!!.result)
        assertNull(SightProbe.recorded(settings.get(), SightProbe.Probe.BRAIN))
        assertFalse(SightProbe.brainBlind(settings.get()))
        assertEquals(SightProbe.Result.NOT_SEEN, SightProbe.recorded(probed.copy(sightProbes = settings.get().sightProbes), SightProbe.Probe.BRAIN)!!.result)
    }

    @Test
    fun `a record is kept as a few words and read back`() {
        val record = SightProbe.Record(SightProbe.Result.REFUSED, "m", 5L, 400)
        assertEquals("REFUSED;m;5;400", SightProbe.encode(record))
        assertEquals(record, SightProbe.decode(SightProbe.encode(record)))
        assertNull(SightProbe.decode("nonsense"))
        assertNull(SightProbe.decode("SEES;m;notatime"))
        assertTrue(SightProbe.lines(LLMConfig()).single().contains("has not been probed with a test picture yet"))
    }
}
