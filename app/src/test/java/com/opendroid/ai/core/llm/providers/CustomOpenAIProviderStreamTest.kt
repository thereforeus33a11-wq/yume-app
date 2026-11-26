package com.opendroid.ai.core.llm.providers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.HerStreamId
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderRequestConfig
import com.opendroid.ai.core.llm.ReplyOutcome
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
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
import java.time.ZoneOffset
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her brain's reply as a real stream, over a real socket: the request asks for one, her
 * words are handed on while the host is still writing, and every way a stream can end
 * badly ends as a failure and never as a reply.
 */
class CustomOpenAIProviderStreamTest {

    private val servers = mutableListOf<MockWebServer>()
    private val server = newServer()
    private val settings = newSettingsRepository()
    private val seedFile = Files.createTempDirectory("her-stream").resolve("stream_seed").toFile()
    private val streamId = HerStreamId({ seedFile }, { ZoneOffset.UTC })

    /** The app's client, with every request addressed to Venice carried to [server] instead. */
    private val veniceClient: OkHttpClient = AppModule.provideOkHttpClient().newBuilder()
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val rerouted = if (request.url.host == "api.venice.ai") {
                request.url.newBuilder().scheme("http").host("127.0.0.1").port(server.port).build()
            } else {
                request.url
            }
            chain.proceed(request.newBuilder().url(rerouted).build())
        })
        .build()
    private val provider = CustomOpenAIProvider(veniceClient, settings, streamId)

    private val apiKey = "sk-test-0123456789abcdef"
    private val prompt = "the-user-prompt-must-not-leak"
    private val venice = "https://api.venice.ai/api/v1"

    @After
    fun tearDown() {
        servers.forEach { it.close() }
    }

    private fun newServer(configure: (MockWebServer) -> Unit = {}): MockWebServer = MockWebServer().also {
        servers += it
        configure(it)
        it.start(InetAddress.getByName("127.0.0.1"), 0)
    }

    private fun fixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("llm_stream/$name")!!.use { it.readBytes().decodeToString() }

    private fun events(body: String) =
        MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream").body(body).build()

    /** A stream whose first part is sent at once and whose rest waits until [gate] opens. */
    private fun held(first: String, rest: String, gate: CountDownLatch, heldBack: AtomicBoolean): MockResponse {
        val body = object : MockResponseBody {
            override val contentLength: Long = (first + rest).encodeToByteArray().size.toLong()
            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(first)
                sink.flush()
                gate.await(10, TimeUnit.SECONDS)
                heldBack.set(false)
                sink.writeUtf8(rest)
                sink.flush()
            }
        }
        return MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream").body(body).build()
    }

    private fun piece(text: String) = """data: {"choices":[{"index":0,"delta":{"content":${com.google.gson.Gson().toJson(text)}},"finish_reason":null}]}""" + "\n\n"

    private fun request(endpoint: String = server.url("/v1").toString(), model: String = "xiaomi-mimo-v2-6-flash") = LLMRequest(
        systemPrompt = "you are a test",
        messages = listOf(ChatMessage("1", prompt, ChatMessage.Sender.USER)),
        model = model,
        responseFormat = ResponseFormat.TEXT,
        providerConfig = ProviderRequestConfig(apiKey = apiKey, endpoint = endpoint)
    )

    private fun hers(endpoint: String = server.url("/v1").toString()) = request(endpoint).copy(persona = true)

    private fun body(recorded: RecordedRequest): JsonObject = JsonParser.parseString(recorded.body?.utf8().orEmpty()).asJsonObject

    private fun errorOf(block: suspend () -> Unit): LLMException? =
        runCatching { runBlocking { block() } }.exceptionOrNull() as? LLMException

    @Test
    fun `the request asks for a stream with the counts at its end`() = runBlocking {
        server.enqueue(events(fixture("split_words.sse")))

        provider.streamComplete(request()).toList()

        val recorded = server.takeRequest()
        val sent = body(recorded)
        assertTrue(sent.get("stream").asBoolean)
        assertTrue(sent.getAsJsonObject("stream_options").get("include_usage").asBoolean)
        assertEquals("text/event-stream", recorded.headers["Accept"])
        assertEquals("Bearer $apiKey", recorded.headers["Authorization"])
        // Not Venice, and not hers: no key for a cache.
        assertFalse(sent.has("prompt_cache_key"))
        assertFalse(sent.has("prompt_cache_retention"))
        assertTrue(provider.streamsLive)
    }

    @Test
    fun `her words are handed on while the host is still writing the rest`() = runBlocking {
        val gate = CountDownLatch(1)
        val heldBack = AtomicBoolean(true)
        val first = piece("hey") + piece(" y") + piece("ou. wh")
        val rest = piece("ere were you") + """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" + "\n\n" + "data: [DONE]\n\n"
        server.enqueue(held(first, rest, gate, heldBack))

        val pieces = mutableListOf<String>()
        val seenWhileHeld = mutableListOf<Boolean>()
        withTimeout(8_000) {
            provider.streamComplete(request()).collect { piece ->
                seenWhileHeld += heldBack.get()
                pieces += piece
                if (pieces.size == 3) gate.countDown()
            }
        }

        assertEquals(listOf("hey", " y", "ou. wh", "ere were you"), pieces)
        // The first three were in hand while the host still held the rest back.
        assertEquals(listOf(true, true, true, false), seenWhileHeld)
    }

    @Test
    fun `how the reply ended and the counts, the cached ones among them, are noted when it is through`() = runBlocking {
        server.enqueue(events(fixture("split_words.sse")))
        val outcome = ReplyOutcome()

        val text = provider.streamComplete(request().copy(outcome = outcome)).toList().joinToString("")

        assertEquals("hey you. where were you? *pokes your cheek*\nmissed you", text)
        assertEquals("stop", outcome.finishReason)
        assertFalse(outcome.cutOff)
        assertEquals(25013, outcome.promptTokens)
        assertEquals(41, outcome.completionTokens)
        assertEquals(24576, outcome.cachedPromptTokens)

        // A reply that stopped at the limit says so.
        server.enqueue(events(fixture("keepalive.sse")))
        val cut = ReplyOutcome()
        assertEquals("mm, yes i heard", provider.streamComplete(request().copy(outcome = cut)).toList().joinToString(""))
        assertTrue(cut.cutOff)
        assertNull(cut.cachedPromptTokens)
    }

    @Test
    fun `reasoning sent beside the reply is never handed on`() = runBlocking {
        server.enqueue(events(fixture("reasoning_beside.sse")))

        assertEquals("oh. you're back", provider.streamComplete(request()).toList().joinToString(""))
    }

    @Test
    fun `a refusal at the start of a stream of hers is the host declining, before a word is handed on`() {
        server.enqueue(events(fixture("refusal_start.sse")))
        val handedOn = mutableListOf<String>()

        val failure = errorOf { provider.streamComplete(hers()).collect { handedOn += it } }

        assertEquals(LLMError.ProviderRefused, failure?.error)
        assertEquals(emptyList<String>(), handedOn)

        // To the stock assistant the refusal is its answer, as it would be shown in one piece.
        server.enqueue(events(fixture("refusal_start.sse")))
        assertEquals(
            "I'm sorry, but I can't help with that.",
            runBlocking { provider.streamComplete(request()).toList().joinToString("") }
        )
    }

    @Test
    fun `a stop by the host's filter on a reply of hers is a refusal`() {
        server.enqueue(events(fixture("filtered.sse")))

        assertEquals(LLMError.ProviderRefused, errorOf { provider.streamComplete(hers()).toList() }?.error)

        // For the stock assistant the reason is noted and nothing was written.
        server.enqueue(events(fixture("filtered.sse")))
        val outcome = ReplyOutcome()
        assertEquals(emptyList<String>(), runBlocking { provider.streamComplete(request().copy(outcome = outcome)).toList() })
        assertEquals("content_filter", outcome.finishReason)
    }

    @Test
    fun `an error in the middle of the stream, and a stream that breaks off, fail after what came before`() {
        for (name in listOf("error_mid.sse", "broken_off.sse")) {
            server.enqueue(events(fixture(name)))
            val handedOn = mutableListOf<String>()

            val failure = errorOf { provider.streamComplete(hers()).collect { handedOn += it } }

            assertEquals(name, LLMError.ServerError, failure?.error)
            assertTrue(name, failure!!.requestSent)
            assertTrue(name, handedOn.isNotEmpty())
            // Nothing of the error's own words reaches anyone.
            assertFalse(name, "${failure.message} ${failure.detail}".contains("Upstream model failed"))
        }
    }

    @Test
    fun `a request the host turns down is a redacted failure before anything is handed on`() {
        server.enqueue(
            MockResponse.Builder().code(401).setHeader("Content-Type", "application/json")
                .body("""{"error":{"type":"invalid_request_error","code":"invalid_api_key","message":"Incorrect API key provided: $apiKey. Prompt was: $prompt"}}""")
                .build()
        )
        val handedOn = mutableListOf<String>()

        val failure = errorOf { provider.streamComplete(request()).collect { handedOn += it } }

        assertEquals(LLMError.AuthInvalid, failure?.error)
        assertEquals(401, failure?.status)
        assertEquals(emptyList<String>(), handedOn)
        val rendered = "${failure?.message} ${failure?.detail} ${failure?.error?.code}"
        assertFalse(rendered.contains(apiKey))
        assertFalse(rendered.contains(prompt))
    }

    @Test
    fun `a server that ignored the stream and answered in one piece is handed on whole`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(fixture("whole_answer.json")).build())
        val outcome = ReplyOutcome()

        assertEquals(listOf("in one piece"), provider.streamComplete(request().copy(outcome = outcome)).toList())
        assertEquals("stop", outcome.finishReason)
        assertEquals(0, outcome.cachedPromptTokens)
    }

    @Test
    fun `stopping the reply ends the call at once, while the host is still writing`() {
        val gate = CountDownLatch(1)
        val heldBack = AtomicBoolean(true)
        server.enqueue(held(piece("so the thing is "), piece("never sent") + "data: [DONE]\n\n", gate, heldBack))
        val handedOn = mutableListOf<String>()

        try {
            val waited = runBlocking {
                val firstArrived = CountDownLatch(1)
                val job = launch(Dispatchers.IO) {
                    provider.streamComplete(request()).collect {
                        handedOn += it
                        firstArrived.countDown()
                    }
                }
                assertTrue(firstArrived.await(5, TimeUnit.SECONDS))
                val startedAt = System.nanoTime()
                job.cancel()
                withTimeout(3_000) { job.join() }
                assertTrue(job.isCancelled)
                (System.nanoTime() - startedAt) / 1_000_000
            }
            assertTrue("the read went on for $waited ms after Stop", waited < 2_000)
            assertEquals(listOf("so the thing is "), handedOn)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `switches the host turns down are asked for once more without them, on the stream too`() = runBlocking {
        val bodies = mutableListOf<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val sent = request.body?.utf8().orEmpty()
                synchronized(bodies) { bodies += sent }
                return if (sent.contains("disable_thinking")) {
                    MockResponse.Builder().code(400).setHeader("Content-Type", "application/json")
                        .body("""{"error":{"message":"unknown parameter","type":"invalid_request_error","param":"venice_parameters"}}""").build()
                } else {
                    events(fixture("split_words.sse"))
                }
            }
        }
        val model = "xiaomi-mimo-v2-6-flash"

        val text = provider.streamComplete(hers(venice).copy(thinkingOff = true)).toList().joinToString("")

        assertEquals("hey you. where were you? *pokes your cheek*\nmissed you", text)
        assertEquals(2, bodies.size)
        assertTrue(bodies[0].contains("disable_thinking"))
        assertFalse(bodies[1].contains("disable_thinking"))
        assertTrue(provider.thinkingOffRefusedBy(venice, model))
    }

    @Test
    fun `her calls to Venice carry her stream id for the day, and the longer cache only on her own time once he chose it`() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.body?.utf8().orEmpty().contains("\"stream\":true")) {
                    events(fixture("split_words.sse"))
                } else {
                    MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(fixture("whole_answer.json")).build()
                }
        }
        val today = setOf(streamId.at(System.currentTimeMillis()))

        provider.streamComplete(hers(venice)).toList()
        val streamed = body(server.takeRequest())
        assertTrue(streamed.get("prompt_cache_key").asString in today + streamId.at(System.currentTimeMillis()))
        assertTrue(streamed.get("prompt_cache_key").asString.matches(Regex("her-[0-9a-f]{24}")))
        // His decision 7 is off until he makes it: the host keeps its own default.
        assertFalse(streamed.has("prompt_cache_retention"))

        // A call of hers that waits for the whole reply carries the same key.
        provider.complete(hers(venice))
        assertEquals(streamed.get("prompt_cache_key"), body(server.takeRequest()).get("prompt_cache_key"))

        settings.updateConfig { it.copy(personaPromptCacheExtended = true) }
        // Once he chose it, a moment of her own with text alone asks for it, streamed or whole.
        provider.streamComplete(hers(venice).copy(ownMoment = true)).toList()
        assertEquals("extended", body(server.takeRequest()).get("prompt_cache_retention").asString)
        provider.complete(hers(venice).copy(ownMoment = true))
        assertEquals("extended", body(server.takeRequest()).get("prompt_cache_retention").asString)
        // Her reply to him, and a moment with a picture on it, stay on the host's default.
        provider.streamComplete(hers(venice)).toList()
        val reply = body(server.takeRequest())
        assertTrue(reply.has("prompt_cache_key"))
        assertFalse(reply.has("prompt_cache_retention"))
        val withPicture = hers(venice).copy(ownMoment = true).let { it.copy(messages = it.messages.map { m -> m.copy(imageBase64 = "aGk=") }) }
        provider.streamComplete(withPicture).toList()
        assertFalse(body(server.takeRequest()).has("prompt_cache_retention"))

        // Not hers, or not at Venice: nothing of the kind.
        provider.streamComplete(request(venice)).toList()
        val stock = body(server.takeRequest())
        assertFalse(stock.has("prompt_cache_key"))
        assertFalse(stock.has("prompt_cache_retention"))
        provider.streamComplete(hers()).toList()
        val elsewhere = body(server.takeRequest())
        assertFalse(elsewhere.has("prompt_cache_key"))
        assertFalse(elsewhere.has("prompt_cache_retention"))

        // The owner's own options are laid over them.
        settings.updateConfig { it.copy(extraBodyParams = mapOf(provider.name to """{"prompt_cache_retention":"24h"}""")) }
        provider.streamComplete(hers(venice)).toList()
        assertEquals("24h", body(server.takeRequest()).get("prompt_cache_retention").asString)
    }

    @Test
    fun `the encrypted route is not streamed, everything else in the clear is`() = runBlocking {
        assertFalse(provider.streamsLiveFor(request(venice, model = "e2ee-test-model")))
        assertTrue(provider.streamsLiveFor(request(venice)))
        assertTrue(provider.streamsLiveFor(request().copy(model = null)))
    }

    @Test
    fun `her calls ride one warm connection, kept apart from the app's other traffic`() = runBlocking {
        val authority = HeldCertificate.Builder().certificateAuthority(0).build()
        val certificate = HeldCertificate.Builder()
            .commonName("localhost")
            .addSubjectAlternativeName("localhost")
            .addSubjectAlternativeName("127.0.0.1")
            .signedBy(authority)
            .build()
        val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(authority.certificate).build()
        val tls = newServer {
            it.useHttps(serverCertificates.sslSocketFactory())
            it.protocols = listOf(Protocol.HTTP_2, Protocol.HTTP_1_1)
        }
        repeat(2) { tls.enqueue(events(fixture("split_words.sse"))) }
        val trusting = AppModule.provideOkHttpClient().newBuilder()
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .build()
        val warm = CustomOpenAIProvider(trusting, settings, streamId)
        val endpoint = tls.url("/v1").newBuilder().host("127.0.0.1").build().toString()

        warm.streamComplete(request(endpoint)).toList()
        warm.streamComplete(request(endpoint)).toList()
        val first = tls.takeRequest()
        val second = tls.takeRequest()

        // The second call found the first one's connection still open.
        assertEquals(first.connectionIndex, second.connectionIndex)
        assertEquals(1, second.exchangeIndex)
        val config = LLMConfig()
        assertTrue(warm.brainClient(config).connectionPool === warm.brainClient(config).connectionPool)
        assertFalse(warm.brainClient(config).connectionPool === trusting.connectionPool)
        // HTTP/2 is offered; the host picks it where it speaks it (this test's JVM may not).
        assertTrue(Protocol.HTTP_2 in warm.brainClient(config).protocols)
        assertEquals(5L, CustomOpenAIProvider.KEEP_WARM_MINUTES)
    }

    private fun newSettingsRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-stream-test")
                    .resolve("settings.preferences_pb")
                    .toFile()
            }
        ),
        providerCredentialStore = EmptyProviderCredentialStore(),
        runStartupMigration = false
    )

    /** The requests under test carry their own credential, so nothing is stored. */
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
