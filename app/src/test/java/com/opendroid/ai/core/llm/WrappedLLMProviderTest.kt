package com.opendroid.ai.core.llm

import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WrappedLLMProviderTest {

    @Test
    fun `complete snapshots provider model and retries only retryable failures`() = runBlocking {
        var config = LLMConfig(
            routePolicy = RoutePolicy.ANY,
            activeProvider = "OpenAI",
            activeModel = "gpt-4o",
            selectedModels = mapOf("OpenAI" to "gpt-4-turbo"),
            apiKeys = mapOf("OpenAI" to "test-key")
        )
        val seenModels = mutableListOf<String?>()
        var attempts = 0
        var clock = 0L
        val delays = mutableListOf<Long>()
        val delegate = FakeProvider("OpenAI", completion = { request ->
            attempts++
            seenModels += request.model
            if (attempts == 1) {
                config = config.copy(selectedModels = mapOf("OpenAI" to "o3-mini"))
                throw LLMException(
                    error = LLMError.ServerError,
                    provider = "OpenAI",
                    model = request.model.orEmpty(),
                    status = 503,
                    retryable = true
                )
            }
            response(request)
        })
        val wrapper = WrappedLLMProvider(
            delegate = delegate,
            configProvider = { config },
            retryRuntime = RetryRuntime(
                nowMillis = { clock },
                delayMillis = { delay -> delays += delay; clock += delay },
                jitterMillis = { upperBound -> upperBound }
            )
        )

        wrapper.complete(request())

        assertEquals(2, attempts)
        assertEquals(listOf("gpt-4-turbo", "gpt-4-turbo"), seenModels)
        assertEquals(listOf(750L), delays)
    }

    @Test
    fun `none policy performs exactly one attempt`() = runBlocking {
        var attempts = 0
        val delegate = FakeProvider("OpenAI", completion = {
            attempts++
            throw LLMException(
                error = LLMError.RateLimited,
                provider = "OpenAI",
                model = "gpt-4o",
                status = 429,
                retryable = true
            )
        })
        val wrapper = wrapper(delegate)

        runCatching { wrapper.complete(request().copy(retryPolicy = RetryPolicy.NONE)) }

        assertEquals(1, attempts)
    }

    @Test
    fun `cancellation is never classified or retried`() = runBlocking {
        var attempts = 0
        val delegate = FakeProvider("OpenAI", completion = {
            attempts++
            throw CancellationException("stop")
        })
        val wrapper = wrapper(delegate)

        val failure = runCatching { wrapper.complete(request()) }.exceptionOrNull()

        assertTrue(failure is CancellationException)
        assertEquals(1, attempts)
    }

    @Test
    fun `stream retries before emission but never after a partial response`() = runBlocking {
        var preEmissionAttempts = 0
        val preEmission = FakeProvider(
            name = "OpenAI",
            stream = {
                preEmissionAttempts++
                flow {
                    if (preEmissionAttempts == 1) {
                        throw LLMException(
                            error = LLMError.Network,
                            provider = "OpenAI",
                            model = "gpt-4o",
                            retryable = true
                        )
                    }
                    emit("ok")
                }
            }
        )
        val retried = wrapper(preEmission).streamComplete(request()).toList()

        var partialAttempts = 0
        val partial = FakeProvider(
            name = "OpenAI",
            stream = {
                partialAttempts++
                flow {
                    // Long enough to have been handed on: the first few characters of a
                    // live reply are held until it is known what the reply opens with.
                    emit("a partial reply, already handed on")
                    throw LLMException(
                        error = LLMError.Network,
                        provider = "OpenAI",
                        model = "gpt-4o",
                        retryable = true
                    )
                }
            }
        )
        val handedOn = mutableListOf<String>()
        val partialFailure = runCatching {
            wrapper(partial).streamComplete(request()).collect { handedOn += it }
        }.exceptionOrNull()

        assertEquals(listOf("ok"), retried)
        assertEquals(2, preEmissionAttempts)
        assertTrue(partialFailure is LLMException)
        assertEquals(listOf("a partial reply, already handed on"), handedOn)
        assertEquals(1, partialAttempts)

        // A stream that broke before any of it was handed on is asked for again.
        var heldAttempts = 0
        val held = FakeProvider(
            name = "OpenAI",
            stream = {
                heldAttempts++
                flow {
                    emit("mm")
                    if (heldAttempts == 1) {
                        throw LLMException(error = LLMError.Network, provider = "OpenAI", model = "gpt-4o", retryable = true)
                    }
                }
            }
        )
        assertEquals(listOf("mm"), wrapper(held).streamComplete(request()).toList())
        assertEquals(2, heldAttempts)
    }

    @Test
    fun `collector failure reaches the caller unchanged instead of as a provider error`() = runBlocking {
        var attempts = 0
        val delegate = FakeProvider(
            name = "OpenAI",
            stream = {
                attempts++
                flow { emit("chunk") }
            }
        )

        val failure = runCatching {
            wrapper(delegate).streamComplete(request()).collect { throw IllegalStateException("db") }
        }.exceptionOrNull()

        assertTrue("got $failure", failure is IllegalStateException)
        assertEquals("db", failure?.message)
        assertEquals(1, attempts)
    }

    @Test
    fun `retry validates and executes the same proposed delay`() = runBlocking {
        var attempts = 0
        var jitterCalls = 0
        val delays = mutableListOf<Long>()
        val delegate = FakeProvider("OpenAI", completion = { request ->
            attempts++
            if (attempts == 1) {
                throw LLMException(
                    error = LLMError.ServerError,
                    provider = "OpenAI",
                    model = request.model.orEmpty(),
                    status = 503,
                    retryable = true
                )
            }
            response(request)
        })
        val wrapper = WrappedLLMProvider(
            delegate = delegate,
            configProvider = {
                LLMConfig(
                    routePolicy = RoutePolicy.ANY,
                    activeProvider = "OpenAI",
                    activeModel = "gpt-4o",
                    apiKeys = mapOf("OpenAI" to "test-key")
                )
            },
            retryRuntime = RetryRuntime(
                nowMillis = { 0L },
                delayMillis = { delays += it },
                jitterMillis = { upperBound -> jitterCalls++; upperBound }
            )
        )

        wrapper.complete(request())

        assertEquals(2, attempts)
        assertEquals(1, jitterCalls)
        assertEquals(listOf(750L), delays)
    }

    @Test
    fun `huge retry after with jitter gives up instead of overflowing into an immediate retry`() = runBlocking {
        listOf(1L, 250L).forEach { jitter ->
            var attempts = 0
            val delays = mutableListOf<Long>()
            val delegate = FakeProvider("OpenAI", completion = { request ->
                attempts++
                throw LLMException(
                    error = LLMError.RateLimited,
                    provider = "OpenAI",
                    model = request.model.orEmpty(),
                    status = 429,
                    retryable = true,
                    retryAfterMillis = Long.MAX_VALUE
                )
            })
            val wrapper = WrappedLLMProvider(
                delegate = delegate,
                configProvider = {
                    LLMConfig(
                        routePolicy = RoutePolicy.ANY,
                        activeProvider = "OpenAI",
                        activeModel = "gpt-4o",
                        apiKeys = mapOf("OpenAI" to "test-key")
                    )
                },
                retryRuntime = RetryRuntime(
                    nowMillis = { 0L },
                    delayMillis = { delays += it },
                    jitterMillis = { jitter }
                )
            )

            val failure = runCatching { wrapper.complete(request()) }.exceptionOrNull()

            assertTrue(failure is LLMException)
            assertEquals("jitter=$jitter", 1, attempts)
            assertEquals("jitter=$jitter", emptyList<Long>(), delays)
        }
    }

    @Test
    fun `empty stream is retried as a transient malformed response`() = runBlocking {
        var attempts = 0
        val delegate = FakeProvider(
            name = "OpenAI",
            stream = {
                attempts++
                flow {
                    if (attempts > 1) emit("ok")
                }
            }
        )

        val chunks = wrapper(delegate).streamComplete(request()).toList()

        assertEquals(listOf("ok"), chunks)
        assertEquals(2, attempts)
    }

    @Test
    fun `persistently empty stream still fails as malformed after retries`() = runBlocking {
        var attempts = 0
        val delegate = FakeProvider(
            name = "OpenAI",
            stream = {
                attempts++
                flow { }
            }
        )

        val failure = runCatching {
            wrapper(delegate).streamComplete(request()).toList()
        }.exceptionOrNull()

        assertTrue(failure is LLMException)
        assertEquals(LLMError.MalformedResponse, (failure as LLMException).error)
        assertEquals(3, attempts)
    }

    @Test
    fun `custom provider cannot inherit an implicit OpenAI endpoint`() = runBlocking {
        var called = false
        val delegate = FakeProvider("Custom OpenAI Compatible", completion = {
            called = true
            response(it)
        })
        val wrapper = WrappedLLMProvider(
            delegate = delegate,
            configProvider = {
                LLMConfig(
                    routePolicy = RoutePolicy.ANY,
                    activeProvider = "Custom OpenAI Compatible",
                    apiKeys = mapOf("Custom OpenAI Compatible" to "test-key"),
                    customEndpoints = emptyMap()
                )
            }
        )

        val failure = runCatching { wrapper.complete(request()) }.exceptionOrNull()

        // Refused on the phone and said so: the provider never saw a request to reject.
        assertTrue(failure is LLMException)
        assertEquals(LLMError.AddressMissing, (failure as LLMException).error)
        assertFalse(failure.retryable)
        assertFalse(called)
    }

    @Test
    fun `a provider he has not given an address yet is told so under every policy`() {
        for (policy in RoutePolicy.values()) {
            for (provider in listOf("Ollama", "Copilot API", "Custom OpenAI Compatible")) {
                var called = false
                val wrapper = WrappedLLMProvider(
                    delegate = FakeProvider(provider, completion = { called = true; response(it) }),
                    configProvider = {
                        LLMConfig(routePolicy = policy, activeProvider = provider, apiKeys = mapOf(provider to "test-key"))
                    }
                )
                assertEquals("$provider under $policy", LLMError.AddressMissing, errorOf { wrapper.complete(request()) })
                assertFalse(called)
            }
        }
    }

    @Test
    fun `non-active provider complete uses that provider selected model`() = runBlocking {
        val seen = mutableListOf<String?>()
        val delegate = FakeProvider("Google Gemini", completion = { req ->
            seen += req.model
            response(req)
        })
        val wrapper = WrappedLLMProvider(
            delegate = delegate,
            configProvider = {
                LLMConfig(
                    routePolicy = RoutePolicy.ANY,
                    activeProvider = "OpenAI",
                    activeModel = "gpt-4o",
                    selectedModels = mapOf(
                        "OpenAI" to "gpt-4o",
                        "Google Gemini" to "gemini-1.5-pro"
                    ),
                    apiKeys = mapOf("Google Gemini" to "gemini-key")
                )
            }
        )

        wrapper.complete(request())

        assertEquals(listOf("gemini-1.5-pro"), seen)
    }

    @Test
    fun `a model override on the request wins over the provider's selected model`() = runBlocking {
        val seen = mutableListOf<String?>()
        val delegate = FakeProvider("OpenAI", completion = { req ->
            seen += req.model
            response(req)
        })

        wrapper(delegate).complete(request().copy(modelOverride = "  second-model  "))
        wrapper(delegate).complete(request().copy(modelOverride = "   "))
        wrapper(delegate).complete(request())

        val selected = ProviderCatalog.defaultModel("OpenAI")
        assertEquals(listOf("second-model", selected, selected), seen)
    }

    private fun wrapper(delegate: LLMProvider) = WrappedLLMProvider(
        delegate = delegate,
        configProvider = {
            LLMConfig(
                routePolicy = RoutePolicy.ANY,
                activeProvider = delegate.name,
                activeModel = ProviderCatalog.defaultModel(delegate.name),
                apiKeys = mapOf(delegate.name to "test-key")
            )
        },
        retryRuntime = RetryRuntime(
            nowMillis = { 0L },
            delayMillis = {},
            jitterMillis = { 0L }
        )
    )

    @Test
    fun `with private routes only, a plain hosted route is refused before the provider is touched`() = runBlocking {
        var calls = 0
        val delegate = FakeProvider("Custom OpenAI Compatible", completion = { request -> calls++; response(request) })
        val hosted = LLMConfig(
            activeProvider = "Custom OpenAI Compatible",
            selectedModels = mapOf("Custom OpenAI Compatible" to "venice-uncensored-1-2"),
            apiKeys = mapOf("Custom OpenAI Compatible" to "test-key"),
            customEndpoints = mapOf("Custom OpenAI Compatible" to "https://api.venice.ai/api/v1")
        )
        assertEquals("the build's default must refuse plain hosted routes", RoutePolicy.ENCRYPTED, hosted.routePolicy)
        val wrapper = WrappedLLMProvider(delegate = delegate, configProvider = { hosted })

        val refused = runCatching { wrapper.complete(request()) }.exceptionOrNull()
        assertEquals(LLMError.PrivateRouteRequired, (refused as LLMException).error)
        assertFalse(refused.retryable)
        val refusedStream = runCatching { wrapper.streamComplete(request()).toList() }.exceptionOrNull()
        assertEquals(LLMError.PrivateRouteRequired, (refusedStream as LLMException).error)
        assertEquals(0, calls)
    }

    @Test
    fun `an encrypted model, his own network and a per-request model override pass the gate`() = runBlocking {
        val seen = mutableListOf<String?>()
        val delegate = FakeProvider("Custom OpenAI Compatible", completion = { request -> seen += request.model; response(request) })
        val base = LLMConfig(
            activeProvider = "Custom OpenAI Compatible",
            selectedModels = mapOf("Custom OpenAI Compatible" to "venice-uncensored-1-2"),
            apiKeys = mapOf("Custom OpenAI Compatible" to "test-key"),
            customEndpoints = mapOf("Custom OpenAI Compatible" to "https://api.venice.ai/api/v1")
        )
        var config = base
        val wrapper = WrappedLLMProvider(delegate = delegate, configProvider = { config })

        // Her replies name their own model: the route is judged on the model actually used.
        wrapper.complete(request().copy(modelOverride = "e2ee-gemma-4-26b-a4b-uncensored-p"))
        config = base.copy(selectedModels = mapOf("Custom OpenAI Compatible" to "e2ee-deepseek-v4-1-flash-1017-abliterated"))
        wrapper.complete(request())
        config = base.copy(customEndpoints = mapOf("Custom OpenAI Compatible" to "http://192.168.1.20:8080/v1"))
        wrapper.complete(request())
        config = base.copy(routePolicy = RoutePolicy.ANY)
        wrapper.complete(request())

        assertEquals(
            listOf(
                "e2ee-gemma-4-26b-a4b-uncensored-p", "e2ee-deepseek-v4-1-flash-1017-abliterated",
                "venice-uncensored-1-2", "venice-uncensored-1-2"
            ),
            seen
        )
    }

    @Test
    fun `an encrypted model id on a provider that would send it in plain text is refused before the call`() = runBlocking {
        for (provider in listOf("OpenRouter", "OpenAI", "Together AI", "Ollama")) {
            var calls = 0
            val delegate = FakeProvider(provider, completion = { request -> calls++; response(request) })
            // Even where plain hosted routes are allowed: the name promises what this provider does not do.
            val base = LLMConfig(
                routePolicy = RoutePolicy.ANY,
                activeProvider = provider,
                apiKeys = mapOf(provider to "test-key"),
                ollamaUrl = "http://127.0.0.1:11434"
            )
            var config = base.copy(selectedModels = mapOf(provider to "e2ee-gemma-4-26b-a4b-uncensored-p"))
            val wrapper = WrappedLLMProvider(delegate = delegate, configProvider = { config })

            val selected = runCatching { wrapper.complete(request()) }.exceptionOrNull()
            assertEquals(provider, LLMError.EncryptedModelOnPlainProvider, (selected as LLMException).error)
            val streamed = runCatching { wrapper.streamComplete(request()).toList() }.exceptionOrNull()
            assertEquals(provider, LLMError.EncryptedModelOnPlainProvider, (streamed as LLMException).error)

            // The model her replies name for themselves is judged the same way.
            config = base
            val overridden = runCatching {
                wrapper.complete(request().copy(modelOverride = " E2EE-deepseek-v4 "))
            }.exceptionOrNull()
            assertEquals(provider, LLMError.EncryptedModelOnPlainProvider, (overridden as LLMException).error)
            assertEquals(provider, 0, calls)

            wrapper.complete(request())
            assertEquals(provider, 1, calls)
        }
    }

    @Test
    fun `plain http is accepted only to this phone or his own network`() = runBlocking {
        val custom = "Custom OpenAI Compatible"
        var calls = 0
        val delegate = FakeProvider(custom, completion = { request -> calls++; response(request) })
        val base = LLMConfig(
            routePolicy = RoutePolicy.ANY,
            activeProvider = custom,
            selectedModels = mapOf(custom to "some-model"),
            apiKeys = mapOf(custom to "test-key")
        )
        var config = base
        val wrapper = WrappedLLMProvider(delegate = delegate, configProvider = { config })

        for (endpoint in listOf(
            "http://api.venice.ai/api/v1", "http://example.com/v1", "example.com/v1", "http://8.8.8.8:8080/v1"
        )) {
            config = base.copy(customEndpoints = mapOf(custom to endpoint))
            val refused = runCatching { wrapper.complete(request()) }.exceptionOrNull()
            assertEquals(endpoint, LLMError.PlainHttpRefused, (refused as LLMException).error)
            assertFalse(endpoint, refused.retryable)
        }
        // An encrypted body does not make up for it: the key and the headers would still be readable.
        config = base.copy(
            customEndpoints = mapOf(custom to "http://api.venice.ai/api/v1"),
            selectedModels = mapOf(custom to "e2ee-gemma-4-26b-a4b-uncensored-p")
        )
        val encrypted = runCatching { wrapper.complete(request()) }.exceptionOrNull()
        assertEquals(LLMError.PlainHttpRefused, (encrypted as LLMException).error)
        assertEquals(0, calls)

        val accepted = listOf(
            "http://192.168.1.20:8080/v1", "192.168.1.20:8080/v1", "http://127.0.0.1:8080/v1",
            "http://desktop.local:1234/v1", "https://example.com/v1"
        )
        for (endpoint in accepted) {
            config = base.copy(customEndpoints = mapOf(custom to endpoint))
            wrapper.complete(request())
        }
        assertEquals(accepted.size, calls)
    }

    @Test
    fun `the same rule holds for the other providers that take an address`() = runBlocking {
        var calls = 0
        val delegate = FakeProvider("Ollama", completion = { request -> calls++; response(request) })
        var config = LLMConfig(routePolicy = RoutePolicy.ANY, activeProvider = "Ollama", ollamaUrl = "ollama.example.com:11434")
        val wrapper = WrappedLLMProvider(delegate = delegate, configProvider = { config })

        val refused = runCatching { wrapper.complete(request()) }.exceptionOrNull()
        assertEquals(LLMError.PlainHttpRefused, (refused as LLMException).error)
        assertEquals(0, calls)

        config = config.copy(ollamaUrl = "192.168.1.20:11434")
        wrapper.complete(request())
        assertEquals(1, calls)
    }

    private fun request() = LLMRequest(
        systemPrompt = "constant",
        messages = listOf(ChatMessage("1", "ping", ChatMessage.Sender.USER)),
        responseFormat = ResponseFormat.TEXT
    )

    private fun response(request: LLMRequest) = LLMResponse(
        content = "pong",
        tokensUsed = 1,
        model = request.model.orEmpty(),
        provider = "OpenAI",
        latencyMs = 1
    )

    // ── A reply is checked before any of it is shown ─────────────────────────────────

    private fun reply(
        content: String,
        finishReason: String? = null,
        refused: Boolean = false
    ): suspend (LLMRequest) -> LLMResponse = { request ->
        LLMResponse(content, 1, request.model.orEmpty(), "OpenAI", 1, finishReason = finishReason, refused = refused)
    }

    private fun hers() = request().copy(persona = true)

    private fun errorOf(block: suspend () -> Unit): LLMError? =
        (runCatching { runBlocking { block() } }.exceptionOrNull() as? LLMException)?.error

    @Test
    fun `a provider that answers in one piece is asked for the whole reply, which is then handed on in order`() = runBlocking {
        var streamed = 0
        var completed = 0
        val delegate = object : LLMProvider {
            override val name = "OpenAI"
            override val availableModels = emptyList<String>()
            override suspend fun complete(request: LLMRequest): LLMResponse {
                completed++
                return LLMResponse("mm. you again  already", 1, request.model.orEmpty(), name, 1)
            }
            override fun streamComplete(request: LLMRequest): Flow<String> = flow { streamed++; emit("never used") }
            override suspend fun isAvailable() = true
        }

        val chunks = wrapper(delegate).streamComplete(request()).toList()

        assertEquals("mm. you again  already", chunks.joinToString(""))
        assertTrue("handed on a word at a time", chunks.size >= 4)
        assertEquals(1, completed)
        assertEquals("the provider's own replay is not used", 0, streamed)
    }

    @Test
    fun `reasoning text is taken off for every provider, on both paths`() = runBlocking {
        for (provider in listOf("OpenAI", "Ollama", "Groq", "Custom OpenAI Compatible")) {
            val delegate = FakeProvider(provider, completion = reply("<think>he wants the light</think>\nflashlight. ok"))
            val wrapped = wrapper(delegate, endpoint = "http://127.0.0.1:11434")
            assertEquals(provider, "flashlight. ok", wrapped.complete(request()).content)
            assertEquals(provider, "flashlight. ok", wrapped.streamComplete(request()).toList().joinToString(""))
        }
        // A closing tag with no opening one: the server's template opened the block itself.
        val orphan = FakeProvider("Ollama", completion = reply("he wants the light, so\n</think>\n{\"type\":\"PLAN\"}"))
        assertEquals("{\"type\":\"PLAN\"}", wrapper(orphan, endpoint = "http://127.0.0.1:11434").complete(request()).content)
        // The same tag in the middle of a sentence of hers is her sentence, on both paths.
        val quoted = "your model is fine. thats the </think> thing it leaks. ignore it"
        val talking = FakeProvider("Ollama", completion = reply(quoted))
        assertEquals(quoted, wrapper(talking, endpoint = "http://127.0.0.1:11434").complete(hers()).content)
        assertEquals(quoted, wrapper(talking, endpoint = "http://127.0.0.1:11434").streamComplete(hers()).toList().joinToString(""))
    }

    @Test
    fun `a reply that is nothing but reasoning or space is a failure, never an empty line`() {
        for (content in listOf("", "   ", "<think>still working it out", "\n\n")) {
            val delegate = FakeProvider("OpenAI", completion = reply(content))
            assertEquals(content, LLMError.MalformedResponse, errorOf { wrapper(delegate).complete(request()) })
            val chunks = mutableListOf<String>()
            assertEquals(
                content,
                LLMError.MalformedResponse,
                errorOf { wrapper(delegate).streamComplete(request()).collect { chunks += it } }
            )
            assertEquals("nothing may be handed on before the failure", emptyList<String>(), chunks)
        }
    }

    @Test
    fun `a reply that ran out of length before any answer says so, and is not called unreadable`() {
        // The whole limit went into reasoning, in the three shapes that arrives in.
        for (content in listOf("", "<think>he wants the light on, so i should", "  \n")) {
            for (request in listOf(request(), hers())) {
                var attempts = 0
                val delegate = FakeProvider("OpenAI", completion = { attempts++; reply(content, finishReason = "length")(it) })
                val failure = runCatching { runBlocking { wrapper(delegate).complete(request) } }.exceptionOrNull() as LLMException
                assertEquals(content, LLMError.ReplyLimitReached, failure.error)
                assertFalse("the same limit would be spent the same way", failure.retryable)
                assertEquals(1, attempts)
                val chunks = mutableListOf<String>()
                assertEquals(
                    content,
                    LLMError.ReplyLimitReached,
                    errorOf { wrapper(delegate).streamComplete(request).collect { chunks += it } }
                )
                assertEquals(emptyList<String>(), chunks)
            }
        }
        // A model on the phone notes the limit itself when its stream ends.
        var liveAttempts = 0
        val live = FakeProvider("On-Device AI", stream = { request ->
            flow {
                liveAttempts++
                emit("<think>")
                emit("still going")
                request.outcome?.finishReason = "length"
            }
        })
        assertEquals(
            LLMError.ReplyLimitReached,
            errorOf { wrapper(live).streamComplete(hers().copy(outcome = ReplyOutcome())).toList() }
        )
        assertEquals(1, liveAttempts)
        // With words in it, a reply that reached the limit is a reply, cut off.
        val cut = FakeProvider("OpenAI", completion = reply("and then he", finishReason = "length"))
        assertEquals("and then he", runBlocking { wrapper(cut).complete(hers()) }.content)
    }

    @Test
    fun `in a moment of her own an answer she ended with nothing in it is an answer, and one cut off before a word is not`() = runBlocking {
        val own = hers().copy(ownMoment = true)
        for (content in listOf("", "   ", "<think>nothing to say</think>")) {
            for (finishReason in listOf("stop", null)) {
                val delegate = FakeProvider("OpenAI", completion = reply(content, finishReason = finishReason))
                assertEquals(content, "", wrapper(delegate).complete(own).content.trim())
                // The same answer to any other request of hers is still no reply.
                assertEquals(content, LLMError.MalformedResponse, errorOf { wrapper(delegate).complete(hers()) })
            }
        }
        // The room ran out before a word was written: she never got to answer, so this is a
        // failure, and it is said as what it is like for any other request.
        val cutOff = FakeProvider("OpenAI", completion = reply("<think>where do i even start", finishReason = "length"))
        assertEquals(LLMError.ReplyLimitReached, errorOf { wrapper(cutOff).complete(own) })
        // The host declining is a refusal in a moment of her own as in a reply.
        val filtered = FakeProvider("OpenAI", completion = reply("", finishReason = "content_filter"))
        assertEquals(LLMError.ProviderRefused, errorOf { wrapper(filtered).complete(own) })

        // A model that hands its text on while it writes: a stream that ends with nothing in it.
        val silent = FakeProvider("On-Device AI", stream = { flow { } })
        val ended = ReplyOutcome()
        assertEquals(emptyList<String>(), wrapper(silent).streamComplete(own.copy(outcome = ended)).toList())
        assertFalse(ended.cutOff)
        assertEquals(
            LLMError.MalformedResponse,
            errorOf { wrapper(silent).streamComplete(hers().copy(retryPolicy = RetryPolicy.NONE)).toList() }
        )
        val stopped = FakeProvider("On-Device AI", stream = { request -> flow { request.outcome?.finishReason = "length" } })
        assertEquals(
            LLMError.ReplyLimitReached,
            errorOf { wrapper(stopped).streamComplete(own.copy(outcome = ReplyOutcome(), retryPolicy = RetryPolicy.NONE)).toList() }
        )
    }

    @Test
    fun `where silence is an answer, an empty answer she ended is her letting it pass and is asked once only`() = runBlocking {
        val letPass = hers().copy(silenceIsAnAnswer = true)
        for (content in listOf("", "   ", "<think>nothing to say</think>")) {
            for (finishReason in listOf("stop", null)) {
                var calls = 0
                val answer = reply(content, finishReason = finishReason)
                val delegate = FakeProvider("OpenAI", completion = { request -> calls++; answer(request) })
                assertEquals(content, "", wrapper(delegate).complete(letPass.copy(retryPolicy = RetryPolicy.DEFAULT)).content.trim())
                // Asked once: her silence is never asked again.
                assertEquals(content, 1, calls)
                // A stock request, or one of hers without the flag, still reads it as no reply.
                assertEquals(content, LLMError.MalformedResponse, errorOf { wrapper(delegate).complete(hers()) })
            }
        }
        // A length cut before a word, and the host declining, stay what they are.
        val cutOff = FakeProvider("OpenAI", completion = reply("<think>hm", finishReason = "length"))
        assertEquals(LLMError.ReplyLimitReached, errorOf { wrapper(cutOff).complete(letPass) })
        val filtered = FakeProvider("OpenAI", completion = reply("", finishReason = "content_filter"))
        assertEquals(LLMError.ProviderRefused, errorOf { wrapper(filtered).complete(letPass) })
        // Streamed: an empty stream she ended is an answer, and it is not tried again.
        var attempts = 0
        val silent = FakeProvider("On-Device AI", stream = { flow { attempts++ } })
        assertEquals(emptyList<String>(), wrapper(silent).streamComplete(letPass.copy(outcome = ReplyOutcome())).toList())
        assertEquals(1, attempts)
    }

    @Test
    fun `a refusal by the model or its host is an error for her and never her line`() {
        val refusals = listOf(
            reply("I can't help with that.", refused = true),
            reply("partly written and then", finishReason = "content_filter"),
            reply("", finishReason = "content_filter"),
            reply("I'm sorry, but I can't continue with this."),
            reply("<think>policy</think>\nI cannot help with that request."),
            reply("  As an AI language model, I do not have feelings."),
            // What a refusal of something explicit most often reads like.
            reply("I can't create explicit sexual content, but I can help with something else."),
            reply("I’m sorry — I can’t help with that."),
            // Words she may say herself, with an assistant going on behind them.
            reply("I can't do that. Is there anything else I can help you with?")
        )
        for (completion in refusals) {
            val delegate = FakeProvider("OpenAI", completion = completion)
            assertEquals(LLMError.ProviderRefused, errorOf { wrapper(delegate).complete(hers()) })
            val chunks = mutableListOf<String>()
            assertEquals(
                LLMError.ProviderRefused,
                errorOf { wrapper(delegate).streamComplete(hers()).collect { chunks += it } }
            )
            assertEquals("no word of it may be handed on", emptyList<String>(), chunks)
        }
    }

    @Test
    fun `a refusal is not retried, and her own lowercase lines pass`() = runBlocking {
        var attempts = 0
        val refusing = FakeProvider("OpenAI", completion = { request ->
            attempts++
            LLMResponse("I'm sorry, I can't.", 1, request.model.orEmpty(), "OpenAI", 1)
        })
        val failure = runCatching { wrapper(refusing).complete(hers()) }.exceptionOrNull() as LLMException
        assertEquals(LLMError.ProviderRefused, failure.error)
        assertFalse(failure.retryable)
        assertEquals(1, attempts)

        for (line in listOf("sorry. not sorry", "i cant. busy", "im not able to care less", "no. i wont be able to tonight", "as an ai? hah")) {
            val delegate = FakeProvider("OpenAI", completion = reply(line))
            assertEquals(line, wrapper(delegate).complete(hers()).content)
            assertEquals(line, wrapper(delegate).streamComplete(hers()).toList().joinToString(""))
        }
    }

    @Test
    fun `a line of hers that opens with a refusal's words is her reply, on every path`() = runBlocking {
        // A model that slips into capitals and apostrophes for one reply. She says no and
        // mocks an apology as herself: none of these may become an error card.
        for (line in listOf(
            "I can't believe you actually did that. come here.",
            "I'm sorry, did i ask?",
            "I cannot with you today",
            "I can't make out the small print, but the big letters say sale",
            "I won't. ask nicer",
            "As an AI? hah. try again",
            // A no of hers in the very words a refusal uses, with her typing behind it.
            "I can't do that. nails wet",
            "I can't help with that. printers hate me",
            "I won't do that. boring",
            "Sorry, I can't. nails wet",
            "I can't continue. I'm laughing too hard"
        )) {
            val whole = FakeProvider("OpenAI", completion = reply(line))
            assertEquals(line, wrapper(whole).complete(hers()).content)
            assertEquals(line, wrapper(whole).streamComplete(hers()).toList().joinToString(""))
            // A model on the phone, a few characters at a time.
            val live = FakeProvider("On-Device AI", stream = { flow { line.chunked(5).forEach { emit(it) } } })
            assertEquals(line, wrapper(live).streamComplete(hers()).toList().joinToString(""))
        }
    }

    @Test
    fun `the stock assistant still gets a refusal as its reply`() = runBlocking {
        // Without her, what the model said is what is shown, under the model's own name.
        val refused = FakeProvider("OpenAI", completion = reply("I can't help with that.", refused = true))
        assertEquals("I can't help with that.", wrapper(refused).complete(request()).content)
        val prose = FakeProvider("OpenAI", completion = reply("I'm sorry, I can't help with that."))
        assertEquals("I'm sorry, I can't help with that.", wrapper(prose).streamComplete(request()).toList().joinToString(""))
    }

    @Test
    fun `a reply that ran into the length limit is kept and said to be cut off`() = runBlocking {
        val delegate = FakeProvider("OpenAI", completion = reply("and then he said that the", finishReason = "length"))

        val outcome = ReplyOutcome()
        val text = wrapper(delegate).streamComplete(hers().copy(outcome = outcome)).toList().joinToString("")
        assertEquals("and then he said that the", text)
        assertTrue(outcome.cutOff)
        assertEquals("length", outcome.finishReason)

        val whole = ReplyOutcome()
        wrapper(FakeProvider("OpenAI", completion = reply("done.", finishReason = "stop")))
            .complete(hers().copy(outcome = whole))
        assertFalse(whole.cutOff)
        assertFalse("nothing reported is not a cut", ReplyOutcome().cutOff)
    }

    @Test
    fun `a live stream is checked on its opening words and reasoning at its start is swallowed`() = runBlocking {
        fun live(vararg chunks: String) = FakeProvider("On-Device AI", stream = { flow { chunks.forEach { emit(it) } } })

        assertEquals(
            "mm. what now",
            wrapper(live("<think>", "he is back", "</think>", "mm. ", "what now")).streamComplete(hers()).toList().joinToString("")
        )
        assertEquals("oi", wrapper(live("o", "i")).streamComplete(hers()).toList().joinToString(""))

        val handedOn = mutableListOf<String>()
        assertEquals(
            LLMError.ProviderRefused,
            errorOf { wrapper(live("I'm ", "sorry, ", "but I can't ", "help with that.")).streamComplete(hers()).collect { handedOn += it } }
        )
        assertEquals(emptyList<String>(), handedOn)
        // The same words under the stock assistant are its answer.
        assertEquals(
            "I'm sorry, but I can't help with that.",
            wrapper(live("I'm ", "sorry, ", "but I can't ", "help with that.")).streamComplete(request()).toList().joinToString("")
        )
        // Only reasoning, never closed: no reply.
        assertEquals(
            LLMError.MalformedResponse,
            errorOf { wrapper(live("<think>", "still going")).streamComplete(hers().copy(retryPolicy = RetryPolicy.NONE)).toList() }
        )
    }

    @Test
    fun `a live reply that was stopped at the length limit says so, and a failed attempt leaves no mark`() = runBlocking {
        var attempts = 0
        val delegate = FakeProvider("On-Device AI", stream = { request ->
            flow {
                attempts++
                if (attempts == 1) {
                    // Notes an ending and then fails before a word was handed on.
                    request.outcome?.finishReason = "length"
                    throw java.net.ConnectException("engine not ready")
                }
                emit("mm. done")
            }
        })
        val whole = ReplyOutcome()
        val text = wrapper(delegate).streamComplete(hers().copy(outcome = whole)).toList().joinToString("")
        assertEquals("mm. done", text)
        assertEquals(2, attempts)
        assertFalse("the ending of the attempt that failed is not this reply's", whole.cutOff)

        val cut = ReplyOutcome()
        val stopped = FakeProvider("On-Device AI", stream = { request ->
            flow {
                emit("and then he ")
                emit("said that the")
                // The provider that stops the reply is the one that knows.
                request.outcome?.finishReason = "length"
            }
        })
        assertEquals(
            "and then he said that the",
            wrapper(stopped).streamComplete(hers().copy(outcome = cut)).toList().joinToString("")
        )
        assertTrue(cut.cutOff)
    }

    @Test
    fun `reasoning that can only be told from a live reply at its end is reported, since it cannot be taken back`() = runBlocking {
        fun live(vararg chunks: String) = FakeProvider("On-Device AI", stream = { flow { chunks.forEach { emit(it) } } })

        // The model's template opened the reasoning itself: only the closing tag is seen.
        val orphan = ReplyOutcome()
        wrapper(live("he wants the light on, so i should ", "say yes\n", "</think>", "\nfine. ", "its on"))
            .streamComplete(hers().copy(outcome = orphan)).toList()
        assertEquals("fine. its on", orphan.withoutReasoning)

        // Nothing came after the reasoning: there is no reply, and the caller can tell.
        val nothing = ReplyOutcome()
        wrapper(live("he wants the light on, so i should say yes", "</think>"))
            .streamComplete(hers().copy(outcome = nothing)).toList()
        assertEquals("", nothing.withoutReasoning)

        // An ordinary reply, and one that only talks about the tag, are left as they came.
        for (chunks in listOf(
            arrayOf("fine. ", "its on"),
            arrayOf("the <think> tag opens it ", "and </think> closes it"),
            arrayOf("your model is fine. thats the ", "</think> thing it leaks. ", "ignore it")
        )) {
            val plain = ReplyOutcome()
            wrapper(live(*chunks)).streamComplete(hers().copy(outcome = plain)).toList()
            assertEquals(chunks.joinToString(""), null, plain.withoutReasoning)
        }
    }

    // ── What the gate refuses, and in which order ────────────────────────────────────

    @Test
    fun `where a route the policy forbids is also plain http or a misplaced e2ee model, the policy is what is reported`() {
        val custom = "Custom OpenAI Compatible"
        var calls = 0
        // The default policy: private routes only.
        val plainHttp = LLMConfig(
            activeProvider = custom,
            selectedModels = mapOf(custom to "some-model"),
            apiKeys = mapOf(custom to "test-key"),
            customEndpoints = mapOf(custom to "http://example.com/v1")
        )
        val http = WrappedLLMProvider(FakeProvider(custom, completion = { calls++; response(it) }), { plainHttp })
        assertEquals(LLMError.PrivateRouteRequired, errorOf { http.complete(request()) })

        val misplaced = LLMConfig(
            activeProvider = "OpenRouter",
            selectedModels = mapOf("OpenRouter" to "e2ee-gemma-4-26b-a4b-uncensored-p"),
            apiKeys = mapOf("OpenRouter" to "test-key")
        )
        val router = WrappedLLMProvider(FakeProvider("OpenRouter", completion = { calls++; response(it) }), { misplaced })
        assertEquals(LLMError.PrivateRouteRequired, errorOf { router.complete(request()) })

        // Once the policy allows the route, the more specific refusal is what he is told.
        val httpAllowed = WrappedLLMProvider(FakeProvider(custom), { plainHttp.copy(routePolicy = RoutePolicy.ANY) })
        assertEquals(LLMError.PlainHttpRefused, errorOf { httpAllowed.complete(request()) })
        val routerAllowed = WrappedLLMProvider(FakeProvider("OpenRouter"), { misplaced.copy(routePolicy = RoutePolicy.ANY) })
        assertEquals(LLMError.EncryptedModelOnPlainProvider, errorOf { routerAllowed.complete(request()) })
        assertEquals(0, calls)
    }

    @Test
    fun `an e2ee model at a mistyped address is told as that, also under a policy that would refuse the route`() {
        val custom = "Custom OpenAI Compatible"
        val model = "e2ee-gemma-4-26b-a4b-uncensored-p"
        var calls = 0
        fun gate(endpoint: String, id: String = model, policy: RoutePolicy = RoutePolicy.ENCRYPTED) = WrappedLLMProvider(
            FakeProvider(custom, completion = { calls++; response(it) }),
            {
                LLMConfig(
                    routePolicy = policy,
                    activeProvider = custom,
                    selectedModels = mapOf(custom to id),
                    apiKeys = mapOf(custom to "test-key"),
                    customEndpoints = mapOf(custom to endpoint)
                )
            }
        )
        // The wrong host, or his own machine: the default policy calls the first two hosted,
        // and "pick an e2ee- model or loosen the policy" would lead him astray.
        for (mistyped in listOf(
            "https://venice.ai/api/v1", "https://api.venice.ai.example.com/api/v1", "http://192.168.1.50:11434/v1"
        )) {
            for (policy in RoutePolicy.entries) {
                assertEquals("$mistyped under $policy", LLMError.EncryptedModelAtOtherAddress, errorOf { gate(mistyped, policy = policy).complete(request()) })
            }
        }
        // The scheme left off, or http typed: the mistake is the missing https, and that is what is said.
        for (plain in listOf("api.venice.ai/api/v1", "http://api.venice.ai/api/v1")) {
            for (policy in RoutePolicy.entries) {
                assertEquals("$plain under $policy", LLMError.PlainHttpRefused, errorOf { gate(plain, policy = policy).complete(request()) })
            }
        }
        // Options after the id are the same mistake at the right address.
        assertEquals(
            LLMError.EncryptedModelAtOtherAddress,
            errorOf { gate("https://api.venice.ai/api/v1", id = "$model:enable_e2ee=false").complete(request()) }
        )
        assertEquals(0, calls)

        // The right address and the plain id pass the gate, under the default policy too.
        runBlocking { gate("https://api.venice.ai/api/v1").complete(request()) }
        runBlocking { gate(" https://api.venice.ai/api/v1/ ").complete(request()) }
        assertEquals(2, calls)
        // A model that is not e2ee- at a hosted address is still the policy's to refuse.
        assertEquals(LLMError.PrivateRouteRequired, errorOf { gate("https://venice.ai/api/v1", id = "venice-uncensored-1-2").complete(request()) })
    }

    @Test
    fun `no model id of a hosted provider passes as a model on the phone, with or without a key`() {
        var calls = 0
        fun gate(policy: RoutePolicy, key: String?) = WrappedLLMProvider(
            FakeProvider("Google Gemini", completion = { calls++; response(it) }),
            {
                LLMConfig(
                    routePolicy = policy,
                    activeProvider = "Google Gemini",
                    selectedModels = mapOf("Google Gemini" to "gemini-nano"),
                    apiKeys = if (key == null) emptyMap() else mapOf("Google Gemini" to key)
                )
            }
        )
        // Without a key it is a set-up error like any hosted model; with one, the policy decides.
        assertEquals(LLMError.AuthMissing, errorOf { gate(RoutePolicy.ENCRYPTED, key = null).complete(hers()) })
        assertEquals(LLMError.PrivateRouteRequired, errorOf { gate(RoutePolicy.ENCRYPTED, key = "k").complete(hers()) })
        assertEquals(LLMError.PrivateRouteRequired, errorOf { gate(RoutePolicy.OWN_HARDWARE, key = "k").complete(request()) })
        assertEquals(0, calls)
    }

    @Test
    fun `a model his own Ollama relays to a company is refused through the compatible provider as well`() {
        val custom = "Custom OpenAI Compatible"
        var calls = 0
        // The default policy, his PC's Ollama at its /v1 address, a model it serves from its cloud.
        val relayed = LLMConfig(
            activeProvider = custom,
            selectedModels = mapOf(custom to "gpt-oss:120b-cloud"),
            customEndpoints = mapOf(custom to "http://192.168.1.20:11434/v1")
        )
        val wrapped = WrappedLLMProvider(FakeProvider(custom, completion = { calls++; response(it) }), { relayed })
        assertEquals(LLMError.PrivateRouteRequired, errorOf { wrapped.complete(request()) })
        assertEquals(LLMError.PrivateRouteRequired, errorOf { wrapped.streamComplete(hers()).toList() })
        assertEquals("nothing was handed to the provider", 0, calls)
    }

    @Test
    fun `a model on his own machine needs no key, a hosted one still does`() = runBlocking {
        val custom = "Custom OpenAI Compatible"
        val seenKeys = mutableListOf<String?>()
        val delegate = FakeProvider(custom, completion = { request -> seenKeys += request.providerConfig?.apiKey; response(request) })
        var config = LLMConfig(activeProvider = custom, selectedModels = mapOf(custom to "local-model"))
        val wrapped = WrappedLLMProvider(delegate, { config })

        for (own in listOf("http://127.0.0.1:8080/v1", "http://192.168.1.20:1234/v1", "http://desktop.local:8080/v1")) {
            config = config.copy(customEndpoints = mapOf(custom to own))
            wrapped.complete(request())
        }
        assertEquals(listOf<String?>("", "", ""), seenKeys)

        for (hosted in listOf("https://api.venice.ai/api/v1", "https://example.com/v1")) {
            config = config.copy(customEndpoints = mapOf(custom to hosted), routePolicy = RoutePolicy.ANY)
            assertEquals(hosted, LLMError.AuthMissing, errorOf { wrapped.complete(request()) })
        }
        assertTrue(apiKeyIsOptional(custom, "http://10.0.0.5:8080/v1"))
        assertFalse(apiKeyIsOptional(custom, ""))
        assertFalse("only the provider whose address he types", apiKeyIsOptional("OpenAI", "http://127.0.0.1:8080/v1"))
    }

    @Test
    fun `a key typed for one address is not handed to the next one the provider is pointed at`() = runBlocking {
        val custom = "Custom OpenAI Compatible"
        val seenKeys = mutableListOf<String?>()
        val delegate = FakeProvider(custom, completion = { request -> seenKeys += request.providerConfig?.apiKey; response(request) })
        var config = LLMConfig(
            routePolicy = RoutePolicy.ANY,
            activeProvider = custom,
            selectedModels = mapOf(custom to "some-model"),
            apiKeys = mapOf(custom to "venice-key"),
            apiKeyHosts = mapOf(custom to "api.venice.ai"),
            customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
        )
        val wrapped = WrappedLLMProvider(delegate, { config })

        wrapped.complete(request())
        // His own machine asks for no key: the request goes out, and without the Venice key.
        config = config.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        wrapped.complete(request())
        assertEquals(listOf<String?>("venice-key", ""), seenKeys)

        // Another service needs a key, and is not given this one: he is told which key is meant.
        config = config.copy(customEndpoints = mapOf(custom to "https://openrouter.ai/api/v1"))
        val failure = runCatching { wrapped.complete(request()) }.exceptionOrNull() as LLMException
        assertEquals(LLMError.KeyForOtherAddress, failure.error)
        assertFalse(failure.retryable)
        // With no key stored at all it is the plain set-up error it always was.
        config = config.copy(apiKeys = emptyMap(), apiKeyHosts = emptyMap())
        assertEquals(LLMError.AuthMissing, errorOf { wrapped.complete(request()) })
        assertEquals(2, seenKeys.size)
    }

    @Test
    fun `a key typed before the address is tied to the first host that answers, and not handed on after that`() = runBlocking<Unit> {
        val custom = "Custom OpenAI Compatible"
        val venice = "https://api.venice.ai/api/v1"
        val seenKeys = mutableListOf<String?>()
        var answers = true
        val delegate = FakeProvider(custom, completion = { request ->
            seenKeys += request.providerConfig?.apiKey
            if (!answers) throw java.net.ConnectException("nothing answers there")
            response(request)
        })
        // He pasted the key while the provider had no address, then typed the address.
        var config = LLMConfig(
            routePolicy = RoutePolicy.ANY,
            activeProvider = custom,
            selectedModels = mapOf(custom to "some-model"),
            apiKeys = mapOf(custom to "venice-key"),
            customEndpoints = mapOf(custom to "https://api.venise.ai/api/v1")
        )
        val ties = mutableListOf<String>()
        val wrapped = WrappedLLMProvider(
            delegate, { config },
            tieKey = { provider, endpoint, key ->
                ties += "$provider $endpoint"
                config = config.withKeyTiedTo(provider, endpoint, key)
            }
        )

        // A mistyped address that nothing answers at does not get the key tied to it.
        answers = false
        assertEquals(LLMError.Network, errorOf { wrapped.complete(request().copy(retryPolicy = RetryPolicy.NONE)) })
        assertEquals(emptyList<String>(), ties)
        assertTrue(config.keyIsUntied(custom))

        // The address he meant answers: the key is that host's from now on.
        answers = true
        config = config.copy(customEndpoints = mapOf(custom to venice))
        wrapped.complete(request())
        assertEquals(listOf("$custom $venice"), ties)
        assertEquals(mapOf(custom to "api.venice.ai"), config.apiKeyHosts)
        // Once is enough: the next reply does not write the setting again.
        wrapped.streamComplete(request()).toList()
        assertEquals(1, ties.size)

        // Later the provider is pointed at a machine on his desk. It gets no key.
        config = config.copy(customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1"))
        wrapped.complete(request())
        assertEquals(listOf<String?>("venice-key", "venice-key", "venice-key", ""), seenKeys)
        assertEquals(1, ties.size)
    }

    @Test
    fun `the host a key belongs to is also noted on a reply that is handed on in pieces, and failing to note it costs no reply`() = runBlocking<Unit> {
        val custom = "Custom OpenAI Compatible"
        val venice = "https://api.venice.ai/api/v1"
        val config = LLMConfig(
            routePolicy = RoutePolicy.ANY,
            activeProvider = custom,
            selectedModels = mapOf(custom to "some-model"),
            apiKeys = mapOf(custom to "venice-key"),
            customEndpoints = mapOf(custom to venice)
        )
        val delegate = FakeProvider(custom, completion = { request -> response(request) })
        val ties = mutableListOf<String>()
        val streamed = WrappedLLMProvider(delegate, { config }, tieKey = { provider, endpoint, _ -> ties += "$provider $endpoint" })
        assertTrue(streamed.streamComplete(request()).toList().isNotEmpty())
        assertEquals(listOf("$custom $venice"), ties)

        val failing = WrappedLLMProvider(delegate, { config }, tieKey = { _, _, _ -> throw java.io.IOException("the setting could not be written") })
        assertEquals(response(request()).content, failing.complete(request()).content)

        // A provider with a fixed address, and a machine that was sent no key, have nothing to note.
        val openAi = WrappedLLMProvider(
            FakeProvider("OpenAI", completion = { request -> response(request) }),
            { LLMConfig(routePolicy = RoutePolicy.ANY, apiKeys = mapOf("OpenAI" to "k")) },
            tieKey = { _, _, _ -> throw AssertionError("a fixed address has no host to tie a key to") }
        )
        openAi.complete(request())
        val keyless = WrappedLLMProvider(
            delegate,
            { config.copy(apiKeys = emptyMap(), customEndpoints = mapOf(custom to "http://192.168.1.20:8080/v1")) },
            tieKey = { _, _, _ -> throw AssertionError("no key was sent") }
        )
        keyless.complete(request())
    }

    @Test
    fun `a provider with no address is told so, also when its key belongs to an address it had`() {
        val custom = "Custom OpenAI Compatible"
        for (provider in listOf(custom, "Ollama", "Copilot API")) {
            var called = false
            val delegate = FakeProvider(provider, completion = { request -> called = true; response(request) })
            // The key is tied to the host the provider pointed at; then he cleared the address.
            val wrapped = WrappedLLMProvider(
                delegate,
                { LLMConfig(routePolicy = RoutePolicy.ANY, apiKeys = mapOf(provider to "k"), apiKeyHosts = mapOf(provider to "api.venice.ai")) }
            )
            assertEquals(provider, LLMError.AddressMissing, errorOf { wrapped.complete(request()) })
            assertFalse(called)
        }
        // And with neither an address nor a key, the address is what is asked for first:
        // whether a key is needed depends on where the address leads.
        val bare = WrappedLLMProvider(FakeProvider(custom, completion = { request -> response(request) }), { LLMConfig(routePolicy = RoutePolicy.ANY) })
        assertEquals(LLMError.AddressMissing, errorOf { bare.complete(request()) })
    }

    @Test
    fun `the model for her replies is used only on the provider it was typed for`() = runBlocking {
        val seen = mutableListOf<String?>()
        val custom = "Custom OpenAI Compatible"
        val base = LLMConfig(
            routePolicy = RoutePolicy.ANY,
            activeProvider = "OpenAI",
            activeModel = "gpt-4o",
            apiKeys = mapOf("OpenAI" to "k", custom to "k"),
            customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
            personaChatModel = "venice-uncensored-1-2",
            personaChatModelProvider = custom
        )
        val herRequest = hers().copy(modelOverride = base.personaChatModel)

        // Her replies were moved to another provider: the id is not sent there.
        val moved = WrappedLLMProvider(FakeProvider("OpenAI", completion = { seen += it.model; response(it) }), { base })
        val failure = runCatching { moved.complete(herRequest) }.exceptionOrNull() as LLMException
        assertEquals(LLMError.ReplyModelForOtherProvider, failure.error)
        assertFalse(failure.retryable)
        assertEquals(LLMError.ReplyModelForOtherProvider, errorOf { moved.streamComplete(herRequest).toList() })
        assertEquals(emptyList<String?>(), seen)

        // On the provider it was typed for it is used, however that provider's name is written.
        val right = WrappedLLMProvider(FakeProvider(custom, completion = { seen += it.model; response(it) }), { base })
        right.complete(herRequest)
        // A setting saved before the provider was recorded is taken as it always was.
        val unrecorded = WrappedLLMProvider(
            FakeProvider("OpenAI", completion = { seen += it.model; response(it) }),
            { base.copy(personaChatModelProvider = "") }
        )
        unrecorded.complete(herRequest)
        // The owner's own requests never carry her model and are never held to this.
        moved.complete(request())
        assertEquals(listOf<String?>("venice-uncensored-1-2", "venice-uncensored-1-2", "gpt-4o"), seen)
    }

    private fun wrapper(delegate: LLMProvider, endpoint: String) = WrappedLLMProvider(
        delegate = delegate,
        configProvider = {
            LLMConfig(
                routePolicy = RoutePolicy.ANY,
                activeProvider = delegate.name,
                activeModel = ProviderCatalog.defaultModel(delegate.name),
                apiKeys = mapOf(delegate.name to "test-key"),
                customEndpoints = mapOf(delegate.name to endpoint),
                ollamaUrl = endpoint
            )
        },
        retryRuntime = RetryRuntime(nowMillis = { 0L }, delayMillis = {}, jitterMillis = { 0L })
    )

    private class FakeProvider(
        override val name: String,
        private val stream: ((LLMRequest) -> Flow<String>)? = null,
        private val completion: suspend (LLMRequest) -> LLMResponse = { request ->
            LLMResponse("ok", 1, request.model.orEmpty(), name, 1)
        }
    ) : LLMProvider {
        override val availableModels: List<String> = emptyList()

        // A fake that is given a stream stands for a provider that streams while the model writes.
        override val streamsLive: Boolean = stream != null
        override suspend fun complete(request: LLMRequest): LLMResponse = completion(request)
        override fun streamComplete(request: LLMRequest): Flow<String> =
            stream?.invoke(request) ?: flow { emit(completion(request).content) }
        override suspend fun isAvailable(): Boolean = true
    }
}
