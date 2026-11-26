package com.opendroid.ai.core.llm.providers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderRequestConfig
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.repository.SettingsRepository
import com.opendroid.ai.di.AppModule
import java.net.InetAddress
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [OllamaProvider] against a real socket, plus the per-call client that carries the
 * user-set timeout (issue 61: cold local model loads outlast 15 seconds).
 */
class OllamaProviderNetworkTest {

    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }

    // What the stand-in says of a model when it is asked (`/api/show`). Null: it does not know it.
    private var shown: String? = null
    private var showsAsked = 0

    // Set while the stand-in cannot answer that question at all: the status it gives instead.
    private var showFailsWith: Int? = null
    private val chatAnswers = java.util.concurrent.LinkedBlockingQueue<MockResponse>()

    init {
        server.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse =
                if (request.target == "/api/show") {
                    showsAsked++
                    showFailsWith?.let { MockResponse.Builder().code(it).body("""{"error":"not now"}""").build() }
                        ?: shown?.let { ok(it) }
                        ?: MockResponse.Builder().code(404).body("""{"error":"model not found"}""").build()
                } else {
                    chatAnswers.poll() ?: MockResponse.Builder().code(500).body("""{"error":"no answer was queued"}""").build()
                }
        }
    }

    private fun enqueue(response: MockResponse) {
        chatAnswers += response
    }

    /** The next chat request the stand-in received; a question about a model is not one. */
    private fun takeChat(): mockwebserver3.RecordedRequest {
        while (true) {
            val request = server.takeRequest()
            if (request.target != "/api/show") return request
        }
    }
    private val sharedClient = AppModule.provideOkHttpClient()
    private val provider = OllamaProvider(sharedClient, newSettingsRepository())

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `read and write timeouts follow the setting while connect keeps the shared limit`() {
        val client = provider.httpClientFor(LLMConfig(ollamaTimeoutSeconds = 300))
        assertEquals("read timeout", 300_000, client.readTimeoutMillis)
        assertEquals("write timeout", 300_000, client.writeTimeoutMillis)
        assertEquals("connect timeout", sharedClient.connectTimeoutMillis, client.connectTimeoutMillis)
    }

    @Test
    fun `the default config waits 120 seconds and out-of-range values are clamped`() {
        assertEquals(120_000, provider.httpClientFor(LLMConfig()).readTimeoutMillis)
        assertEquals(15_000, provider.httpClientFor(LLMConfig(ollamaTimeoutSeconds = 1)).readTimeoutMillis)
        assertEquals(600_000, provider.httpClientFor(LLMConfig(ollamaTimeoutSeconds = 9_999)).readTimeoutMillis)
    }

    @Test
    fun `a successful chat completion is parsed`() = runBlocking {
        enqueue(
            MockResponse.Builder()
                .code(200)
                .setHeader("Content-Type", "application/json")
                .body("""{"message":{"content":"pong"},"prompt_eval_count":3,"eval_count":4}""")
                .build()
        )

        val response = provider.complete(
            LLMRequest(
                systemPrompt = "you are a test",
                messages = listOf(ChatMessage("1", "ping", ChatMessage.Sender.USER)),
                model = "gemma3:4b",
                providerConfig = ProviderRequestConfig(apiKey = "", endpoint = server.url("/").toString())
            )
        )

        assertEquals("pong", response.content)
        assertEquals(7, response.tokensUsed)
        assertEquals("/api/chat", takeChat().target)
    }

    @Test
    fun `an image goes beside the text the way Ollama's own interface takes one`() = runBlocking {
        enqueue(ok())

        provider.complete(
            request().copy(
                messages = listOf(
                    ChatMessage("1", "what is on this", ChatMessage.Sender.USER, imageBase64 = "aW1hZ2U="),
                    ChatMessage("2", "a harbour", ChatMessage.Sender.AGENT, imageBase64 = "bm90LXNlbnQ="),
                    ChatMessage("3", "and now", ChatMessage.Sender.USER)
                )
            )
        )

        val messages = sentBody().getAsJsonArray("messages")
        assertEquals(4, messages.size())
        assertEquals("system", messages[0].asJsonObject.get("role").asString)
        val withImage = messages[1].asJsonObject
        // The text stays one plain string: a list of parts is the OpenAI shape, which fails here.
        assertTrue(withImage.get("content").isJsonPrimitive)
        assertEquals("what is on this", withImage.get("content").asString)
        // Base64 as it is, with no "data:" prefix.
        assertEquals(listOf("aW1hZ2U="), withImage.getAsJsonArray("images").map { it.asString })
        // Only a message of his carries one, and a message without one has no such field.
        assertFalse(messages[2].asJsonObject.has("images"))
        assertFalse(messages[3].asJsonObject.has("images"))
    }

    private fun ok(body: String = """{"message":{"content":"pong"},"done_reason":"stop"}""") =
        MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()

    private fun request(systemPrompt: String = "you are a test", persona: Boolean = false) = LLMRequest(
        systemPrompt = systemPrompt,
        messages = listOf(ChatMessage("1", "ping", ChatMessage.Sender.USER)),
        model = "gemma3:4b",
        maxTokens = 600,
        providerConfig = ProviderRequestConfig(apiKey = "", endpoint = server.url("/").toString()),
        persona = persona
    )

    private fun sentBody() = com.google.gson.JsonParser.parseString(takeChat().body?.utf8().orEmpty()).asJsonObject

    @Test
    fun `the context is asked for by the size of the prompt, never under the least and never over the most`() = runBlocking {
        enqueue(ok())
        provider.complete(request())
        assertEquals(OllamaProvider.MIN_CONTEXT, sentBody().getAsJsonObject("options").get("num_ctx").asInt)

        // About the size of her card, her notes and a few pages of her files.
        val long = "she keeps a notebook. ".repeat(1600)
        val needed = OllamaProvider.contextNeeded(request(long))
        assertTrue("$needed", needed in (OllamaProvider.MIN_CONTEXT + 1) until OllamaProvider.MAX_CONTEXT)
        enqueue(ok())
        provider.complete(request(long, persona = true))
        val asked = sentBody().getAsJsonObject("options").get("num_ctx").asInt
        assertTrue("$asked holds $needed", asked >= needed)
        assertTrue("one of the fixed steps", asked in OllamaProvider.CONTEXT_STEPS)

        assertEquals(OllamaProvider.MAX_CONTEXT, OllamaProvider.contextSize(1_000_000))
        assertEquals(OllamaProvider.MIN_CONTEXT, OllamaProvider.contextSize(1))
        assertEquals(OllamaProvider.MIN_CONTEXT, OllamaProvider.contextSize(8192))
        assertEquals(16384, OllamaProvider.contextSize(8193))
        assertEquals(16384, OllamaProvider.contextSize(16384))
        assertEquals(OllamaProvider.MAX_CONTEXT, OllamaProvider.contextSize(16385))
    }

    @Test
    fun `the context asked for a model never goes back down, so the model is not loaded again on every turn`() = runBlocking {
        fun askedContext() = sentBody().getAsJsonObject("options").get("num_ctx").asInt
        val long = "she keeps a notebook. ".repeat(1600)

        // The planner's short prompt, her long one, and the planner's again.
        enqueue(ok())
        provider.complete(request())
        assertEquals(OllamaProvider.MIN_CONTEXT, askedContext())

        enqueue(ok())
        provider.complete(request(long, persona = true))
        val grown = askedContext()
        assertTrue("$grown", grown > OllamaProvider.MIN_CONTEXT)

        repeat(2) {
            enqueue(ok())
            provider.complete(request())
            assertEquals("a short prompt after a long one asks for the same size", grown, askedContext())
        }

        // Another model on the same server starts from its own size.
        enqueue(ok())
        provider.complete(request().copy(model = "qwen3:8b"))
        assertEquals(OllamaProvider.MIN_CONTEXT, askedContext())

        // A size the owner set for her replies is sent as it is. The model then runs with
        // it, so the planner's next call on that model asks for the same and not for less.
        enqueue(ok())
        provider.complete(request().copy(model = "qwen3:8b", extraBodyOverride = """{"num_ctx":30000}"""))
        assertEquals(30000, askedContext())
        enqueue(ok())
        provider.complete(request().copy(model = "qwen3:8b"))
        assertEquals(30000, askedContext())
    }

    @Test
    fun `a prompt of hers that will not go in whole is not sent, a stock one is sent as before`() {
        val huge = "she keeps a notebook. ".repeat(6000)
        assertTrue(OllamaProvider.contextNeeded(request(huge)) > OllamaProvider.MAX_CONTEXT)

        val failure = org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(huge, persona = true)) }
        }
        assertEquals(com.opendroid.ai.core.llm.error.LLMError.PromptTooLarge, failure.error)
        assertEquals("nothing was sent", 0, server.requestCount)

        // What was refused leaves no mark: the next short prompt asks for the least, not the most.
        enqueue(ok())
        runBlocking { provider.complete(request()) }
        assertEquals(OllamaProvider.MIN_CONTEXT, sentBody().getAsJsonObject("options").get("num_ctx").asInt)

        enqueue(ok())
        runBlocking { provider.complete(request(huge)) }
        assertEquals(OllamaProvider.MAX_CONTEXT, sentBody().getAsJsonObject("options").get("num_ctx").asInt)
    }

    @Test
    fun `a context the owner set himself stands, and hers still fails rather than be cut to it`() {
        val long = "she keeps a notebook. ".repeat(1600)
        enqueue(ok())
        runBlocking { provider.complete(request(long).copy(extraBodyOverride = """{"options":{"num_ctx":4096}}""")) }
        assertEquals(4096, sentBody().getAsJsonObject("options").get("num_ctx").asInt)

        val failure = org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking {
                provider.complete(request(long, persona = true).copy(extraBodyOverride = """{"num_ctx":4096}"""))
            }
        }
        assertEquals(com.opendroid.ai.core.llm.error.LLMError.PromptTooLarge, failure.error)

        enqueue(ok())
        runBlocking {
            provider.complete(request(long, persona = true).copy(extraBodyOverride = """{"num_ctx":30000}"""))
        }
        assertEquals(30000, sentBody().getAsJsonObject("options").get("num_ctx").asInt)
    }

    private fun show(contextLength: Int, family: String = "gemma3") =
        """{"details":{"family":"$family"},"model_info":{"general.architecture":"$family","$family.context_length":$contextLength,"$family.block_count":34}}"""

    @Test
    fun `a prompt of hers is not sent to a model that was built for less than it needs`() {
        // About the size of her card, her notes and a few pages of her files.
        val long = "she keeps a notebook. ".repeat(1600)
        val needed = OllamaProvider.contextNeeded(request(long))
        assertTrue("$needed", needed in 8193 until OllamaProvider.MAX_CONTEXT)

        // The app would ask for 16384 and pass its own check. The model holds 8192: the
        // server would run it with that and cut her prompt from the front.
        shown = show(8192)
        val failure = org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(long, persona = true)) }
        }
        assertEquals(com.opendroid.ai.core.llm.error.LLMError.PromptTooLarge, failure.error)
        assertEquals("the model was asked about, the prompt was not sent", 1, server.requestCount)
        val asked = server.takeRequest()
        assertEquals("/api/show", asked.target)
        val question = asked.body?.utf8().orEmpty()
        assertTrue(question, question.contains("\"model\":\"gemma3:4b\""))
        assertFalse("nothing of the prompt is in the question", question.contains("notebook"))

        // Asked once: the second refusal sends nothing at all.
        org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(long, persona = true)) }
        }
        assertEquals(1, showsAsked)
        assertEquals(1, server.requestCount)

        // A size he set himself does not make the model larger than it is.
        org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(long, persona = true).copy(extraBodyOverride = """{"num_ctx":30000}""")) }
        }
        // A short prompt of hers fits, and a stock prompt is sent as before, whatever its size.
        enqueue(ok())
        runBlocking { provider.complete(request(persona = true)) }
        enqueue(ok())
        runBlocking { provider.complete(request(long)) }
        assertEquals(16384, run { takeChat(); sentBody() }.getAsJsonObject("options").get("num_ctx").asInt)
    }

    @Test
    fun `a model that holds her prompt, and a server that does not say, are sent it as before`() = runBlocking {
        val long = "she keeps a notebook. ".repeat(1600)

        // Built for more than she needs.
        shown = show(131072, family = "qwen3")
        enqueue(ok())
        provider.complete(request(long, persona = true))
        assertEquals(16384, sentBody().getAsJsonObject("options").get("num_ctx").asInt)

        // A server that does not know the question, or answers without the number: no
        // check can be made, and the context is asked for as it always was.
        for ((model, answer) in listOf("unknown:1b" to null, "bare:1b" to """{"details":{"family":"x"}}""", "odd:1b" to "not json")) {
            shown = answer
            enqueue(ok())
            provider.complete(request(long, persona = true).copy(model = model))
            assertEquals(model, 16384, sentBody().getAsJsonObject("options").get("num_ctx").asInt)
        }
        // The planner's own calls never ask the server about the model.
        val before = showsAsked
        enqueue(ok())
        provider.complete(request())
        assertEquals(before, showsAsked)
    }

    @Test
    fun `an error in place of an answer about the model is not remembered as the model not saying`() {
        val long = "she keeps a notebook. ".repeat(1600)

        // Her first reply after the app starts, while the server is still loading: the
        // question is answered with an error. Nothing is known, so the prompt is sent as before.
        shown = show(8192)
        showFailsWith = 503
        enqueue(ok())
        runBlocking { provider.complete(request(long, persona = true)) }
        assertEquals(16384, sentBody().getAsJsonObject("options").get("num_ctx").asInt)
        assertEquals(1, showsAsked)

        // The server is up. It is asked again, says what the model holds, and her prompt
        // is not sent to be cut.
        showFailsWith = null
        val requestsBefore = server.requestCount
        val failure = org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(long, persona = true)) }
        }
        assertEquals(com.opendroid.ai.core.llm.error.LLMError.PromptTooLarge, failure.error)
        assertEquals(2, showsAsked)
        assertEquals("only the question went out", requestsBefore + 1, server.requestCount)

        // A model the server has not got yet is asked about again once it has it.
        shown = null
        enqueue(ok())
        runBlocking { provider.complete(request(long, persona = true).copy(model = "pulled-later:8b")) }
        shown = show(8192)
        org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(long, persona = true).copy(model = "pulled-later:8b")) }
        }
        // An answer is remembered: the model is not asked about a third time.
        val asked = showsAsked
        org.junit.Assert.assertThrows(com.opendroid.ai.core.llm.error.LLMException::class.java) {
            runBlocking { provider.complete(request(long, persona = true).copy(model = "pulled-later:8b")) }
        }
        assertEquals(asked, showsAsked)
    }

    @Test
    fun `the context a model was built for is read from what the server says of it`() {
        assertEquals(8192, OllamaProvider.contextLengthIn(show(8192)))
        assertEquals(131072, OllamaProvider.contextLengthIn("""{"model_info":{"llama.context_length":131072,"llama.embedding_length":4096}}"""))
        // Two families in one answer: the smaller one is what can be relied on.
        assertEquals(4096, OllamaProvider.contextLengthIn("""{"model_info":{"clip.context_length":4096,"llama.context_length":8192}}"""))
        for (silent in listOf("", "not json", "{}", """{"model_info":null}""", """{"model_info":{"llama.context_length":"big"}}""", """{"model_info":{"llama.context_length":0}}""", """{"parameters":"num_ctx 4096"}""")) {
            assertEquals(silent, null, OllamaProvider.contextLengthIn(silent))
        }
    }

    @Test
    fun `extra options are honoured, sampler settings under options whichever way they were written`() = runBlocking {
        enqueue(ok())
        provider.complete(
            request().copy(
                temperature = 0.8f,
                extraBodyOverride = """
                    {"temperature":1.1,"max_tokens":900,"top_p":0.9,"repetition_penalty":1.1,
                     "options":{"top_k":40,"seed":7},"keep_alive":"30m","think":false,
                     "model":"other","messages":[],"stream":true}
                """.trimIndent()
            )
        )
        val body = sentBody()
        val options = body.getAsJsonObject("options")
        assertEquals(1.1, options.get("temperature").asDouble, 1e-9)
        assertEquals(900, options.get("num_predict").asInt)
        assertEquals(0.9, options.get("top_p").asDouble, 1e-9)
        assertEquals(1.1, options.get("repeat_penalty").asDouble, 1e-9)
        assertEquals(40, options.get("top_k").asInt)
        assertEquals(7, options.get("seed").asInt)
        assertEquals("30m", body.get("keep_alive").asString)
        assertFalse(body.get("think").asBoolean)
        // The app's own keys stay the app's.
        assertEquals("gemma3:4b", body.get("model").asString)
        assertFalse(body.get("stream").asBoolean)
        assertEquals(2, body.getAsJsonArray("messages").size())
        assertFalse(body.has("max_tokens"))
    }

    @Test
    fun `a call that chose its own temperature and length keeps them`() {
        val body = mutableMapOf<String, Any>()
        val options = mutableMapOf<String, Any>("temperature" to 0.2f, "num_predict" to 240)
        OllamaProvider.mergeExtras(
            body, options,
            providerJson = """{"temperature":0.9,"options":{"num_predict":50,"top_k":20}}""",
            requestJson = """{"temperature":1.1,"max_tokens":900,"top_p":0.5}""",
            requestKeepsOwnSampling = true
        )
        assertEquals(0.2f, options["temperature"])
        assertEquals(240, options["num_predict"])
        assertTrue(options.containsKey("top_k"))
        assertTrue(options.containsKey("top_p"))

        // The length under its other OpenAI-style name is the same setting.
        OllamaProvider.mergeExtras(body, options, null, """{"max_completion_tokens":3000}""", requestKeepsOwnSampling = true)
        assertEquals(240, options["num_predict"])
        assertFalse(body.containsKey("max_completion_tokens"))

        // The stored options never change them; one request's options may.
        val reply = mutableMapOf<String, Any>("temperature" to 0.8f, "num_predict" to 1200)
        OllamaProvider.mergeExtras(body, reply, """{"temperature":0.1}""", """{"temperature":1.1}""")
        assertEquals(1.1, (reply["temperature"] as com.google.gson.JsonElement).asDouble, 1e-9)
        // And a line that is not JSON is ignored.
        OllamaProvider.mergeExtras(body, reply, "{oops", "[1]")
        assertEquals(1200, reply["num_predict"])
    }

    @Test
    fun `a failure is thrown from the stream and never handed on as text`() {
        enqueue(MockResponse.Builder().code(500).body("{}").build())
        val chunks = mutableListOf<String>()

        val failure = runCatching {
            runBlocking { provider.streamComplete(request()).collect { chunks += it } }
        }.exceptionOrNull()

        assertTrue("got $failure", failure is com.opendroid.ai.core.llm.error.LLMException)
        assertEquals(emptyList<String>(), chunks)
    }

    @Test
    fun `the reason a reply stopped is carried`() = runBlocking {
        enqueue(ok("""{"message":{"content":"and then he"},"done_reason":"length"}"""))
        assertEquals("length", provider.complete(request()).finishReason)
        enqueue(ok("""{"message":{"content":"pong"}}"""))
        assertEquals(null, provider.complete(request()).finishReason)
    }

    private fun newSettingsRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-network-test")
                    .resolve("settings.preferences_pb")
                    .toFile()
            }
        ),
        providerCredentialStore = EmptyProviderCredentialStore(),
        runStartupMigration = false
    )

    /** The request under test carries its own credential, so nothing is stored. */
    private class EmptyProviderCredentialStore : ProviderCredentialStore {
        override val recoveryState: StateFlow<ProviderCredentialRecoveryState> =
            MutableStateFlow(ProviderCredentialRecoveryState.Ready)

        override fun read(credential: ProviderCredentialId): CredentialStoreResult<String?> =
            CredentialStoreResult.Success(null)

        override fun readProviderApiKeys(): CredentialStoreResult<Map<String, String>> =
            CredentialStoreResult.Success(emptyMap())

        override fun write(credential: ProviderCredentialId, value: String): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun remove(credential: ProviderCredentialId): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun migrateLegacyCredentials(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)

        override fun resetForReentry(): CredentialStoreResult<Unit> =
            CredentialStoreResult.Success(Unit)
    }
}
