package com.opendroid.ai.core.llm.providers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderRequestConfig
import com.opendroid.ai.core.llm.WrappedLLMProvider
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMErrorMapper
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.SettingsRepository
import com.opendroid.ai.di.AppModule
import java.io.IOException
import java.net.InetAddress
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

/**
 * Runs the real providers against a socket with the 200 responses that used to
 * crash them. A response without usable text must be a typed malformed failure,
 * never `Unknown` or `Network`, and a bad token count must not cost a good reply.
 *
 * These providers hard-code their hosts, so the client reroutes each request to
 * the loopback server without changing its path.
 */
class ProviderResponseParsingNetworkTest {

    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val loopback = server.url("/")
    private val client: OkHttpClient = AppModule.provideOkHttpClient().newBuilder()
        .addInterceptor(
            Interceptor { chain ->
                val routed = chain.request().url.newBuilder()
                    .scheme(loopback.scheme)
                    .host(loopback.host)
                    .port(loopback.port)
                    .build()
                chain.proceed(chain.request().newBuilder().url(routed).build())
            }
        )
        .build()
    private val settings = newSettingsRepository()

    private val openAiFamily: List<LLMProvider> = listOf(
        OpenAIProvider(client, settings),
        GroqProvider(client, settings),
        MistralProvider(client, settings),
        TogetherAIProvider(client, settings),
        DeepSeekProvider(client, settings),
        OpenRouterProvider(client, settings),
        CustomOpenAIProvider(client, settings)
    )

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `openai family reports a completion without text as malformed`() {
        val bodies = listOf(
            """{"choices":[{"message":{"role":"assistant","content":null}}]}""",
            """{"choices":[{"message":{"content":null,"tool_calls":[{"id":"1"}]}}]}""",
            """{"choices":[{"message":{"content":null,"refusal":null}}]}""",
            """{"choices":[{"message":{"content":["part"]}}]}""",
            """{"choices":[{"finish_reason":"stop"}]}""",
            """{"choices":[{"message":null}]}""",
            """{"choices":[]}""",
            """{"choices":null}""",
            """{"error":{"message":"Upstream rate limit","code":429}}""",
            "not json at all",
            "null"
        )
        openAiFamily.forEach { provider ->
            bodies.forEach { body ->
                assertMalformed("${provider.name}: $body", provider, body, familyRequest())
            }
        }
    }

    @Test
    fun `openai family keeps a good completion when usage is unusable`() = runBlocking {
        val usages = listOf(
            """"usage":null""",
            """"usage":{"total_tokens":null}""",
            """"usage":"unknown"""",
            """"usage":{"total_tokens":"many"}""",
            """"usage":{"total_tokens":1e99999999999}"""
        )
        openAiFamily.forEach { provider ->
            usages.forEach { usage ->
                server.enqueue(okResponse("""{"choices":[{"message":{"content":"pong"}}],$usage}"""))

                val response = provider.complete(familyRequest())

                assertEquals("${provider.name}: $usage", "pong", response.content)
                assertEquals("${provider.name}: $usage", 0, response.tokensUsed)
            }
        }
    }

    @Test
    fun `openai family still reads content and total tokens`() = runBlocking {
        openAiFamily.forEach { provider ->
            server.enqueue(
                okResponse(
                    """{"choices":[{"message":{"content":"pong"}}],"usage":{"total_tokens":42}}"""
                )
            )

            val response = provider.complete(familyRequest())

            assertEquals(provider.name, "pong", response.content)
            assertEquals(provider.name, 42, response.tokensUsed)
        }
    }

    @Test
    fun `openai family surfaces a refusal as the reply`() = runBlocking {
        openAiFamily.forEach { provider ->
            server.enqueue(
                okResponse(
                    """{"choices":[{"message":{"content":null,"refusal":"I can't help with that."}}]}"""
                )
            )

            val response = provider.complete(familyRequest())

            assertEquals(provider.name, "I can't help with that.", response.content)
        }
    }

