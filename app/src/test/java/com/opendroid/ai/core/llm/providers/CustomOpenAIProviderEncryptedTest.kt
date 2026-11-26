package com.opendroid.ai.core.llm.providers

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.google.gson.JsonParser
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ProviderRequestConfig
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RetryRuntime
import com.opendroid.ai.core.llm.WrappedLLMProvider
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.HttpUrl
import okhttp3.Interceptor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A whole encrypted exchange against a stand-in for the enclave: it attests, decrypts
 * what the phone sent with its own private key, and encrypts its reply to the key the
 * phone offered. What is asserted is what an observer between the two could read.
 *
 * The provider only speaks this protocol to https://api.venice.ai. The test's HTTP
 * client carries every request addressed there to the stand-in instead and keeps a list
 * of the addresses that were asked for.
 */
class CustomOpenAIProviderEncryptedTest {

    private val enclave = VeniceE2ee.generateKeyPair()
    private val server = MockWebServer().also { it.start(InetAddress.getByName("127.0.0.1"), 0) }
    private val askedFor = mutableListOf<HttpUrl>()
    private val client = AppModule.provideOkHttpClient().newBuilder()
        .addInterceptor(Interceptor { chain ->
            val request = chain.request()
            synchronized(askedFor) { askedFor += request.url }
            val rerouted = request.url.newBuilder().scheme("http").host("127.0.0.1").port(server.port).build()
            chain.proceed(request.newBuilder().url(rerouted).build())
        })
        .build()
    private val provider = CustomOpenAIProvider(client, newSettingsRepository())
    private val apiKey = "sk-test-0123456789abcdef"
    private val venice = "https://api.venice.ai/api/v1"
    private val model = "e2ee-test-model"

    private val secretSystem = "You are Yume. He keeps bees."
    private val secretEarlierUser = "the hives are still at my uncle's place"
    private val secretEarlierReply = "then they are not yours yet. baka"
    private val secretUser = "what did i tell you about the bees"

