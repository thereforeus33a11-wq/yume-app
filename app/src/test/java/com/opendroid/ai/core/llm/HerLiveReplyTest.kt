package com.opendroid.ai.core.llm

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.opendroid.ai.core.life.OwnCall
import com.opendroid.ai.core.life.OwnPurpose
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.llm.providers.CustomOpenAIProvider
import com.opendroid.ai.core.persona.PersonaLiveSpeech
import com.opendroid.ai.core.security.CredentialStoreResult
import com.opendroid.ai.core.security.ProviderCredentialId
import com.opendroid.ai.core.security.ProviderCredentialRecoveryState
import com.opendroid.ai.core.security.ProviderCredentialStore
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import com.opendroid.ai.data.repository.SettingsRepository
import com.opendroid.ai.di.AppModule
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import okio.BufferedSink
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Her reply from her brain in the clear, through the one gate every reply passes
 * ([WrappedLLMProvider]) and into her voice ([PersonaLiveSpeech]), as the chat loop wires
 * them: her voice starts on her first sentence while her brain is still writing, and a
 * refusal at the start of the stream never reaches her voice at all.
 */
class HerLiveReplyTest {

    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val custom = "Custom OpenAI Compatible"
    private val model = "xiaomi-mimo-v2-6-flash"
    private var config = LLMConfig(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to model),
        apiKeys = mapOf(custom to "sk-test-0123456789abcdef"),
        customEndpoints = mapOf(custom to server.url("/v1").toString())
    )
    private val ties = mutableListOf<String>()
    private val brain = WrappedLLMProvider(
        delegate = CustomOpenAIProvider(AppModule.provideOkHttpClient(), newSettingsRepository()),
        configProvider = { config },
        tieKey = { provider, endpoint, key ->
            ties += provider
            config = config.withKeyTiedTo(provider, endpoint, key)
        }
    )

    @After
    fun tearDown() {
        server.close()
    }

    private fun hers(outcome: ReplyOutcome? = null) = LLMRequest(
        systemPrompt = "her card",
        messages = listOf(ChatMessage("1", "where were you", ChatMessage.Sender.USER)),
        responseFormat = ResponseFormat.TEXT,
        persona = true,
        outcome = outcome
    )

    private fun piece(text: String) = """data: {"choices":[{"index":0,"delta":{"content":${com.google.gson.Gson().toJson(text)}},"finish_reason":null}]}""" + "\n\n"

    private val end = """data: {"choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}""" + "\n\n" +
        """data: {"choices":[],"usage":{"prompt_tokens":25013,"completion_tokens":41,"prompt_tokens_details":{"cached_tokens":24576}}}""" + "\n\n" +
        "data: [DONE]\n\n"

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

    /** What the chat loop does with her reply: every piece goes to her voice as the reply so far. */
    private suspend fun speakAlong(stream: Flow<String>, onSaid: (String) -> Unit = {}): Pair<String, List<String>> {
        val said = mutableListOf<String>()
        val voice = PersonaLiveSpeech { line ->
            said += line
            onSaid(line)
        }
        var streamed = ""
        stream.collect { piece ->
            streamed += piece
            voice.onStreamed(streamed)
        }
        voice.rest(streamed)?.let { said += it }
        return streamed to said
    }

    @Test
    fun `her voice starts on her first sentence while her brain is still writing the rest`() = runBlocking {
        val gate = CountDownLatch(1)
        val heldBack = AtomicBoolean(true)
        server.enqueue(held(piece("hey") + piece(" you. wh") + piece("ere were you"), piece(" all day?") + end, gate, heldBack))
        val spokenWhileHeld = mutableListOf<Boolean>()

        val (reply, said) = withTimeout(8_000) {
            speakAlong(brain.streamComplete(hers())) { _ ->
                spokenWhileHeld += heldBack.get()
                gate.countDown()
            }
        }

        assertEquals("hey you. where were you all day?", reply)
        assertEquals(listOf("hey you.", "where were you all day?"), said)
        // Her first sentence was in her voice before her brain had sent the rest.
        assertEquals(true, spokenWhileHeld.first())
        assertTrue(brain.streamsLiveFor(hers()))
    }

    @Test
    fun `a refusal at the start of the stream stops her voice before the first sentence plays`() = runBlocking {
        // The model declining in its own field, and a host's stock refusal written as text.
        val refusals = listOf(
            """data: {"choices":[{"index":0,"delta":{"refusal":"I'm sorry, but I can't help with that."},"finish_reason":null}]}""" + "\n\n" + end,
            piece("I'm sorry, ") + piece("but I can't ") + piece("help with that.") + piece(" I'd be happy to help with something else.") + end
        )
        for (body in refusals) {
            server.enqueue(events(body))
            val said = mutableListOf<String>()
            val handedOn = mutableListOf<String>()

            val failure = runCatching {
                speakAlong(brain.streamComplete(hers().copy(retryPolicy = RetryPolicy.NONE))) { said += it }
            }.onSuccess { handedOn += it.first }.exceptionOrNull() as? LLMException

            assertEquals(LLMError.ProviderRefused, failure?.error)
            assertEquals(emptyList<String>(), said)
            assertEquals(emptyList<String>(), handedOn)
        }
        // A line of hers that only opens the way a refusal does is hers, and is said.
        server.enqueue(events(piece("I can't do that. ") + piece("nails wet") + end))
        val (reply, said) = speakAlong(brain.streamComplete(hers()))
        assertEquals("I can't do that. nails wet", reply)
        assertEquals("I can't do that. nails wet", said.joinToString(" "))
    }

    @Test
    fun `the counts of a live reply, the cached ones among them, reach the ledger of her own calls, and the key is tied to the host that answered`() = runBlocking {
        server.enqueue(events(piece("mm. ") + piece("still here") + end))
        val recorded = mutableListOf<List<Int?>>()
        val mark = object : OwnCall.Sink {
            override fun record(purpose: OwnPurpose, model: String, promptTokens: Int?, completionTokens: Int?, ok: Boolean) {
                throw AssertionError("a call whose host gave cache counts is written with them")
            }

            override fun recordWithCache(purpose: OwnPurpose, model: String, promptTokens: Int?, completionTokens: Int?, cachedTokens: Int?, ok: Boolean) {
                recorded += listOf(promptTokens, completionTokens, cachedTokens)
            }
        }

        val text = withContext(OwnCall(OwnPurpose.MOMENT, mark)) {
            brain.streamComplete(hers().copy(ownMoment = true)).toList().joinToString("")
        }

        assertEquals("mm. still here", text)
        assertEquals(listOf(listOf<Int?>(25013, 41, 24576)), recorded)
        assertEquals(listOf(custom), ties)
    }

    @Test
    fun `a model served from an enclave is asked for its whole reply and checked before any of it is shown`() = runBlocking {
        var streamed = 0
        var completed = 0
        val enclaveRoute = object : LLMProvider {
            override val name = custom
            override val availableModels = emptyList<String>()
            override val streamsLive = true
            override suspend fun streamsLiveFor(request: LLMRequest) = request.model?.startsWith("e2ee-") != true
            override suspend fun complete(request: LLMRequest): LLMResponse {
                completed++
                return LLMResponse("I'm sorry, but I can't assist with that request.", 0, request.model.orEmpty(), name, 1)
            }
            override fun streamComplete(request: LLMRequest): Flow<String> = flow {
                streamed++
                emit("never")
            }
            override suspend fun isAvailable() = true
        }
        val atTheEnclave = config.copy(
            selectedModels = mapOf(custom to "e2ee-her-model"),
            customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
        )
        val wrapped = WrappedLLMProvider(enclaveRoute, { atTheEnclave })

        assertFalse(wrapped.streamsLiveFor(hers()))
        val failure = runCatching { wrapped.streamComplete(hers()).toList() }.exceptionOrNull() as? LLMException
        assertEquals(LLMError.ProviderRefused, failure?.error)
        assertEquals(0, streamed)
        assertEquals(1, completed)
        // The model he names for her decides, as it does where the reply is sent.
        assertTrue(wrapped.streamsLiveFor(hers().copy(modelOverride = "plain-model")))
    }

    @Test
    fun `a live reply that stopped at the limit before a word is said as that, also when nobody asked how it ended`() {
        val live = object : LLMProvider {
            override val name = "On-Device AI"
            override val availableModels = emptyList<String>()
            override val streamsLive = true
            override suspend fun complete(request: LLMRequest): LLMResponse = throw AssertionError("streamed")
            override fun streamComplete(request: LLMRequest): Flow<String> = flow {
                emit("<think>")
                emit("still going")
                request.outcome?.finishReason = FinishReason.LENGTH
            }
            override suspend fun isAvailable() = true
        }
        val wrapped = WrappedLLMProvider(live, { LLMConfig(routePolicy = RoutePolicy.ANY, activeProvider = "On-Device AI") })

        val failure = runCatching { runBlocking { wrapped.streamComplete(hers().copy(retryPolicy = RetryPolicy.NONE)).toList() } }.exceptionOrNull()

        assertEquals(LLMError.ReplyLimitReached, (failure as? LLMException)?.error)
    }

    private fun newSettingsRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-live-reply-test")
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