    @Test
    fun `openai family marks a refusal as one and carries the reason a reply stopped`() = runBlocking {
        openAiFamily.forEach { provider ->
            server.enqueue(
                okResponse(
                    """{"choices":[{"message":{"content":null,"refusal":"I can't help with that."},"finish_reason":"stop"}]}"""
                )
            )
            val refused = provider.complete(familyRequest())
            assertEquals(provider.name, true, refused.refused)

            server.enqueue(okResponse("""{"choices":[{"message":{"content":"and then he"},"finish_reason":"length"}]}"""))
            val cut = provider.complete(familyRequest())
            assertEquals(provider.name, "and then he", cut.content)
            assertEquals(provider.name, "length", cut.finishReason)
            assertFalse(provider.name, cut.refused)

            server.enqueue(okResponse("""{"choices":[{"message":{"content":"half a"},"finish_reason":"content_filter"}]}"""))
            assertEquals(provider.name, "content_filter", provider.complete(familyRequest()).finishReason)

            // An answer beside an empty refusal field is an answer.
            server.enqueue(okResponse("""{"choices":[{"message":{"content":"pong","refusal":null}}]}"""))
            val plain = provider.complete(familyRequest())
            assertFalse(provider.name, plain.refused)
            assertEquals(provider.name, null, plain.finishReason)
        }
    }

    @Test
    fun `openai family hands on a reply that stopped at the length limit without content, with its reason`() = runBlocking {
        val shapes = listOf(
            // The limit went into reasoning, which these servers keep beside the answer.
            """{"choices":[{"message":{"role":"assistant","content":null,"reasoning_content":"he wants"},"finish_reason":"length"}]}""",
            """{"choices":[{"message":{"role":"assistant","content":""},"finish_reason":"length"}]}""",
            """{"choices":[{"message":{"role":"assistant"},"finish_reason":"length"}]}"""
        )
        openAiFamily.forEach { provider ->
            shapes.forEach { body ->
                server.enqueue(okResponse(body))

                val stopped = provider.complete(familyRequest())

                // Not a malformed answer: the gate reports it as the limit having been reached.
                assertEquals("${provider.name}: $body", "", stopped.content)
                assertEquals("${provider.name}: $body", "length", stopped.finishReason)
            }
        }
    }

    @Test
    fun `openai family hands on a filter stop that came without content, with its reason`() = runBlocking {
        val shapes = listOf(
            """{"choices":[{"message":{"role":"assistant","content":null},"finish_reason":"content_filter"}]}""",
            """{"choices":[{"message":{"role":"assistant"},"finish_reason":"content_filter"}]}""",
            """{"choices":[{"finish_reason":"content_filter"}]}"""
        )
        openAiFamily.forEach { provider ->
            shapes.forEach { body ->
                server.enqueue(okResponse(body))

                val stopped = provider.complete(familyRequest())

                // Not a malformed answer: the one place that knows whose reply this is
                // turns it into the host's refusal, or into no reply at all.
                assertEquals("${provider.name}: $body", "", stopped.content)
                assertEquals("${provider.name}: $body", "content_filter", stopped.finishReason)
                assertFalse("${provider.name}: $body", stopped.refused)
            }
            // Any other reason beside no content is still an answer that cannot be read.
            // (The length limit is not one of them: see the test above.)
            assertMalformed(
                provider.name,
                provider,
                """{"choices":[{"message":{"content":null},"finish_reason":"stop"}]}""",
                familyRequest()
            )
        }
    }

    @Test
    fun `behind the gate a filter stop without content is the host's refusal for her and no reply for anyone else`() {
        val body = """{"choices":[{"message":{"content":null},"finish_reason":"content_filter"}]}"""
        val gate = WrappedLLMProvider(
            delegate = OpenAIProvider(client, settings),
            configProvider = { LLMConfig(routePolicy = RoutePolicy.ANY, apiKeys = mapOf("OpenAI" to "sk-test-0123456789abcdef")) }
        )
        fun errorOf(request: LLMRequest): LLMError {
            server.enqueue(okResponse(body))
            return assertThrows(LLMException::class.java) { runBlocking { gate.complete(request) } }.error
        }

        assertEquals(LLMError.ProviderRefused, errorOf(familyRequest().copy(persona = true)))
        assertEquals(LLMError.MalformedResponse, errorOf(familyRequest()))
    }