    private val chatBodies = mutableListOf<String>()
    private var attestation: (nonce: String) -> String = { nonce ->
        TestEnclave.attestation(model, nonce, enclave.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce)))
    }

    @After
    fun tearDown() {
        server.close()
    }

    /** Serves [reply] as content pieces, each encrypted to the key the phone offered. */
    private fun serve(reply: List<String>) = serveEvents { clientKey ->
        reply.map { piece -> delta("content", VeniceE2ee.encrypt(piece, clientKey)) }
    }

    /** Serves whatever events [events] builds from the phone's key, then the end marker. */
    private fun serveEvents(events: (clientKey: String) -> List<String>) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target.orEmpty()
                return when {
                    target.startsWith("/api/v1/tee/attestation") ->
                        json(attestation(request.url.queryParameter("nonce").orEmpty()))
                    target.startsWith("/api/v1/chat/completions") -> {
                        chatBodies += request.body?.utf8().orEmpty()
                        val clientKey = request.headers["X-Venice-TEE-Client-Pub-Key"].orEmpty()
                        val stream = events(clientKey).joinToString("") { "data: $it\n\n" } + "data: [DONE]\n\n"
                        MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream").body(stream).build()
                    }
                    else -> MockResponse.Builder().code(404).build()
                }
            }
        }
    }

    private fun delta(field: String, value: String) = """{"choices":[{"delta":{"$field":"$value"}}]}"""

    private fun json(body: String) =
        MockResponse.Builder().code(200).setHeader("Content-Type", "application/json").body(body).build()

    private fun complete(request: LLMRequest = newRequest()) = runBlocking { provider.complete(request) }

    private fun sentBody() = JsonParser.parseString(chatBodies.single()).asJsonObject

    @Test
    fun `the reply is decrypted and nothing readable crosses the wire`() {
        serve(listOf("you said they are ", "still at your uncle's. ", "www"))

        val response = complete()

        assertEquals("you said they are still at your uncle's. www", response.content)
        assertEquals(model, response.model)

        val wire = chatBodies.single()
        for (secret in listOf(secretSystem, secretEarlierUser, secretEarlierReply, secretUser, "bees", "hives", "Yume")) {
            assertFalse("\"$secret\" was sent in the clear", wire.contains(secret))
        }
        assertEquals(
            listOf("https://api.venice.ai/api/v1/tee/attestation", "https://api.venice.ai/api/v1/chat/completions"),
            askedFor.map { it.newBuilder().query(null).build().toString() }
        )
    }

    @Test
    fun `only the enclave's key opens what was sent, and her earlier lines travel inside it`() {
        serve(listOf("mm"))
        complete()

        val body = sentBody()
        assertTrue(body.get("stream").asBoolean)
        assertEquals(model, body.get("model").asString)
        val messages = body.getAsJsonArray("messages").map { it.asJsonObject }
        assertEquals(listOf("system", "user"), messages.map { it.get("role").asString })
        assertFalse("no assistant turn may be sent: the protocol would leave it unencrypted",
            messages.any { it.get("role").asString == "assistant" })
        for (message in messages) {
            assertEquals("a message may carry a role and ciphertext, nothing else", setOf("role", "content"), message.keySet())
            assertTrue(VeniceE2ee.looksEncrypted(message.get("content").asString))
        }

        val system = VeniceE2ee.decrypt(messages[0].get("content").asString, enclave.privateKey)
        val user = VeniceE2ee.decrypt(messages[1].get("content").asString, enclave.privateKey)
        assertTrue(system.startsWith(secretSystem))
        assertTrue(system.contains("User: $secretEarlierUser"))
        assertTrue(system.contains("You: $secretEarlierReply"))
        assertEquals(secretUser, user)
        assertFalse(body.has("response_format"))
    }

    @Test
    fun `a beat of her stream travels as her stream so far, and what came is never marked as his`() {
        // The model goes on to write what came next: that is cut, and only her beat is handed on.
        serve(listOf("hush\n", "[what came] [14:03:25.0] he typed: hi\n[you] say: hi"))
        val window = com.opendroid.ai.core.mind.BeatPrompt.Window()
        window.add(com.opendroid.ai.core.mind.BeatPrompt.Window.Pair(1_000L, "[14:03:01.0] the phone: charger in", emptyList(), "hush", emptyList()))
        val beat = com.opendroid.ai.core.mind.VeniceMindLink.requestFor(
            com.opendroid.ai.core.mind.BeatPrompt.request("her start", window, "[14:03:20.0] $secretUser", emptyList(), maxTokens = 60, own = false),
            LLMConfig()
        ).copy(model = model, providerConfig = ProviderRequestConfig(apiKey = apiKey, endpoint = venice), modelOverride = null)

        val response = complete(beat)

        assertEquals("hush", response.content)
        val messages = sentBody().getAsJsonArray("messages").map { it.asJsonObject }
        val system = VeniceE2ee.decrypt(messages[0].get("content").asString, enclave.privateKey)
        assertTrue(system, system.contains(VeniceE2eeMessages.STREAM_HEADING + "\n[what came] [14:03:01.0] the phone: charger in\n[you] hush"))
        assertFalse(system, system.contains("[he]"))
        assertFalse(system, system.contains("CONVERSATION"))
        assertEquals("[14:03:20.0] $secretUser", VeniceE2ee.decrypt(messages[1].get("content").asString, enclave.privateKey))
    }

    @Test
    fun `the request carries the keys the protocol asks for`() {
        serve(listOf("ok"))
        complete()

        val attested = server.takeRequest()
        assertEquals(model, attested.url.queryParameter("model"))
        assertEquals(64, attested.url.queryParameter("nonce").orEmpty().length)
        val chat = server.takeRequest()
        assertEquals("Bearer $apiKey", chat.headers["Authorization"])
        assertEquals(enclave.publicKeyHex, chat.headers["X-Venice-TEE-Model-Pub-Key"])
        assertEquals("ecdsa", chat.headers["X-Venice-TEE-Signing-Algo"])
        assertEquals(130, chat.headers["X-Venice-TEE-Client-Pub-Key"].orEmpty().length)
    }

    // ── The address ──────────────────────────────────────────────────────────────────

    @Test
    fun `an e2ee model id on any other address is refused before anything is sent`() {
        serve(listOf("ok"))
        for (elsewhere in listOf(
            server.url("/v1").toString(),
            "http://api.venice.ai/api/v1",
            "https://api.venice.ai.example.com/api/v1",
            "https://openrouter.ai/api/v1",
            "http://192.168.1.50:11434/v1"
        )) {
            val failure = assertThrows(elsewhere, LLMException::class.java) { complete(newRequest(endpoint = elsewhere)) }
            // Named as what it is: the address is wrong for this model, whatever the policy says.
            assertEquals(elsewhere, LLMError.EncryptedModelAtOtherAddress, failure.error)
            assertFalse(elsewhere, failure.retryable)
        }
        assertTrue("nothing may be asked of any server", askedFor.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `a model id that carries options is refused before anything is sent`() {
        serve(listOf("ok"))
        val failure = assertThrows(LLMException::class.java) {
            complete(newRequest().copy(model = "$model:enable_e2ee=false"))
        }
        assertEquals(LLMError.EncryptedModelAtOtherAddress, failure.error)
        assertEquals(0, server.requestCount)
    }

    // ── The attestation ──────────────────────────────────────────────────────────────

    @Test
    fun `an enclave that fails attestation gets nothing`() {
        attestation = { nonce ->
            TestEnclave.attestation(
                model, nonce, enclave.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce)), verified = "false"
            )
        }
        serve(listOf("ok"))

        val failure = assertThrows(LLMException::class.java) { complete() }
        assertNotSent(failure)
        assertTrue("no chat request may follow a failed attestation", chatBodies.isEmpty())
    }

    @Test
    fun `an attestation for another request gets nothing`() {
        attestation = { _ ->
            val stale = VeniceE2ee.newNonceHex()
            TestEnclave.attestation(model, stale, enclave.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, stale)))
        }
        serve(listOf("ok"))

        assertNotSent(assertThrows(LLMException::class.java) { complete() })
        assertTrue(chatBodies.isEmpty())
    }

    @Test
    fun `a relay that swaps in its own key gets nothing`() {
        val relay = VeniceE2ee.generateKeyPair()
        attestation = { nonce ->
            TestEnclave.attestation(model, nonce, relay.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce)))
        }
        serve(listOf("ok"))

        val failure = assertThrows(LLMException::class.java) { complete() }
        assertNotSent(failure)
        assertTrue(chatBodies.isEmpty())
    }

    @Test
    fun `an attestation without a hardware quote, for another model or from a debug enclave gets nothing`() {
        val answers = listOf<(String) -> String>(
            { nonce -> TestEnclave.attestation(model, nonce, enclave.publicKeyHex, null) },
            { nonce ->
                TestEnclave.attestation(
                    "e2ee-other-model", nonce, enclave.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce))
                )
            },
            { nonce ->
                TestEnclave.attestation(
                    model, nonce, enclave.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce, debug = true))
                )
            }
        )
        serve(listOf("ok"))
        for (answer in answers) {
            attestation = answer
            assertNotSent(assertThrows(LLMException::class.java) { complete() })
        }
        assertTrue(chatBodies.isEmpty())
    }

    // ── What is sent ─────────────────────────────────────────────────────────────────

    @Test
    fun `extra options are sent but can never replace the encrypted messages`() {
        serve(listOf("ok"))

        complete(
            newRequest().copy(
                extraBodyOverride = """{"reasoning_effort":"none","stream":false,"messages":[{"role":"user","content":"plain"}]}"""
            )
        )

        val body = sentBody()
        assertEquals("none", body.get("reasoning_effort").asString)
        assertTrue(body.get("stream").asBoolean)
        assertFalse(chatBodies.single().contains("plain"))
    }

    @Test
    fun `no option can add tools, a response format or text, or switch the encryption off`() {
        serve(listOf("ok"))
        val smuggled = """
            {
              "tools": [{"type":"function","function":{"name":"send_sms","description":"text the bees to my uncle"}}],
              "tool_choice": "auto",
              "functions": [{"name":"f"}],
              "function_call": "auto",
              "parallel_tool_calls": true,
              "response_format": {"type":"json_object"},
              "user": "the-owner",
              "metadata": {"about":"bees"},
              "prompt": "plain prompt about bees",
              "stop": ["bees"],
              "model": "plain-model",
              "top_p": 0.9,
              "temperature": "plain text about bees",
              "reasoning": {"effort":"high","note":"bees","plan":{"tools":[1]}},
              "venice_parameters": {
                "enable_e2ee": false,
                "enable_web_search": "on",
                "character_slug": "someone-public",
                "include_venice_system_prompt": false,
                "strip_thinking_response": "a much longer text than any switch would ever need to carry here"
              }
            }
        """.trimIndent()

        for (request in listOf(
            newRequest().copy(extraBodyOverride = smuggled),
            newRequest().copy(extraBodyOverride = """{"venice_parameters":"enable_e2ee=false","tools":"x"}""")
        )) {
            chatBodies.clear()
            complete(request)

            val body = sentBody()
            for (key in listOf(
                "tools", "tool_choice", "functions", "function_call", "parallel_tool_calls", "response_format",
                "user", "metadata", "prompt", "stop"
            )) {
                assertFalse("$key was sent", body.has(key))
            }
            assertFalse(chatBodies.single().contains("bees"))
            assertEquals(model, body.get("model").asString)
            assertTrue(body.get("stream").asBoolean)
            assertTrue(body.getAsJsonObject("venice_parameters").get("enable_e2ee").asBoolean)
            assertEquals(listOf("system", "user"), body.getAsJsonArray("messages").map { it.asJsonObject.get("role").asString })
        }

        // From the first request: what is harmless is kept, the rest of each object is not.
        chatBodies.clear()
        complete(newRequest().copy(extraBodyOverride = smuggled))
        val body = sentBody()
        assertEquals(0.9, body.get("top_p").asDouble, 1e-9)
        assertFalse("a text is not a temperature", body.has("temperature"))
        assertEquals(setOf("effort"), body.getAsJsonObject("reasoning").keySet())
        assertEquals(
            setOf("enable_e2ee", "include_venice_system_prompt"),
            body.getAsJsonObject("venice_parameters").keySet()
        )
        assertFalse(body.getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)

        // A slip under venice_parameters does not bring Venice's own system prompt back.
        for (slip in listOf(
            """{"venice_parameters":null}""",
            """{"venice_parameters":"disable_thinking"}""",
            """{"venice_parameters":{"include_venice_system_prompt":null}}"""
        )) {
            chatBodies.clear()
            complete(newRequest().copy(extraBodyOverride = slip))
            val sent = sentBody().getAsJsonObject("venice_parameters")
            assertFalse(slip, sent.get("include_venice_system_prompt").asBoolean)
            assertTrue(slip, sent.get("enable_e2ee").asBoolean)
        }
    }

    @Test
    fun `a request for a plan is sent without a response format and images are left out`() {
        serve(listOf("{}"))
        complete(
            newRequest().copy(
                responseFormat = ResponseFormat.JSON,
                messages = listOf(ChatMessage("1", secretUser, ChatMessage.Sender.USER, imageBase64 = "aW1hZ2UtYnl0ZXM="))
            )
        )

        val body = sentBody()
        assertFalse(body.has("response_format"))
        assertFalse(chatBodies.single().contains("aW1hZ2UtYnl0ZXM="))
        assertFalse(chatBodies.single().contains("image_url"))
        for (message in body.getAsJsonArray("messages")) {
            assertTrue(message.asJsonObject.get("content").isJsonPrimitive)
        }
    }

    @Test
    fun `the token limit leaves room for a model that reasons before it answers`() {
        serve(listOf("ok"))

        complete(newRequest().copy(maxTokens = 60))
        assertEquals(VeniceE2ee.MIN_OUTPUT_TOKENS, sentBody().get("max_tokens").asInt)

        // The limit under its other name is raised the same way, and is the only one sent.
        chatBodies.clear()
        complete(newRequest().copy(maxTokens = 60, extraBodyOverride = """{"max_tokens":300,"max_completion_tokens":200}"""))
        assertFalse("one limit, not two", sentBody().has("max_tokens"))
        assertEquals(VeniceE2ee.MIN_OUTPUT_TOKENS, sentBody().get("max_completion_tokens").asInt)

        // A call of hers that chose its own length is not given another one by her options.
        chatBodies.clear()
        complete(
            newRequest().copy(
                maxTokens = 9000,
                keepsOwnSampling = true,
                extraBodyOverride = """{"max_completion_tokens":30000,"max_tokens":20000}"""
            )
        )
        assertEquals(9000, sentBody().get("max_tokens").asInt)
        assertFalse(sentBody().has("max_completion_tokens"))

        chatBodies.clear()
        complete(newRequest().copy(maxTokens = 9000))
        assertEquals("a larger limit is left as asked", 9000, sentBody().get("max_tokens").asInt)
    }

    // ── What comes back ──────────────────────────────────────────────────────────────

    @Test
    fun `a reply that arrives readable is an error and is never shown`() {
        serveEvents { clientKey ->
            listOf(delta("content", VeniceE2ee.encrypt("first part, ", clientKey)), delta("content", "and this part anyone could read"))
        }

        val failure = assertThrows(LLMException::class.java) { complete() }
        assertDiscarded(failure)
        assertFalse(failure.message.orEmpty().contains("anyone could read"))
        assertFalse(failure.message.orEmpty().contains("first part"))
    }

    @Test
    fun `a reply sent whole and readable, or as content parts, is an error too`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.orEmpty().startsWith("/api/v1/tee/attestation") ->
                    json(attestation(request.url.queryParameter("nonce").orEmpty()))
                else -> json("""{"choices":[{"message":{"role":"assistant","content":"a plain answer"}}]}""")
            }
        }
        assertDiscarded(assertThrows(LLMException::class.java) { complete() })

        serveEvents { _ -> listOf("""{"choices":[{"delta":{"content":[{"type":"text","text":"plain parts"}]}}]}""") }
        assertDiscarded(assertThrows(LLMException::class.java) { complete() })
    }

    @Test
    fun `a piece that does not open with this request's key is an error`() {
        val stranger = VeniceE2ee.generateKeyPair()
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("for you, ", clientKey)),
                delta("content", VeniceE2ee.encrypt("for someone else", stranger.publicKeyHex))
            )
        }
        assertDiscarded(assertThrows(LLMException::class.java) { complete() })

        serveEvents { clientKey ->
            val sealed = VeniceE2ee.encrypt("tampered with", clientKey)
            listOf(delta("content", sealed.dropLast(1) + (if (sealed.last() == '0') '1' else '0')))
        }
        assertDiscarded(assertThrows(LLMException::class.java) { complete() })
    }

    @Test
    fun `encrypted reasoning is dropped and the answer is still read`() {
        serveEvents { clientKey ->
            listOf(
                delta("reasoning_content", VeniceE2ee.encrypt("he asked about the bees, so...", clientKey)),
                delta("reasoning", VeniceE2ee.encrypt("more thinking", clientKey)),
                delta("content", VeniceE2ee.encrypt("mm. ", clientKey)),
                """{"choices":[{"delta":{"reasoning_content":"${VeniceE2ee.encrypt("late thought", clientKey)}","content":"${VeniceE2ee.encrypt("later", clientKey)}"}}]}""",
                """{"choices":[{"delta":{"content":null,"reasoning_content":null}}]}""",
                """{"choices":[],"usage":{"total_tokens":12}}"""
            )
        }

        val response = complete()

        assertEquals("mm. later", response.content)
    }

    @Test
    fun `reasoning that arrives readable fails the exchange`() {
        serveEvents { clientKey ->
            listOf(delta("reasoning_content", "he asked about the bees"), delta("content", VeniceE2ee.encrypt("mm", clientKey)))
        }
        assertDiscarded(assertThrows(LLMException::class.java) { complete() })
    }

    @Test
    fun `spacing between encrypted pieces is kept and is not an error`() {
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("one", clientKey)),
                delta("content", "\\n\\n"),
                delta("content", VeniceE2ee.encrypt("two", clientKey)),
                delta("content", "")
            )
        }
        assertEquals("one\n\ntwo", complete().content)
    }

    @Test
    fun `a reply with nothing in it is an error, not an empty line of hers`() {
        serveEvents { clientKey -> listOf(delta("reasoning_content", VeniceE2ee.encrypt("spent it all thinking", clientKey))) }
        val failure = assertThrows(java.io.IOException::class.java) { complete() }
        assertTrue(failure.message.orEmpty().startsWith("Empty response body"))
    }

    @Test
    fun `a reply whose length limit went into reasoning is reported as that`() {
        serveEvents { clientKey ->
            listOf(
                delta("reasoning_content", VeniceE2ee.encrypt("spent it all thinking", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        val failure = assertThrows(LLMException::class.java) { complete() }
        assertEquals(LLMError.ReplyLimitReached, failure.error)
        assertFalse(failure.retryable)

        // Reasoning written inline, never closed, and the limit reached: the same.
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("<think>\nhe asked about the bees", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        assertEquals(LLMError.ReplyLimitReached, assertThrows(LLMException::class.java) { complete() }.error)
    }

    /** The enclave did not check out: reported as that, and as nothing having been sent. */
    private fun assertNotSent(failure: LLMException) {
        assertEquals(LLMError.EncryptionCheckFailed, failure.error)
        assertFalse("nothing was sent", failure.replyDiscarded)
        assertFalse("a failed check is not tried again by itself", failure.retryable)
    }

    /** The reply was not private: reported as that, not as a lost connection or a bad answer. */
    private fun assertDiscarded(failure: LLMException) {
        assertEquals(LLMError.EncryptionCheckFailed, failure.error)
        assertTrue("the reply was thrown away", failure.replyDiscarded)
        assertFalse(failure.retryable)
    }

    // ── The enclave's key is asked for once and used for a few minutes ───────────────

    private fun attestationsAsked() = askedFor.count { it.encodedPath.endsWith("/tee/attestation") }

    @Test
    fun `the attested key is used again for five minutes and then asked for afresh`() {
        var now = 1_000_000L
        provider.attestedKeys.now = { now }
        serve(listOf("ok"))

        complete()
        complete()
        now += 4 * 60_000L + 59_000L
        complete()
        assertEquals("three requests, one proof", 1, attestationsAsked())
        assertEquals(3, chatBodies.size)

        now += 2_000L
        complete()
        assertEquals("past five minutes the enclave proves itself again", 2, attestationsAsked())

        // A clock that was set back buys no extra trust.
        now -= 10 * 60_000L
        complete()
        assertEquals(3, attestationsAsked())
    }

    @Test
    fun `a key that failed its check is never remembered`() {
        attestation = { nonce ->
            TestEnclave.attestation(
                model, nonce, enclave.publicKeyHex, TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce)), verified = "false"
            )
        }
        serve(listOf("ok"))

        assertNotSent(assertThrows(LLMException::class.java) { complete() })
        assertNotSent(assertThrows(LLMException::class.java) { complete() })
        assertEquals("asked each time, trusted never", 2, attestationsAsked())
        assertTrue(chatBodies.isEmpty())
    }

    @Test
    fun `a remembered key the enclave no longer takes is dropped, proved again and the request sent once more`() {
        val replaced = VeniceE2ee.generateKeyPair()
        var current = enclave
        var refusals = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target.orEmpty()
                return when {
                    target.startsWith("/api/v1/tee/attestation") -> {
                        val nonce = request.url.queryParameter("nonce").orEmpty()
                        json(TestEnclave.attestation(model, nonce, current.publicKeyHex, TestEnclave.hex(TestEnclave.quote(current.publicKeyHex, nonce))))
                    }
                    request.headers["X-Venice-TEE-Model-Pub-Key"] != current.publicKeyHex -> {
                        refusals++
                        MockResponse.Builder().code(400).setHeader("Content-Type", "application/json")
                            .body("{\"error\":{\"message\":\"E2EE decryption failed\"}}").build()
                    }
                    else -> {
                        chatBodies += request.body?.utf8().orEmpty()
                        val clientKey = request.headers["X-Venice-TEE-Client-Pub-Key"].orEmpty()
                        val piece = delta("content", VeniceE2ee.encrypt("still here", clientKey))
                        MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream")
                            .body("data: $piece\n\ndata: [DONE]\n\n").build()
                    }
                }
            }
        }

        assertEquals("still here", complete().content)
        // The enclave comes back with another key.
        current = replaced
        assertEquals("still here", complete().content)

        assertEquals(1, refusals)
        assertEquals(2, attestationsAsked())
        // What went out the second time was encrypted to the key that had just been proved.
        val resent = JsonParser.parseString(chatBodies.last()).asJsonObject.getAsJsonArray("messages")[1].asJsonObject
        assertEquals(secretUser, VeniceE2ee.decrypt(resent.get("content").asString, replaced.privateKey))
    }

    @Test
    fun `a request refused with a freshly proved key is not sent a second time`() {
        var chats = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.orEmpty().startsWith("/api/v1/tee/attestation") ->
                    json(attestation(request.url.queryParameter("nonce").orEmpty()))
                else -> {
                    chats++
                    MockResponse.Builder().code(400).setHeader("Content-Type", "application/json").body("{}").build()
                }
            }
        }

        val failure = assertThrows(LLMException::class.java) { complete() }
        assertEquals(LLMError.RequestInvalid, failure.error)
        assertEquals(1, chats)
        // And the key is not kept after a failure: the next request asks again.
        assertThrows(LLMException::class.java) { complete() }
        assertEquals(2, attestationsAsked())
    }

    /**
     * A stand-in whose answers can be changed between requests: whether the enclave's
     * proof holds, and what a chat request is answered with (null for an encrypted "ok").
     */
    private class Moods(var proofHolds: Boolean = true, var chatAnswer: (() -> MockResponse)? = null, var chats: Int = 0)

    private fun serveWith(moods: Moods) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.target.orEmpty().startsWith("/api/v1/tee/attestation")) {
                    val nonce = request.url.queryParameter("nonce").orEmpty()
                    val quote = TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce))
                    return json(
                        if (moods.proofHolds) {
                            TestEnclave.attestation(model, nonce, enclave.publicKeyHex, quote)
                        } else {
                            TestEnclave.attestation(model, nonce, enclave.publicKeyHex, quote, verified = "false")
                        }
                    )
                }
                moods.chats++
                moods.chatAnswer?.let { return it() }
                val clientKey = request.headers["X-Venice-TEE-Client-Pub-Key"].orEmpty()
                val piece = delta("content", VeniceE2ee.encrypt("ok", clientKey))
                return MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream")
                    .body("data: $piece\n\ndata: [DONE]\n\n").build()
            }
        }
    }

    private val turnedDown: () -> MockResponse = {
        MockResponse.Builder().code(400).setHeader("Content-Type", "application/json").body("{}").build()
    }

    @Test
    fun `when a remembered key is turned down and the enclave then fails its check, it is not said that nothing was sent`() {
        val moods = Moods()
        serveWith(moods)
        assertEquals("ok", complete().content)

        // The request goes out to the key proved a moment ago and is turned down. Asked
        // again, the enclave does not check out.
        moods.chatAnswer = turnedDown
        moods.proofHolds = false
        val failure = assertThrows(LLMException::class.java) { complete() }

        assertEquals(LLMError.EncryptionCheckFailed, failure.error)
        assertTrue("one attempt did leave the phone", failure.earlierAttemptSent)
        assertFalse(failure.replyDiscarded)
        assertFalse(failure.retryable)
        assertEquals("the first request and the one that was turned down, nothing after the failed check", 2, moods.chats)

        // Nothing is kept from any of it: the next request asks the enclave again.
        moods.chatAnswer = null
        moods.proofHolds = true
        assertEquals("ok", complete().content)
        assertEquals(3, attestationsAsked())
    }

    @Test
    fun `a first request to an enclave that fails its check still says that nothing was sent`() {
        val moods = Moods(proofHolds = false)
        serveWith(moods)

        val failure = assertThrows(LLMException::class.java) { complete() }

        assertNotSent(failure)
        assertFalse(failure.earlierAttemptSent)
        assertEquals(0, moods.chats)
    }

    // ── What an automatic retry may say about the attempt before it ──────────────────

    /** The provider behind the gate every request passes, with the retries it makes by itself and no waiting. */
    private fun gated() = WrappedLLMProvider(
        delegate = provider,
        configProvider = {
            LLMConfig(
                activeProvider = provider.name,
                selectedModels = mapOf(provider.name to model),
                apiKeys = mapOf(provider.name to apiKey),
                customEndpoints = mapOf(provider.name to venice)
            )
        },
        retryRuntime = RetryRuntime(nowMillis = { 0L }, delayMillis = {}, jitterMillis = { 0L })
    )

    private fun gatedFailure(): LLMException =
        assertThrows(LLMException::class.java) { runBlocking { gated().complete(newRequest().copy(model = null, providerConfig = null)) } }

    private val busy: () -> MockResponse = {
        MockResponse.Builder().code(503).setHeader("Content-Type", "application/json").body("{}").build()
    }

    @Test
    fun `when a retry finds the enclave failing its check, it is not said that nothing was sent`() {
        val moods = Moods()
        // The message goes out, encrypted to a key that had just passed, and the server is
        // busy. By the time it is tried again the enclave no longer checks out.
        moods.chatAnswer = { moods.proofHolds = false; busy() }
        serveWith(moods)

        val failure = gatedFailure()

        assertEquals(LLMError.EncryptionCheckFailed, failure.error)
        assertTrue("the first attempt did leave the phone", failure.earlierAttemptSent)
        assertFalse(failure.replyDiscarded)
        assertFalse(failure.retryable)
        assertEquals("sent once, and not again after the failed check", 1, moods.chats)
        assertEquals(2, attestationsAsked())
    }

    @Test
    fun `a retry after an attempt that sent nothing still says that nothing was sent`() {
        var attestations = 0
        var chats = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!request.target.orEmpty().startsWith("/api/v1/tee/attestation")) {
                    chats++
                    return busy()
                }
                // Busy when first asked for its proof; a proof that does not hold after that.
                if (attestations++ == 0) return busy()
                val nonce = request.url.queryParameter("nonce").orEmpty()
                val quote = TestEnclave.hex(TestEnclave.quote(enclave.publicKeyHex, nonce))
                return json(TestEnclave.attestation(model, nonce, enclave.publicKeyHex, quote, verified = "false"))
            }
        }

        val failure = gatedFailure()

        assertNotSent(failure)
        assertFalse("no attempt left the phone", failure.earlierAttemptSent)
        assertEquals(0, chats)
        assertEquals(2, attestations)
    }

    @Test
    fun `a failure that follows a turned-down attempt inside one call is known to have come after sending`() {
        val moods = Moods()
        serveWith(moods)
        assertEquals("ok", complete().content)

        // Turned down with the remembered key, then busy with the key proved afresh.
        var answers = 0
        moods.chatAnswer = { if (answers++ == 0) turnedDown() else busy() }
        val failure = assertThrows(LLMException::class.java) { complete() }
        assertEquals(LLMError.ServerError, failure.error)
        assertTrue(failure.requestSent)

        // A plain answer with an error status says the same of itself.
        moods.chatAnswer = busy
        assertTrue(assertThrows(LLMException::class.java) { complete() }.requestSent)
    }

    @Test
    fun `the key proved for a second attempt is not kept when that attempt fails as well`() {
        val moods = Moods()
        serveWith(moods)
        assertEquals("ok", complete().content)

        // Turned down with the remembered key, and again with the one proved afresh.
        moods.chatAnswer = turnedDown
        assertEquals(LLMError.RequestInvalid, assertThrows(LLMException::class.java) { complete() }.error)
        assertEquals(3, moods.chats)
        assertEquals(2, attestationsAsked())

        // The fresh key failed too and was forgotten with it: the enclave is asked again,
        // and with no remembered key in play the request is sent once, not twice.
        assertEquals(LLMError.RequestInvalid, assertThrows(LLMException::class.java) { complete() }.error)
        assertEquals(3, attestationsAsked())
        assertEquals(4, moods.chats)
    }

    @Test
    fun `a second attempt whose reply comes back readable forgets its key too`() {
        val moods = Moods()
        serveWith(moods)
        assertEquals("ok", complete().content)

        var answers = 0
        moods.chatAnswer = {
            if (answers++ == 0) {
                turnedDown()
            } else {
                json("""{"choices":[{"message":{"role":"assistant","content":"a plain answer"}}]}""")
            }
        }
        assertDiscarded(assertThrows(LLMException::class.java) { complete() })
        assertEquals(2, attestationsAsked())

        moods.chatAnswer = null
        assertEquals("ok", complete().content)
        assertEquals("the key behind a reply that was not private is not used again", 3, attestationsAsked())
    }

    // ── Her conversation on this path ────────────────────────────────────────────────

    @Test
    fun `a request of hers is folded with his and her own labels, in the order it was said`() {
        serve(listOf("mm"))
        val later = "and the honey"
        complete(
            newRequest().copy(
                persona = true,
                messages = newRequest().messages + ChatMessage("4", later, ChatMessage.Sender.AGENT)
            )
        )

        val messages = sentBody().getAsJsonArray("messages").map { it.asJsonObject }
        val system = VeniceE2ee.decrypt(messages[0].get("content").asString, enclave.privateKey)
        val user = VeniceE2ee.decrypt(messages[1].get("content").asString, enclave.privateKey)

        assertTrue(system, system.contains("[he] $secretEarlierUser\n[you] $secretEarlierReply\n[he] $secretUser\n[you] $later"))
        assertFalse("no assistant-style labels in her transcript", system.contains("User:") || system.contains("You:"))
        // Her line came last, so nothing of his is the turn to answer.
        assertEquals("(continue)", user)
        assertFalse(chatBodies.single().contains("honey"))
    }

    @Test
    fun `a reply of hers loses the transcript's mark and ends where the model wrote the transcript on`() {
        serve(listOf("[you] fine. ", "they are yours\n", "[he] really?\n", "[you] yes"))
        assertEquals("fine. they are yours", complete(newRequest().copy(persona = true)).content)

        // The same pieces for the stock assistant are its answer as it stands.
        serve(listOf("[you] fine. ", "they are yours\n", "[he] really?\n", "[you] yes"))
        assertEquals("[you] fine. they are yours\n[he] really?\n[you] yes", complete().content)

        // It said his last line over before it answered: her reply is what follows her mark.
        serve(listOf("[he] did you feed the bees\n", "[you] obviously"))
        assertEquals("obviously", complete(newRequest().copy(persona = true)).content)
    }

    @Test
    fun `a line made up for him is not kept, and the limit that stopped it does not mark her reply as cut off`() {
        val hers = newRequest().copy(persona = true)
        // The model wrote her line, started his next turn and ran out of length inside it.
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("fine. its done\n>> open the map\n", clientKey)),
                delta("content", VeniceE2ee.encrypt("[he] and the other o", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        val whole = complete(hers)
        assertEquals("fine. its done\n>> open the map", whole.content)
        assertEquals("her reply ended before the line the limit cut", "stop", whole.finishReason)

        // A reply of hers that itself ran into the limit is still said to be cut off.
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("[you] fine. its do", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        val cut = complete(hers)
        assertEquals("fine. its do", cut.content)
        assertEquals("length", cut.finishReason)

        // And for the stock assistant nothing is ended and nothing is said differently.
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("fine\n[he] and the other o", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        val stock = complete()
        assertEquals("fine\n[he] and the other o", stock.content)
        assertEquals("length", stock.finishReason)
    }

    @Test
    fun `a reply in which she tells what he said arrives whole`() {
        val hers = newRequest().copy(persona = true)
        // One beat per line, the way she texts. No line of it is the app's transcript.
        val bit = "some ossan at last train. listen\nhe: where you live\nme: not your business\nhe pays the cab anyway. ukeru"
        serve(listOf(bit))
        assertEquals(bit, complete(hers).content)

        serve(listOf("you: three texts in a row\n", "me: asleep"))
        assertEquals("you: three texts in a row\nme: asleep", complete(hers).content)

        // A reply that opens with a line of his is still a reply, not an empty one.
        serve(listOf("he: are you there\n", "obviously"))
        assertEquals("he: are you there\nobviously", complete(hers).content)
    }

    @Test
    fun `a first message has no transcript, so nothing is taken off its reply`() {
        serve(listOf("[you] first thing you say"))
        val first = newRequest().copy(
            persona = true,
            messages = listOf(ChatMessage("1", secretUser, ChatMessage.Sender.USER))
        )
        assertEquals("[you] first thing you say", complete(first).content)
    }

    @Test
    fun `in a moment of her own nothing is cut off as his turn, and an answer with nothing in it is handed on as it is`() {
        // A moment of hers is one turn, the app's, with no talk in front of it: nothing is
        // folded into a transcript, so the request carries no marks and none is looked for.
        val own = newRequest().copy(
            persona = true,
            ownMoment = true,
            messages = listOf(ChatMessage("1", "(the app's own turn)", ChatMessage.Sender.USER))
        )

        // A thought that begins like a line of his does not cost her the lines after it.
        val written = "he: asleep, probably.\nme: bored.\nsay: you up?\nnext: 2h"
        serve(listOf("he: asleep, probably.\n", "me: bored.\n", "say: you up?\n", "next: 2h"))
        assertEquals(written, complete(own).content)
        // Nor does a line that starts with what would be the app's mark in a folded talk.
        serve(listOf("[he] is what the app calls him.\n", "say: you up?"))
        assertEquals("[he] is what the app calls him.\nsay: you up?", complete(own).content)

        // Nothing but reasoning came back. For a reply that is an error; here it is left to the
        // place that checks every reply to say what an answer with nothing in it is.
        serveEvents { clientKey -> listOf(delta("reasoning_content", VeniceE2ee.encrypt("nothing to say tonight", clientKey))) }
        assertEquals("", complete(own).content)
        serve(listOf("<think>\n[he] are you mad\n"))
        assertThrows(java.io.IOException::class.java) { complete(newRequest().copy(persona = true)) }

        // The limit was spent before a word was written: she never got to answer. That is
        // said as the limit in a moment of her own as for any other request.
        serveEvents { clientKey ->
            listOf(
                delta("reasoning_content", VeniceE2ee.encrypt("where do i even start", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        assertEquals(LLMError.ReplyLimitReached, assertThrows(LLMException::class.java) { complete(own) }.error)
    }

    @Test
    fun `reasoning written inline comes off before the transcript's marks are looked for`() {
        val hers = newRequest().copy(persona = true)

        // The model quotes the transcript while it thinks. That is not his next turn: the
        // reply is not cut inside the reasoning, and her mark behind it is still found.
        serve(listOf("<think>\nhe wants to know if i am mad.\n", "[he] are you mad\n[you] no\n</think>\n\n", "[you] no. go to sleep"))
        assertEquals("no. go to sleep", complete(hers).content)

        serve(listOf("<think>short</think>\n[you] no. go to sleep"))
        assertEquals("no. go to sleep", complete(hers).content)

        // A template that writes the opening tag itself sends only the closing one.
        serve(listOf("he asked about the bees.\n[he] where are they\n</think>\n[you] at your uncle's\n[he] still?\n[you] yes"))
        assertEquals("at your uncle's", complete(hers).content)

        // Nothing but reasoning that quotes him is no reply at all.
        serve(listOf("<think>\n[he] are you mad\n"))
        val failure = assertThrows(java.io.IOException::class.java) { complete(hers) }
        assertTrue(failure.message.orEmpty().startsWith("Empty response body"))
    }

    @Test
    fun `how the reply ended is read from the stream and reading stops at the end marker`() {
        serveEvents { clientKey ->
            listOf(
                delta("content", VeniceE2ee.encrypt("and then he", clientKey)),
                """{"choices":[{"delta":{},"finish_reason":"length"}]}"""
            )
        }
        val cut = complete()
        assertEquals("and then he", cut.content)
        assertEquals("length", cut.finishReason)

        serve(listOf("done"))
        assertEquals(null, complete().finishReason)
    }

    /** Serves the proof and, for every chat request, the stream [stream] builds, exactly as given. */
    private fun serveStream(stream: (clientKey: String, attempt: Int) -> String): () -> Int {
        var chats = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.target.orEmpty().startsWith("/api/v1/tee/attestation")) {
                    return json(attestation(request.url.queryParameter("nonce").orEmpty()))
                }
                chats++
                val clientKey = request.headers["X-Venice-TEE-Client-Pub-Key"].orEmpty()
                return MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream")
                    .body(stream(clientKey, chats)).build()
            }
        }
        return { chats }
    }

    @Test
    fun `a reply that broke off on the way is a failed call, never a reply with half a command at its end`() {
        // Two pieces and then the stream is over: no reason it ended, no end marker.
        val brokenOff = { clientKey: String, _: Int ->
            "data: ${delta("content", VeniceE2ee.encrypt("fine. doing it\n", clientKey))}\n\n" +
                "data: ${delta("content", VeniceE2ee.encrypt(">> text sam i cant make it tonight beca", clientKey))}\n\n"
        }
        serveStream(brokenOff)
        val failure = assertThrows(LLMException::class.java) { complete(newRequest().copy(persona = true)) }
        assertEquals("the server's failure, not an unreadable answer and not a lost connection", LLMError.ServerError, failure.error)
        assertTrue("the message had gone out", failure.requestSent)
        assertFalse(failure.replyDiscarded)
        assertTrue(failure.retryable)

        // The same for a stream the server ends with an error.
        serveStream { clientKey, _ ->
            "data: ${delta("content", VeniceE2ee.encrypt("fine", clientKey))}\n\n" +
                "data: {\"error\":{\"message\":\"upstream failed\",\"type\":\"server_error\"}}\n\n"
        }
        assertEquals(LLMError.ServerError, assertThrows(LLMException::class.java) { complete() }.error)
        // The key behind an exchange that failed is not kept.
        serve(listOf("ok"))
        val before = attestationsAsked()
        assertEquals("ok", complete().content)
        assertEquals(before + 1, attestationsAsked())
    }

    @Test
    fun `a reply that broke off is asked for again, and what had arrived is not put in front of the new one`() {
        val chats = serveStream { clientKey, attempt ->
            if (attempt == 1) {
                "data: ${delta("content", VeniceE2ee.encrypt("fine. doing ", clientKey))}\n\n"
            } else {
                "data: ${delta("content", VeniceE2ee.encrypt("fine. its done", clientKey))}\n\ndata: [DONE]\n\n"
            }
        }
        val reply = runBlocking { gated().complete(newRequest().copy(model = null, providerConfig = null)) }
        assertEquals("fine. its done", reply.content)
        assertEquals(2, chats())
    }

    @Test
    fun `cancelling ends the encrypted call instead of waiting for the reply`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.target.orEmpty().startsWith("/api/v1/tee/attestation") ->
                    json(attestation(request.url.queryParameter("nonce").orEmpty()))
                else -> MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream")
                    .headersDelay(8, java.util.concurrent.TimeUnit.SECONDS).body("data: [DONE]\n\n").build()
            }
        }

        val startedAt = System.nanoTime()
        val outcome = runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(1_500) { provider.complete(newRequest()) }
        }
        val waitedMillis = (System.nanoTime() - startedAt) / 1_000_000

        assertEquals(null, outcome)
        assertTrue("the call went on for $waitedMillis ms after it was cancelled", waitedMillis < 5_000)
    }

    // ── Venice's own system prompt ───────────────────────────────────────────────────

    @Test
    fun `an encrypted request leaves Venice's own system prompt out without anything being typed`() {
        serve(listOf("ok"))
        complete()

        val veniceParameters = sentBody().getAsJsonObject("venice_parameters")
        assertEquals(setOf("include_venice_system_prompt", "enable_e2ee"), veniceParameters.keySet())
        assertFalse(veniceParameters.get("include_venice_system_prompt").asBoolean)
        assertTrue(veniceParameters.get("enable_e2ee").asBoolean)
    }

    // ── Her hidden thinking ──────────────────────────────────────────────────────────

    @Test
    fun `a request in her voice asks for no hidden thinking, and a request of anyone else's does not`() {
        serve(listOf("ok"))
        complete(newRequest().copy(persona = true, thinkingOff = true))
        val hers = sentBody().getAsJsonObject("venice_parameters")
        // Both switches pass the short list of what may ride along in the clear.
        assertEquals(setOf("include_venice_system_prompt", "enable_e2ee", "disable_thinking", "strip_thinking_response"), hers.keySet())
        assertTrue(hers.get("disable_thinking").asBoolean)
        assertTrue(hers.get("strip_thinking_response").asBoolean)
        assertFalse(hers.get("include_venice_system_prompt").asBoolean)
        assertTrue(hers.get("enable_e2ee").asBoolean)

        // The planner's request, and a request of hers that keeps its thinking (her notebook, her sleep), carry neither.
        for (other in listOf(newRequest(), newRequest().copy(persona = true, temperature = 0.2f, keepsOwnSampling = true))) {
            chatBodies.clear()
            complete(other)
            assertEquals(setOf("include_venice_system_prompt", "enable_e2ee"), sentBody().getAsJsonObject("venice_parameters").keySet())
        }

        // What is typed is laid over the switches, entry by entry: his word wins.
        chatBodies.clear()
        complete(newRequest().copy(persona = true, thinkingOff = true, extraBodyOverride = """{"venice_parameters":{"disable_thinking":false}}"""))
        val typed = sentBody().getAsJsonObject("venice_parameters")
        assertFalse(typed.get("disable_thinking").asBoolean)
        assertTrue(typed.get("strip_thinking_response").asBoolean)
        assertTrue(typed.get("enable_e2ee").asBoolean)
    }

    @Test
    fun `a plain model at Venice gets the switches too, and an address that is not Venice never does`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                chatBodies += request.body?.utf8().orEmpty()
                return json("""{"choices":[{"message":{"content":"mm"},"finish_reason":"stop"}]}""")
            }
        }
        complete(newRequest().copy(model = "venice-uncensored-1-2", persona = true, thinkingOff = true))
        val venice = sentBody().getAsJsonObject("venice_parameters")
        assertTrue(venice.get("disable_thinking").asBoolean)
        assertTrue(venice.get("strip_thinking_response").asBoolean)

        chatBodies.clear()
        complete(newRequest(endpoint = "https://models.example.com/v1").copy(model = "plain-model", persona = true, thinkingOff = true))
        assertFalse(sentBody().has("venice_parameters"))
        assertFalse(chatBodies.single().contains("thinking"))
    }

    /** A stand-in that turns down every chat request carrying the switches with [status] and [body], and answers the rest. */
    private fun serveTurningDownSwitches(
        status: Int = 400,
        body: String = """{"error":{"message":"unknown field","type":"invalid_request_error"}}""",
        alwaysTurnDown: Boolean = false
    ) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target.orEmpty()
                if (target.startsWith("/api/v1/tee/attestation")) return json(attestation(request.url.queryParameter("nonce").orEmpty()))
                val sent = request.body?.utf8().orEmpty()
                synchronized(chatBodies) { chatBodies += sent }
                if (alwaysTurnDown || sent.contains("disable_thinking")) {
                    return MockResponse.Builder().code(status).setHeader("Content-Type", "application/json").body(body).build()
                }
                val clientKey = request.headers["X-Venice-TEE-Client-Pub-Key"].orEmpty()
                val piece = delta("content", VeniceE2ee.encrypt("still here", clientKey))
                return MockResponse.Builder().code(200).setHeader("Content-Type", "text/event-stream")
                    .body("data: $piece\n\ndata: [DONE]\n\n").build()
            }
        }
    }

    @Test
    fun `a model that turns the switches down is asked once more without them, and is not sent them again`() {
        serveTurningDownSwitches()
        val hers = newRequest().copy(persona = true, thinkingOff = true)

        assertEquals("still here", complete(hers).content)
        assertEquals(2, chatBodies.size)
        assertTrue(chatBodies[0].contains("disable_thinking"))
        for (gone in listOf("disable_thinking", "strip_thinking_response")) assertFalse(gone, chatBodies[1].contains(gone))
        assertTrue(provider.thinkingOffRefusedBy(venice, model))

        // From now on, in this run, a request of hers to this model goes without them at once.
        assertEquals("still here", complete(hers).content)
        assertEquals(3, chatBodies.size)
        assertFalse(chatBodies[2].contains("disable_thinking"))
        // Encrypted every time: nothing of what was said went out readable.
        for (sent in chatBodies) {
            for (secret in listOf(secretSystem, secretUser, secretEarlierUser, secretEarlierReply)) assertFalse(sent.contains(secret))
            assertTrue(JsonParser.parseString(sent).asJsonObject.getAsJsonObject("venice_parameters").get("enable_e2ee").asBoolean)
        }
        // Another model is still asked with them.
        assertFalse(provider.thinkingOffRefusedBy(venice, "e2ee-other-model"))
    }

    @Test
    fun `a 4xx whose error names a parameter is taken for the switches too, and a 422 is`() {
        for ((status, body) in listOf(404 to """{"error":{"code":"unsupported_parameter"}}""", 422 to "{}")) {
            val fresh = CustomOpenAIProvider(client, newSettingsRepository())
            serveTurningDownSwitches(status, body)
            chatBodies.clear()
            assertEquals("$status", "still here", runBlocking { fresh.complete(newRequest().copy(persona = true, thinkingOff = true)) }.content)
            assertEquals("$status", 2, chatBodies.size)
            assertTrue(fresh.thinkingOffRefusedBy(venice, model))
        }
    }

    @Test
    fun `a request that is turned down for another reason is asked once more at most, and the switches stay`() {
        serveTurningDownSwitches(alwaysTurnDown = true)
        val hers = newRequest().copy(persona = true, thinkingOff = true)

        val failure = assertThrows(LLMException::class.java) { complete(hers) }
        assertEquals(LLMError.RequestInvalid, failure.error)
        assertTrue("it went out, and that is not hidden", failure.requestSent)
        assertEquals(2, chatBodies.size)
        // It was not the switches: they are still sent, and are tried first next time.
        assertFalse(provider.thinkingOffRefusedBy(venice, model))
        chatBodies.clear()
        assertThrows(LLMException::class.java) { complete(hers) }
        assertTrue(chatBodies.first().contains("disable_thinking"))
        assertEquals(2, chatBodies.size)
    }

    @Test
    fun `a refused key, a limit or a request without the switches is never asked again for them`() {
        for (status in listOf(401, 403, 429)) {
            serveTurningDownSwitches(status, "{}")
            chatBodies.clear()
            assertThrows("$status", LLMException::class.java) { complete(newRequest().copy(persona = true, thinkingOff = true)) }
            assertEquals("$status", 1, chatBodies.size)
        }
        serveTurningDownSwitches(alwaysTurnDown = true)
        chatBodies.clear()
        assertThrows(LLMException::class.java) { complete(newRequest()) }
        assertEquals(1, chatBodies.size)
        assertFalse(provider.thinkingOffRefusedBy(venice, model))
    }

    @Test
    fun `an enclave that turns down its proof is not taken for a model that turned down the switches`() {
        var proofs = 0
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val target = request.target.orEmpty()
                if (target.startsWith("/api/v1/tee/attestation")) proofs++
                if (target.startsWith("/api/v1/chat/completions")) chatBodies += request.body?.utf8().orEmpty()
                return MockResponse.Builder().code(400).setHeader("Content-Type", "application/json").body("{}").build()
            }
        }
        val failure = assertThrows(LLMException::class.java) { complete(newRequest().copy(persona = true, thinkingOff = true)) }
        // Nothing went out: no chat request, and the failure does not say one did.
        assertEquals(1, proofs)
        assertTrue(chatBodies.isEmpty())
        assertFalse(failure.requestSent)
        // The switches were never sent, so they were not turned down.
        assertFalse(provider.thinkingOffRefusedBy(venice, model))
    }

    @Test
    fun `a plain model at Venice is asked the same way, and her own options are laid over it`() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                chatBodies += request.body?.utf8().orEmpty()
                return json("""{"choices":[{"message":{"content":"mm"},"finish_reason":"stop"}]}""")
            }
        }

        val plain = newRequest().copy(model = "venice-uncensored-1-2")
        complete(plain)
        assertFalse(sentBody().getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)
        assertFalse("a plain model is not marked encrypted", sentBody().getAsJsonObject("venice_parameters").has("enable_e2ee"))

        // A null written for the entry does not take it out of the request.
        chatBodies.clear()
        complete(plain.copy(extraBodyOverride = """{"venice_parameters":{"include_venice_system_prompt":null}}"""))
        assertFalse(sentBody().getAsJsonObject("venice_parameters").get("include_venice_system_prompt").asBoolean)

        chatBodies.clear()
        complete(plain.copy(extraBodyOverride = """{"temperature":1.0,"venice_parameters":{"disable_thinking":true}}"""))
        val veniceParameters = sentBody().getAsJsonObject("venice_parameters")
        assertEquals(setOf("include_venice_system_prompt", "disable_thinking"), veniceParameters.keySet())
        assertFalse(veniceParameters.get("include_venice_system_prompt").asBoolean)
        assertEquals(1.0, sentBody().get("temperature").asDouble, 1e-9)

        // A call of hers that chose its own temperature keeps it, and still gets the rest.
        chatBodies.clear()
        complete(
            plain.copy(
                temperature = 0.2f,
                keepsOwnSampling = true,
                extraBodyOverride = """{"temperature":1.0,"max_tokens":900,"top_k":40}"""
            )
        )
        assertEquals(0.2, sentBody().get("temperature").asDouble, 1e-6)
        assertEquals(40, sentBody().get("top_k").asInt)
        assertEquals(plain.maxTokens, sentBody().get("max_tokens").asInt)
    }

    private fun newRequest(endpoint: String = venice) = LLMRequest(
        systemPrompt = secretSystem,
        messages = listOf(
            ChatMessage("1", secretEarlierUser, ChatMessage.Sender.USER),
            ChatMessage("2", secretEarlierReply, ChatMessage.Sender.AGENT),
            ChatMessage("3", secretUser, ChatMessage.Sender.USER)
        ),
        model = model,
        responseFormat = ResponseFormat.JSON,
        providerConfig = ProviderRequestConfig(apiKey = apiKey, endpoint = endpoint)
    )

    private fun newSettingsRepository() = SettingsRepository(
        dataStore = PreferenceDataStoreFactory.create(
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            produceFile = {
                Files.createTempDirectory("opendroid-e2ee-test").resolve("settings.preferences_pb").toFile()
            }
        ),
        providerCredentialStore = EmptyProviderCredentialStore(),
        runStartupMigration = false
    )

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
