package com.opendroid.ai.core.llm.providers

import com.google.gson.Gson
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.CloudTimeout
import com.opendroid.ai.data.models.LLMConfig
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class OpenAiCompatExtrasTest {

    @Test
    fun `visible reasoning is removed and the answer kept`() {
        assertEquals("flashlight. ok", OpenAiCompatExtras.stripReasoning("<think>\nhe wants the light\n</think>\n\nflashlight. ok"))
        assertEquals("{\"type\":\"PLAN\"}", OpenAiCompatExtras.stripReasoning("<THINKING>{ maybe }</THINKING>{\"type\":\"PLAN\"}"))
        assertEquals("ok", OpenAiCompatExtras.stripReasoning("<think>a</think>\n<think>b</think>ok"))
    }

    @Test
    fun `only leading reasoning is removed, a tag inside the answer is the answer`() {
        for (text in listOf(
            "a <reasoning>x</reasoning>b",
            "{\"params\":{\"text\":\"wrap it in <think> tags like <think>this</think> ok\"}}",
            "<thinking> is the tag some models use"
        )) {
            assertEquals(text, OpenAiCompatExtras.stripReasoning(text))
        }
        assertEquals(
            "{\"text\":\"<think>kept</think>\"}",
            OpenAiCompatExtras.stripReasoning("<think>plan it</think>{\"text\":\"<think>kept</think>\"}")
        )
    }

    @Test
    fun `a reply cut off while still reasoning has no answer`() {
        assertEquals("", OpenAiCompatExtras.stripReasoning("<think>still working it out"))
        assertEquals("", OpenAiCompatExtras.stripReasoning("<think>\nstill working it out"))
        assertEquals("", OpenAiCompatExtras.stripReasoning("<think>one</think><think>\ntwo, cut off"))
    }

    @Test
    fun `ordinary text and markup are left exactly as they were`() {
        for (text in listOf("plain reply", "a < b and b > c", "<b>bold</b> stays", "{\"speech\":\"hi\"}", "")) {
            assertEquals(text, OpenAiCompatExtras.stripReasoning(text))
        }
    }

    @Test
    fun `extra options are added without changing number types`() {
        val body = mutableMapOf<String, Any>("model" to "m", "messages" to listOf<Any>(), "temperature" to 0.1f)
        OpenAiCompatExtras.mergeExtraBody(
            body,
            """{"reasoning_effort":"none","top_k":40,"venice_parameters":{"include_venice_system_prompt":false}}"""
        )
        val json = Gson().toJson(body)
        assertTrue(json, json.contains("\"reasoning_effort\":\"none\""))
        assertTrue(json, json.contains("\"top_k\":40"))
        assertTrue(json, json.contains("\"venice_parameters\":{\"include_venice_system_prompt\":false}"))
    }

    @Test
    fun `the app's own keys cannot be replaced and bad input is ignored`() {
        val body = mutableMapOf<String, Any>("model" to "m", "messages" to listOf("kept"))
        OpenAiCompatExtras.mergeExtraBody(body, """{"model":"other","messages":[],"stop":["x"]}""")
        assertEquals("m", body["model"])
        assertEquals(listOf("kept"), body["messages"])
        assertTrue(body.containsKey("stop"))

        // A reply the app could not parse, or a plan that is no longer JSON, is never an option.
        val shaped = mutableMapOf<String, Any>("model" to "m")
        OpenAiCompatExtras.mergeExtraBody(shaped, """{"stream":true,"response_format":{"type":"text"}}""")
        OpenAiCompatExtras.mergeExtraBody(shaped, null, """{"stream":true,"response_format":{"type":"text"}}""")
        assertEquals(mapOf<String, Any>("model" to "m"), shaped)

        val untouched = mutableMapOf<String, Any>("model" to "m")
        for (bad in listOf(null, "", "   ", "not json", "[1,2]", "{\"open\": ")) {
            OpenAiCompatExtras.mergeExtraBody(untouched, bad)
        }
        assertEquals(mapOf<String, Any>("model" to "m"), untouched)
    }

    @Test
    fun `a provider's stored options cannot change the planner's sampling, one request's options can`() {
        val planner = mutableMapOf<String, Any>("temperature" to 0.1f, "max_tokens" to 1500)
        OpenAiCompatExtras.mergeExtraBody(planner, """{"temperature":0.9,"max_tokens":50,"top_p":0.95}""")
        assertEquals(0.1f, planner["temperature"])
        assertEquals(1500, planner["max_tokens"])
        assertTrue(planner.containsKey("top_p"))

        val herReply = mutableMapOf<String, Any>("temperature" to 0.8f, "max_tokens" to 600)
        OpenAiCompatExtras.mergeExtraBody(herReply, """{"top_p":0.5}""", """{"temperature":1.1,"top_k":40}""")
        assertEquals(1.1, (herReply["temperature"] as com.google.gson.JsonElement).asDouble, 0.0001)
        assertTrue(herReply.containsKey("top_k"))
        // This request's options are laid over the stored ones: what they do not name stays.
        assertTrue(herReply.containsKey("top_p"))

        // A call of hers that chose its own temperature and length keeps them.
        val notebook = mutableMapOf<String, Any>("temperature" to 0.2f, "max_tokens" to 240)
        OpenAiCompatExtras.mergeExtraBody(
            notebook, null, """{"temperature":1.1,"max_tokens":900,"top_k":40}""", requestKeepsOwnSampling = true
        )
        assertEquals(0.2f, notebook["temperature"])
        assertEquals(240, notebook["max_tokens"])
        assertTrue(notebook.containsKey("top_k"))
    }

    @Test
    fun `the token limit is one setting under either of its names`() {
        // Named the other way for her replies: the app's own spelling gives way, so that
        // the request never carries two limits.
        val reply = mutableMapOf<String, Any>("temperature" to 0.8f, "max_tokens" to 1200)
        OpenAiCompatExtras.mergeExtraBody(reply, null, """{"max_completion_tokens":3000}""")
        assertFalse(reply.containsKey("max_tokens"))
        assertEquals(3000, (reply["max_completion_tokens"] as com.google.gson.JsonElement).asInt)

        // Both given: the one named last stands alone.
        val both = mutableMapOf<String, Any>("max_tokens" to 1200)
        OpenAiCompatExtras.mergeExtraBody(both, null, """{"max_completion_tokens":3000,"max_tokens":900}""")
        assertFalse(both.containsKey("max_completion_tokens"))
        assertEquals(900, (both["max_tokens"] as com.google.gson.JsonElement).asInt)

        // A call of hers that chose its own length keeps it under either name.
        val notebook = mutableMapOf<String, Any>("temperature" to 0.2f, "max_tokens" to 240)
        OpenAiCompatExtras.mergeExtraBody(
            notebook, null, """{"max_completion_tokens":3000,"top_k":40}""", requestKeepsOwnSampling = true
        )
        assertEquals(240, notebook["max_tokens"])
        assertFalse("the pass would follow the larger limit", notebook.containsKey("max_completion_tokens"))
        assertTrue(notebook.containsKey("top_k"))

        // And a provider's stored options change the limit of no call, under either name.
        val planner = mutableMapOf<String, Any>("temperature" to 0.2f, "max_tokens" to 1500)
        OpenAiCompatExtras.mergeExtraBody(planner, """{"max_completion_tokens":50,"max_tokens":60}""")
        assertEquals(1500, planner["max_tokens"])
        assertFalse(planner.containsKey("max_completion_tokens"))
    }

    private val venice = "https://api.venice.ai/api/v1"

    private fun merged(provider: String?, request: String?, baseUrl: String? = venice): com.google.gson.JsonObject {
        val body = mutableMapOf<String, Any>("model" to "m", "temperature" to 0.8f, "max_tokens" to 600)
        OpenAiCompatExtras.mergeExtraBody(body, provider, request, baseUrl = baseUrl)
        return com.google.gson.JsonParser.parseString(Gson().toJson(body)).asJsonObject
    }

    @Test
    fun `a request to Venice leaves Venice's own system prompt out without anything being typed`() {
        for (url in listOf(venice, "https://venice.ai/api/v1", "HTTPS://API.VENICE.AI/api/v1/", "https://eu.api.venice.ai/v1")) {
            val body = merged(null, null, url)
            assertFalse(url, body.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        }
        for (url in listOf(
            "https://openrouter.ai/api/v1", "http://192.168.1.20:8080/v1", "https://venice.ai.example.com/v1",
            "https://notvenice.ai/v1", "", "not a url", null
        )) {
            assertFalse("$url", merged(null, null, url).has("venice_parameters"))
        }
    }

    @Test
    fun `the three layers add up under venice_parameters and a later layer wins key by key`() {
        val provider = """{"venice_parameters":{"disable_thinking":true},"reasoning_effort":"none","top_p":0.9}"""
        val request = """{"venice_parameters":{"strip_thinking_response":true},"top_p":0.5,"temperature":1.0}"""

        val body = merged(provider, request)

        val veniceParameters = body.getAsJsonObject("venice_parameters")
        assertEquals(
            setOf("include_venice_system_prompt", "disable_thinking", "strip_thinking_response"),
            veniceParameters.keySet()
        )
        assertFalse(veniceParameters.get("include_venice_system_prompt").asBoolean)
        assertEquals("none", body.get("reasoning_effort").asString)
        assertEquals(0.5, body.get("top_p").asDouble, 1e-9)
        assertEquals(1.0, body.get("temperature").asDouble, 1e-9)
    }

    @Test
    fun `the owner can still switch Venice's system prompt back on, for the provider or for her replies`() {
        val on = """{"venice_parameters":{"include_venice_system_prompt":true}}"""
        assertTrue(merged(on, null).getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        assertTrue(merged(null, on).getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        // The request's word is the last one.
        val off = """{"venice_parameters":{"include_venice_system_prompt":false}}"""
        assertFalse(merged(on, off).getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
    }

    @Test
    fun `a per-request line that is not valid JSON costs only itself`() {
        val provider = """{"venice_parameters":{"disable_thinking":true},"reasoning_effort":"none"}"""
        for (typo in listOf("{\"temperature\": 1.0", "{\"open\": ", "[1,2]", "not json")) {
            val body = merged(provider, typo)
            assertEquals(typo, "none", body.get("reasoning_effort").asString)
            val veniceParameters = body.getAsJsonObject("venice_parameters")
            assertTrue(typo, veniceParameters.get("disable_thinking").asBoolean)
            assertFalse(typo, veniceParameters.get("include_venice_system_prompt").asBoolean)
            assertEquals(typo, 0.8, body.get("temperature").asDouble, 1e-6)
        }
        // And a provider line that does not parse leaves the defaults and the request's own.
        val body = merged("{oops", """{"top_k":40}""")
        assertEquals(40, body.get("top_k").asInt)
        assertFalse(body.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
    }

    @Test
    fun `reserved keys stay reserved in every layer`() {
        val body = merged(
            """{"model":"other","messages":[],"stream":true,"stream_options":{"include_usage":false},"response_format":{"type":"text"}}""",
            """{"model":"third","stream":true,"stream_options":{"include_usage":false},"messages":[{"role":"user","content":"x"}]}"""
        )
        assertEquals("m", body.get("model").asString)
        assertFalse(body.has("messages"))
        assertFalse(body.has("stream"))
        assertFalse(body.has("stream_options"))
        assertFalse(body.has("response_format"))
    }

    @Test
    fun `her calls to Venice carry her stream id, and the longer cache only once he chose it`() {
        val venice = "https://api.venice.ai/api/v1"
        assertEquals(mapOf("prompt_cache_key" to "her-abc"), OpenAiCompatExtras.promptCacheFields(venice, persona = true, streamId = "her-abc", extended = false))
        assertEquals(
            mapOf("prompt_cache_key" to "her-abc", "prompt_cache_retention" to "extended"),
            OpenAiCompatExtras.promptCacheFields(venice, persona = true, streamId = "her-abc", extended = true)
        )
        // Not hers, not at Venice, or no id: nothing.
        assertEquals(emptyMap<String, Any>(), OpenAiCompatExtras.promptCacheFields(venice, persona = false, streamId = "her-abc", extended = true))
        assertEquals(emptyMap<String, Any>(), OpenAiCompatExtras.promptCacheFields("https://api.openai.com/v1", persona = true, streamId = "her-abc", extended = true))
        assertEquals(emptyMap<String, Any>(), OpenAiCompatExtras.promptCacheFields("http://127.0.0.1:8080/v1", persona = true, streamId = "her-abc", extended = true))
        assertEquals(emptyMap<String, Any>(), OpenAiCompatExtras.promptCacheFields(venice, persona = true, streamId = " ", extended = true))
        // His decision 7 is off until he makes it.
        assertFalse(LLMConfig().personaPromptCacheExtended)
    }

    @Test
    fun `the longer cache is asked for on her own time with text alone, once he chose it`() {
        val moment = LLMRequest(
            systemPrompt = "her prompt",
            messages = listOf(ChatMessage("1", "a moment of your own", ChatMessage.Sender.USER)),
            persona = true,
            ownMoment = true
        )
        assertTrue(OpenAiCompatExtras.keepsLonger(moment, chosen = true))
        assertFalse(OpenAiCompatExtras.keepsLonger(moment, chosen = false))
        // Her reply to him, and a call that is not hers.
        assertFalse(OpenAiCompatExtras.keepsLonger(moment.copy(ownMoment = false), chosen = true))
        assertFalse(OpenAiCompatExtras.keepsLonger(moment.copy(persona = false), chosen = true))
        // A picture, more pictures or a sound on any turn.
        fun on(change: (ChatMessage) -> ChatMessage) = moment.copy(messages = moment.messages + change(ChatMessage("2", "", ChatMessage.Sender.USER)))
        assertFalse(OpenAiCompatExtras.keepsLonger(on { it.copy(imageBase64 = "aGk=") }, chosen = true))
        assertFalse(OpenAiCompatExtras.keepsLonger(on { it.copy(moreImagesBase64 = listOf("aGk=")) }, chosen = true))
        assertFalse(OpenAiCompatExtras.keepsLonger(on { it.copy(audioBase64 = "aGk=") }, chosen = true))
    }

    @Test
    fun `a plain value where an object stands is a slip and does not bring Venice's own system prompt back`() {
        // In the provider's options or in hers, a null, a word, a list: the default stays.
        for (slip in listOf("null", "\"off\"", "\"disable_thinking\"", "[]", "true", "0")) {
            val typed = """{"venice_parameters":$slip,"top_k":40}"""
            for (body in listOf(merged(typed, null), merged(null, typed), merged(typed, typed))) {
                val veniceParameters = body.getAsJsonObject("venice_parameters")
                assertFalse(slip, veniceParameters.get("include_venice_system_prompt").asBoolean)
                // The slip costs only itself.
                assertEquals(slip, 40, body.get("top_k").asInt)
            }
        }
        // An object set in the provider's options is not emptied by a slip in hers either.
        val kept = merged("""{"venice_parameters":{"disable_thinking":true}}""", """{"venice_parameters":null}""")
        assertTrue(kept.getAsJsonObject("venice_parameters").get("disable_thinking").asBoolean)
        assertFalse(kept.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        // The same one level down: a null written for the entry itself. A null is not
        // sent, so it would only take the entry away and leave the host to its default.
        val inner = """{"venice_parameters":{"include_venice_system_prompt":null,"strip_thinking_response":true},"top_k":40}"""
        for (body in listOf(merged(inner, null), merged(null, inner), merged(inner, inner))) {
            val veniceParameters = body.getAsJsonObject("venice_parameters")
            assertTrue(veniceParameters.toString(), veniceParameters.has("include_venice_system_prompt"))
            assertFalse(veniceParameters.get("include_venice_system_prompt").asBoolean)
            // The entries beside it are taken as they were typed.
            assertTrue(veniceParameters.get("strip_thinking_response").asBoolean)
            assertEquals(40, body.get("top_k").asInt)
        }
        val keptBelow = merged("""{"venice_parameters":{"disable_thinking":true}}""", """{"venice_parameters":{"disable_thinking":null}}""")
        assertTrue(keptBelow.getAsJsonObject("venice_parameters").get("disable_thinking").asBoolean)
        // Switching it back on is still his to do, said as what it is.
        val on = merged("""{"venice_parameters":{"include_venice_system_prompt":true}}""", null)
        assertTrue(on.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        // Where nothing stands under the key, a plain value is sent as it was typed.
        assertEquals("off", merged("""{"venice_parameters":"off"}""", null, "https://openrouter.ai/api/v1").get("venice_parameters").asString)
        assertEquals("none", merged("""{"reasoning_effort":"none"}""", null).get("reasoning_effort").asString)
    }

    @Test
    fun `a closing reasoning tag with no opening one takes everything before it`() {
        assertEquals("flashlight. ok", OpenAiCompatExtras.stripReasoning("he wants the light\n</think>\n\nflashlight. ok"))
        assertEquals("{\"type\":\"PLAN\"}", OpenAiCompatExtras.stripReasoning("thinking it over...</THINKING>{\"type\":\"PLAN\"}"))
        assertEquals("ok", OpenAiCompatExtras.stripReasoning("a\n</reasoning>\n<think>b</think>ok"))
        // Nothing after the tag: the reply held no answer.
        assertEquals("", OpenAiCompatExtras.stripReasoning("still working it out</think>"))
        // A closing tag that has its opening tag is the ordinary case, wherever it stands.
        assertEquals("a <think>x</think> b", OpenAiCompatExtras.stripReasoning("a <think>x</think> b"))
        // The tag set off the way a template sets it off: at the start of a line, too.
        assertEquals("flashlight. ok", OpenAiCompatExtras.stripReasoning("he wants the light\n</think>flashlight. ok"))
        assertEquals("flashlight. ok", OpenAiCompatExtras.stripReasoning("he wants the light </think>  \r\nflashlight. ok"))
    }

    @Test
    fun `a closing reasoning tag inside a sentence is part of the reply and nothing in front of it is lost`() {
        for (reply in listOf(
            "your model is fine. the template is not. thats the </think> thing it leaks. ignore it.",
            "it prints </think> after every answer",
            "the tag is </think>, the rest is the answer",
            "ask it why it says </think>. it wont know",
            "three lines.\nthe second one has </think> in it, see.\nthe third does not",
            "the </reasoning> one is the same joke"
        )) {
            assertEquals(reply, OpenAiCompatExtras.stripReasoning(reply))
        }
    }

    @Test
    fun `the start of a reply is recognised as reasoning only by a whole opening tag`() {
        assertTrue(OpenAiCompatExtras.startsWithReasoning("<think>"))
        assertTrue(OpenAiCompatExtras.startsWithReasoning("\n <Reasoning>so"))
        assertFalse(OpenAiCompatExtras.startsWithReasoning("<thi"))
        assertFalse(OpenAiCompatExtras.startsWithReasoning("mm <think>"))
        assertFalse(OpenAiCompatExtras.startsWithReasoning("<b>bold</b>"))
    }

    @Test
    fun `the settings field accepts blank or an object only`() {
        assertTrue(OpenAiCompatExtras.isValidExtraBody(""))
        assertTrue(OpenAiCompatExtras.isValidExtraBody(null))
        assertTrue(OpenAiCompatExtras.isValidExtraBody("{\"a\":1}"))
        assertFalse(OpenAiCompatExtras.isValidExtraBody("[1]"))
        assertFalse(OpenAiCompatExtras.isValidExtraBody("{a"))
    }

    @Test
    fun `read and write timeouts follow the setting while connect keeps the shared limit`() {
        val shared = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
        val tuned = OpenAiCompatExtras.httpClientFor(shared, LLMConfig(cloudTimeoutSeconds = 90))
        assertEquals(90_000, tuned.readTimeoutMillis)
        assertEquals(90_000, tuned.writeTimeoutMillis)
        assertEquals(shared.connectTimeoutMillis, tuned.connectTimeoutMillis)

        assertEquals(CloudTimeout.DEFAULT_SECONDS * 1000, OpenAiCompatExtras.httpClientFor(shared, LLMConfig()).readTimeoutMillis)
        assertEquals(15_000, OpenAiCompatExtras.httpClientFor(shared, LLMConfig(cloudTimeoutSeconds = 1)).readTimeoutMillis)
        assertEquals(300_000, OpenAiCompatExtras.httpClientFor(shared, LLMConfig(cloudTimeoutSeconds = 9_999)).readTimeoutMillis)

        // The shared client's connections unless a pool of its own is given.
        assertTrue(OpenAiCompatExtras.httpClientFor(shared, LLMConfig()).connectionPool === shared.connectionPool)
        val own = okhttp3.ConnectionPool()
        assertTrue(OpenAiCompatExtras.httpClientFor(shared, LLMConfig(), own).connectionPool === own)
    }
}