    @Test
    fun `claude reports a length stop and a refusal stop in the common words`() = runBlocking {
        val provider = ClaudeProvider(client, settings)
        for ((stopReason, expected) in listOf("max_tokens" to "length", "refusal" to "content_filter", "end_turn" to "stop")) {
            server.enqueue(okResponse("""{"content":[{"type":"text","text":"hello"}],"stop_reason":"$stopReason"}"""))
            assertEquals(stopReason, expected, provider.complete(claudeRequest()).finishReason)
        }
        server.enqueue(okResponse("""{"content":[{"type":"text","text":"hello"}]}"""))
        assertEquals(null, provider.complete(claudeRequest()).finishReason)
    }

    // ── Gemini ───────────────────────────────────────────────────────────────────────

    private val geminiReply = """{"candidates":[{"content":{"parts":[{"text":"mm. "},{"text":"what"}]},"finishReason":"STOP"}],"usageMetadata":{"totalTokenCount":9}}"""

    private fun geminiRequest(persona: Boolean) = newRequest(model = "gemini-2.5-flash").copy(persona = persona)

    @Test
    fun `gemini leaves its adjustable filters off for her requests and only for those`() = runBlocking {
        val provider = GeminiProvider(client, settings)

        server.enqueue(okResponse(geminiReply))
        val reply = provider.complete(geminiRequest(persona = true))
        assertEquals("mm. what", reply.content)
        assertEquals(9, reply.tokensUsed)
        val hers = com.google.gson.JsonParser.parseString(server.takeRequest().body?.utf8().orEmpty()).asJsonObject
        val safety = hers.getAsJsonArray("safetySettings").map { it.asJsonObject }
        assertEquals(GeminiProvider.HARM_CATEGORIES.toSet(), safety.map { it.get("category").asString }.toSet())
        assertEquals(5, safety.size)
        assertEquals(setOf("BLOCK_NONE"), safety.map { it.get("threshold").asString }.toSet())

        server.enqueue(okResponse(geminiReply))
        provider.complete(geminiRequest(persona = false))
        assertFalse(
            "the stock assistant is sent as stock sends it",
            server.takeRequest().body?.utf8().orEmpty().contains("safetySettings")
        )
    }

    @Test
    fun `a block by gemini is said to be one for her, and is a typed failure for stock instead of a crash`() {
        val provider = GeminiProvider(client, settings)
        val blocked = listOf(
            """{"promptFeedback":{"blockReason":"PROHIBITED_CONTENT"}}""",
            """{"promptFeedback":{"blockReason":"SAFETY","safetyRatings":[]},"candidates":[]}""",
            """{"candidates":[{"finishReason":"SAFETY"}]}""",
            """{"candidates":[{"content":{"parts":[{"text":"half a"}]},"finishReason":"PROHIBITED_CONTENT"}]}""",
            """{"candidates":[{"content":{},"finishReason":"RECITATION"}]}"""
        )
        for (body in blocked) {
            server.enqueue(okResponse(body))
            val hers = assertThrows(body, LLMException::class.java) {
                runBlocking { provider.complete(geminiRequest(persona = true)) }
            }
            assertEquals(body, LLMError.ProviderRefused, hers.error)
            assertFalse(body, hers.retryable)

            assertMalformed("stock: $body", provider, body, geminiRequest(persona = false))
        }
        // No candidates and no block is simply an answer that cannot be read.
        for (body in listOf("""{"candidates":[]}""", """{}""", """{"candidates":[{"content":{"parts":[]}}]}""", "not json")) {
            assertMalformed("hers: $body", provider, body, geminiRequest(persona = true))
        }
    }

    @Test
    fun `gemini has no canned answer for any model id, not for her and not for a plan`() {
        val provider = GeminiProvider(client, settings)
        assertFalse(provider.availableModels.contains("gemini-nano"))
        // Stock answered this id itself: a fixed sentence for talk, a fixed web search for a plan.
        for (request in listOf(
            newRequest(model = "gemini-nano").copy(persona = true),
            newRequest(model = "gemini-nano"),
            newRequest(model = " gemini-nano ").copy(systemPrompt = "Answer in JSON.")
        )) {
            val failure = assertThrows(LLMException::class.java) { runBlocking { provider.complete(request) } }
            assertEquals(LLMError.ModelUnavailable, failure.error)
            assertFalse(failure.retryable)
            val streamed = assertThrows(LLMException::class.java) {
                runBlocking { provider.streamComplete(request).collect { } }
            }
            assertEquals(LLMError.ModelUnavailable, streamed.error)
        }
        assertEquals("nothing is asked of any server for it", 0, server.requestCount)
        assertFalse("no key, no provider", runBlocking { provider.isAvailable() })
    }

    @Test
    fun `gemini reports a reply that ran into its length limit`() = runBlocking {
        val provider = GeminiProvider(client, settings)
        server.enqueue(okResponse("""{"candidates":[{"content":{"parts":[{"text":"and then he"}]},"finishReason":"MAX_TOKENS"}]}"""))
        val cut = provider.complete(geminiRequest(persona = true))
        assertEquals("and then he", cut.content)
        assertEquals("length", cut.finishReason)

        server.enqueue(okResponse(geminiReply))
        assertEquals(null, provider.complete(geminiRequest(persona = true)).finishReason)
    }

    // ── The limit spent before any answer, on the providers that are read by hand ────

    /** What [provider] hands on for [body], and what the gate in front of it then reports. */
    private fun limitSpent(provider: LLMProvider, body: String, request: LLMRequest, config: LLMConfig) {
        server.enqueue(okResponse(body))
        val stopped = runBlocking { provider.complete(request) }
        // Not a malformed answer and not a failed request: empty, with its reason.
        assertEquals("${provider.name}: $body", "", stopped.content)
        assertEquals("${provider.name}: $body", "length", stopped.finishReason)

        val gate = WrappedLLMProvider(delegate = provider, configProvider = { config })
        for (asked in listOf(request, request.copy(persona = true))) {
            server.enqueue(okResponse(body))
            val failure = assertThrows(LLMException::class.java) { runBlocking { gate.complete(asked) } }
            assertEquals("${provider.name}: $body", LLMError.ReplyLimitReached, failure.error)
        }
    }

    @Test
    fun `gemini that spent its limit thinking is told as the limit, not as an unreadable answer`() {
        val provider = GeminiProvider(client, settings)
        val config = LLMConfig(routePolicy = RoutePolicy.ANY, apiKeys = mapOf(provider.name to "sk-test-0123456789abcdef"))
        for (body in listOf(
            // A thinking model: the candidate has no text part at all, or no parts.
            """{"candidates":[{"content":{"role":"model"},"finishReason":"MAX_TOKENS"}],"usageMetadata":{"totalTokenCount":1200,"thoughtsTokenCount":1190}}""",
            """{"candidates":[{"content":{"parts":[]},"finishReason":"MAX_TOKENS"}]}""",
            """{"candidates":[{"finishReason":"MAX_TOKENS"}]}"""
        )) {
            limitSpent(provider, body, geminiRequest(persona = false), config)
        }
        // Without that reason an answer with no text is still one that cannot be read.
        assertMalformed("Gemini", provider, """{"candidates":[{"content":{"role":"model"},"finishReason":"STOP"}]}""", geminiRequest(persona = false))
    }

    @Test
    fun `claude that spent its limit thinking is told as the limit, and a refusal without text as one`() {
        val provider = ClaudeProvider(client, settings)
        val config = LLMConfig(routePolicy = RoutePolicy.ANY, apiKeys = mapOf(provider.name to "sk-test-0123456789abcdef"))
        for (body in listOf(
            """{"content":[{"type":"thinking","thinking":"he wants","signature":"s"}],"stop_reason":"max_tokens"}""",
            """{"content":[],"stop_reason":"max_tokens"}"""
        )) {
            limitSpent(provider, body, claudeRequest(), config)
        }

        // Declined before a word was written: the host's refusal for her, no reply for anyone else.
        val declined = """{"content":[],"stop_reason":"refusal"}"""
        server.enqueue(okResponse(declined))
        val stopped = runBlocking { provider.complete(claudeRequest()) }
        assertEquals("", stopped.content)
        assertEquals("content_filter", stopped.finishReason)
        val gate = WrappedLLMProvider(delegate = provider, configProvider = { config })
        server.enqueue(okResponse(declined))
        assertEquals(
            LLMError.ProviderRefused,
            assertThrows(LLMException::class.java) { runBlocking { gate.complete(claudeRequest().copy(persona = true)) } }.error
        )
        server.enqueue(okResponse(declined))
        assertEquals(
            LLMError.MalformedResponse,
            assertThrows(LLMException::class.java) { runBlocking { gate.complete(claudeRequest()) } }.error
        )
    }

    @Test
    fun `the copilot relay that spent its limit reasoning is told as the limit, not as a failed request`() {
        val provider = CopilotProvider(client, settings)
        val config = LLMConfig(routePolicy = RoutePolicy.ANY, copilotUrl = "${loopback}v1")
        for (body in listOf(
            """{"choices":[{"message":{"role":"assistant","content":null},"finish_reason":"length"}]}""",
            """{"choices":[{"message":{"role":"assistant"},"finish_reason":"length"}]}"""
        )) {
            limitSpent(provider, body, familyRequest(), config)
        }
        // With words in it, a reply that reached the limit is still a reply.
        server.enqueue(okResponse("""{"choices":[{"message":{"content":"and then he"},"finish_reason":"length"}]}"""))
        assertEquals("and then he", runBlocking { provider.complete(familyRequest()) }.content)
    }

    @Test
    fun `claude joins text blocks and skips the other block types`() = runBlocking {
        val provider = ClaudeProvider(client, settings)
        server.enqueue(
            okResponse(
                """
                {"content":[
                  {"type":"thinking","thinking":"hmm","signature":"s"},
                  {"type":"text","text":"Hello "},
                  {"type":"tool_use","id":"1","name":"t","input":{}},
                  {"type":"text","text":"world"}
                ],"usage":{"input_tokens":30,"output_tokens":12}}
                """.trimIndent()
            )
        )

        val response = provider.complete(claudeRequest())

        assertEquals("Hello world", response.content)
        assertEquals(42, response.tokensUsed)
    }

    @Test
    fun `claude reports a message without text as malformed`() {
        val provider = ClaudeProvider(client, settings)
        listOf(
            """{"content":[{"type":"thinking","thinking":"hmm"}]}""",
            """{"content":[{"type":"tool_use","id":"1","name":"t","input":{}}]}""",
            """{"content":[{"type":"text","text":null}]}""",
            """{"content":[]}""",
            """{"content":null}""",
            """{"type":"message"}""",
            "not json at all",
            ""
        ).forEach { body ->
            assertMalformed("Claude: $body", provider, body, claudeRequest())
        }
    }

    @Test
    fun `claude keeps a good message when usage is unusable`() = runBlocking {
        val provider = ClaudeProvider(client, settings)
        listOf(
            """"usage":null""",
            """"usage":{"input_tokens":null,"output_tokens":null}"""
        ).forEach { usage ->
            server.enqueue(okResponse("""{"content":[{"type":"text","text":"pong"}],$usage}"""))

            val response = provider.complete(claudeRequest())

            assertEquals(usage, "pong", response.content)
            assertEquals(usage, 0, response.tokensUsed)
        }
    }

    @Test
    fun `claude streaming reports a bad response as malformed instead of network`() {
        val provider = ClaudeProvider(client, settings)
        listOf(
            "",
            "not json at all",
            """{"content":null}""",
            """{"content":[{"type":"tool_use","id":"1","name":"t","input":{}}]}"""
        ).forEach { body ->
            server.enqueue(okResponse(body))

            val failure = assertThrows("Claude stream: $body", LLMException::class.java) {
                runBlocking { provider.streamComplete(claudeRequest()).toList() }
            }

            assertEquals("Claude stream: $body", LLMError.MalformedResponse, failure.error)
        }
    }

    @Test
    fun `claude streaming passes typed api errors through`() {
        val provider = ClaudeProvider(client, settings)
        server.enqueue(
            MockResponse.Builder()
                .code(429)
                .setHeader("Content-Type", "application/json")
                .body("""{"type":"error","error":{"type":"rate_limit_error","message":"slow"}}""")
                .build()
        )

        val failure = assertThrows(LLMException::class.java) {
            runBlocking { provider.streamComplete(claudeRequest()).toList() }
        }

        assertEquals(LLMError.RateLimited, failure.error)
    }

    @Test
    fun `claude streaming still reports a real io failure as network`() {
        val provider = ClaudeProvider(client, settings)
        server.close()

        val failure = assertThrows(IOException::class.java) {
            runBlocking { provider.streamComplete(claudeRequest()).toList() }
        }

        assertEquals(
            LLMError.Network,
            LLMErrorMapper.fromThrowable("Claude", "model", failure).error
        )
    }

    @Test
    fun `cohere totals the documented v2 token counts`() = runBlocking {
        val provider = CohereProvider(client, settings)
        server.enqueue(
            okResponse(
                """
                {"message":{"role":"assistant","content":[{"type":"text","text":"pong"}]},
                 "usage":{"billed_units":{"input_tokens":3,"output_tokens":1},
                          "tokens":{"input_tokens":30,"output_tokens":12}}}
                """.trimIndent()
            )
        )

        val response = provider.complete(familyRequest())

        assertEquals("pong", response.content)
        assertEquals(42, response.tokensUsed)
    }

    @Test
    fun `cohere reports a message without text as malformed`() {
        val provider = CohereProvider(client, settings)
        listOf(
            """{"message":{"role":"assistant","content":[]}}""",
            """{"message":{"role":"assistant","tool_calls":[{"id":"1"}]}}""",
            """{"message":{"content":null}}""",
            """{"message":{"content":[{"type":"thinking","thinking":"hmm"}]}}""",
            """{"message":null}""",
            """{"usage":{}}""",
            "not json at all"
        ).forEach { body ->
            assertMalformed("Cohere: $body", provider, body, familyRequest())
        }
    }

    @Test
    fun `cohere keeps a good message when usage is unusable`() = runBlocking {
        val provider = CohereProvider(client, settings)
        listOf(
            """"usage":null""",
            """"usage":{"tokens":null}""",
            """"usage":{"tokens":{"input_tokens":null,"output_tokens":null}}"""
        ).forEach { usage ->
            server.enqueue(
                okResponse("""{"message":{"content":[{"type":"text","text":"pong"}]},$usage}""")
            )

            val response = provider.complete(familyRequest())

            assertEquals(usage, "pong", response.content)
            assertEquals(usage, 0, response.tokensUsed)
        }
    }

    private fun assertMalformed(
        label: String,
        provider: LLMProvider,
        body: String,
        request: LLMRequest
    ) {
        server.enqueue(okResponse(body))
        val thrown = assertThrows(label, Throwable::class.java) {
            runBlocking { provider.complete(request) }
        }
        // Through the mapper, because that is what WrappedLLMProvider shows the caller.
        val failure = LLMErrorMapper.fromThrowable(provider.name, request.model.orEmpty(), thrown)
        assertEquals(label, LLMError.MalformedResponse, failure.error)
        assertFalse("$label must not be retried", failure.retryable)
    }

    private fun okResponse(body: String) = MockResponse.Builder()
        .code(200)
        .setHeader("Content-Type", "application/json")
        .body(body)
        .build()

    private fun familyRequest() = newRequest(model = "test-model")

    /** Claude only accepts catalog model ids, so it uses its default. */
    private fun claudeRequest() = newRequest(model = null)

    private fun newRequest(model: String?) = LLMRequest(
        systemPrompt = "you are a test",
        messages = listOf(ChatMessage("1", "hello", ChatMessage.Sender.USER)),
        model = model,
        providerConfig = ProviderRequestConfig(
            apiKey = "sk-test-0123456789abcdef",
            endpoint = "${loopback}v1"
        )
    )

    private fun newSettingsRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-response-parsing-test")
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
