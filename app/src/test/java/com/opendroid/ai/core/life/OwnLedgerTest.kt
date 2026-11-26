package com.opendroid.ai.core.life

import com.opendroid.ai.core.llm.LLMProvider
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.LLMResponse
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.WrappedLLMProvider
import com.opendroid.ai.core.llm.error.LLMError
import com.opendroid.ai.core.llm.error.LLMException
import com.opendroid.ai.core.llm.providers.ProviderResponseParser
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Her own calls, counted: what the provider wrapper records under [OwnCall] and only
 * there, the rolling 24 hours, the thresholds an outing and a step need, and a ledger that
 * cannot be read failing closed.
 */
class OwnLedgerTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val hour = 60 * 60_000L
    private val day = 24 * hour
    private var now = 1_800_000_000_000L

    private fun ledger(file: File = File(folder.root, "persona/own_ledger.json")) = OwnLedger({ file }, { now })

    // ── Counting ─────────────────────────────────────────────────────────────────────

    @Test
    fun `limited calls count against the cap, upkeep and counters do not`() {
        val ledger = ledger()
        ledger.record(OwnPurpose.MOMENT, "e2ee-model", 100, 10, ok = true)
        ledger.record(OwnPurpose.OUTING_STEP, "e2ee-model", 100, 10, ok = true)
        ledger.record(OwnPurpose.SLEEP_PASS, "e2ee-model", 100, 10, ok = true)
        ledger.record(OwnPurpose.NOTEBOOK, "e2ee-model", 100, 10, ok = true)
        ledger.count(OwnPurpose.FETCH)
        ledger.count(OwnPurpose.PAID_SEARCH)

        assertEquals(148, ledger.left(150))
        val summary = ledger.summary(150)!!
        assertEquals(2, summary.used)
        assertEquals(1, summary.byPurpose[OwnPurpose.SLEEP_PASS])
        assertEquals(1, summary.byPurpose[OwnPurpose.FETCH])
    }

    @Test
    fun `the window rolls over 24 hours`() {
        val ledger = ledger()
        ledger.record(OwnPurpose.MOMENT, "m", null, null, ok = true)
        now += 23 * hour
        ledger.record(OwnPurpose.MOMENT, "m", null, null, ok = true)
        assertEquals(148, ledger.left(150))
        now += 2 * hour
        assertEquals(149, ledger.left(150))
    }

    @Test
    fun `an outing needs 20 left and a step 10`() {
        val ledger = ledger()
        repeat(130) { ledger.record(OwnPurpose.OUTING_STEP, "m", null, null, ok = true) }
        assertEquals(20, ledger.left(150))
        assertTrue(ledger.canStart(OwnLedger.Start.OUTING, 150))
        ledger.record(OwnPurpose.OUTING_STEP, "m", null, null, ok = true)
        assertFalse(ledger.canStart(OwnLedger.Start.OUTING, 150))
        assertTrue(ledger.canStart(OwnLedger.Start.STEP, 150))
        repeat(9) { ledger.record(OwnPurpose.OUTING_STEP, "m", null, null, ok = true) }
        assertEquals(10, ledger.left(150))
        assertTrue(ledger.canStart(OwnLedger.Start.STEP, 150))
        ledger.record(OwnPurpose.OUTING_STEP, "m", null, null, ok = true)
        assertFalse(ledger.canStart(OwnLedger.Start.STEP, 150))
        assertTrue(ledger.canStart(OwnLedger.Start.CALL, 150))
    }

    @Test
    fun `with none left the next room is when the oldest counted call drops out`() {
        val ledger = ledger()
        val first = now
        repeat(3) {
            ledger.record(OwnPurpose.MOMENT, "m", null, null, ok = true)
            now += hour
        }
        assertEquals(0, ledger.left(3))
        assertEquals(first + day, ledger.roomAgainAt(3))
        assertEquals(now, ledger.roomAgainAt(4))
    }

    @Test
    fun `a ledger that cannot be read fails closed`() {
        val file = File(folder.root, "persona/own_ledger.json")
        file.parentFile!!.mkdirs()
        file.writeText("{ not a ledger")
        val ledger = ledger(file)
        assertNull(ledger.left(150))
        assertFalse(ledger.canStart(OwnLedger.Start.OUTING, 150))
        assertFalse(ledger.canStart(OwnLedger.Start.STEP, 150))
        assertNull(ledger.summary(150))
        // A call recorded meanwhile is not written over the unread file.
        ledger.record(OwnPurpose.MOMENT, "m", null, null, ok = true)
        assertEquals("{ not a ledger", file.readText())
    }

    @Test
    fun `the ledger survives a restart and prunes calls older than 30 days`() {
        val file = File(folder.root, "persona/own_ledger.json")
        ledger(file).record(OwnPurpose.MOMENT, "m", 1, 2, ok = true)
        now += 31 * day
        val later = ledger(file)
        later.record(OwnPurpose.MOMENT, "m", 1, 2, ok = true)
        assertEquals(1, later.calls()!!.size)
        assertEquals(1, ledger(file).calls()!!.size)
    }

    @Test
    fun `the status line holds counts and a price only`() {
        val ledger = ledger()
        repeat(16) { ledger.record(OwnPurpose.MOMENT, "e2ee-x", 14_000, 600, ok = true) }
        repeat(19) { ledger.record(OwnPurpose.OUTING_STEP, "e2ee-x", 14_000, 600, ok = true) }
        repeat(6) { ledger.record(OwnPurpose.OWN_COMMAND, "e2ee-x", 14_000, 600, ok = true) }
        val line = ledger.summary(150)!!.statusLine()
        assertEquals("Calls on her own: 41 of 150 in the last 24 h (moments 16, outings 19, commands 6). About $0.25.", line)
    }

    @Test
    fun `prices follow the table, with typical sizes where tokens are unknown`() {
        val known = OwnLedger.Call(now, OwnPurpose.MOMENT, "e2ee-model", 1_000_000, 0)
        assertEquals(0.375, OwnPrices.usd(known), 1e-9)
        val eyes = OwnLedger.Call(now, OwnPurpose.EYES, "google-gemma-4-31b-it", null, null)
        assertTrue(OwnPrices.usd(eyes) < 0.001)
        assertEquals(0.01, OwnPrices.usd(OwnLedger.Call(now, OwnPurpose.PAID_SEARCH)), 1e-9)
        assertEquals(0.0, OwnPrices.usd(OwnLedger.Call(now, OwnPurpose.FETCH)), 1e-9)
    }

    // ── What the provider wrapper records ────────────────────────────────────────────

    private val config = LLMConfig(
        routePolicy = RoutePolicy.ANY,
        activeProvider = "OpenAI",
        activeModel = "gpt-4o",
        selectedModels = mapOf("OpenAI" to "gpt-4o"),
        apiKeys = mapOf("OpenAI" to "test-key")
    )

    private class Fake(
        private val fail: Boolean = false,
        override val streamsLive: Boolean = false,
        private val cachedTokens: Int? = null
    ) : LLMProvider {
        var calls = 0
        override val name = "OpenAI"
        override val availableModels = listOf("gpt-4o")
        override suspend fun complete(request: LLMRequest): LLMResponse {
            calls++
            if (fail) throw LLMException(LLMError.ServerError, "OpenAI", request.model.orEmpty(), status = 400, requestSent = true)
            return LLMResponse("a line", 120, request.model.orEmpty(), name, 1, promptTokens = 100, completionTokens = 20, cachedPromptTokens = cachedTokens)
        }

        override fun streamComplete(request: LLMRequest): Flow<String> = flow {
            calls++
            emit("a ")
            emit("line")
        }

        override suspend fun isAvailable() = true
    }

    private fun request() = LLMRequest(
        systemPrompt = "system",
        messages = listOf(ChatMessage(id = "1", text = "hi", sender = ChatMessage.Sender.USER)),
        responseFormat = ResponseFormat.TEXT
    )

    @Test
    fun `a call under OwnCall is recorded with its tokens and one without it is not`() = runBlocking {
        val ledger = ledger()
        val provider = WrappedLLMProvider(Fake(), { config })
        provider.complete(request())
        assertEquals(0, ledger.calls()!!.size)

        withContext(ledger.call(OwnPurpose.MOMENT)) { provider.complete(request()) }
        val calls = ledger.calls()!!
        assertEquals(1, calls.size)
        assertEquals(OwnPurpose.MOMENT, calls[0].purpose)
        assertEquals("gpt-4o", calls[0].model)
        assertEquals(100, calls[0].promptTokens)
        assertEquals(20, calls[0].completionTokens)
        assertTrue(calls[0].ok)
    }

    @Test
    fun `calls made inside a job started under OwnCall are counted, as the planner and re-evaluations are`() = runBlocking {
        val ledger = ledger()
        val provider = WrappedLLMProvider(Fake(), { config })
        withContext(ledger.call(OwnPurpose.OWN_COMMAND)) {
            coroutineScope {
                launch { provider.complete(request()) }
                async { provider.complete(request()) }.await()
            }
        }
        assertEquals(2, ledger.calls()!!.count { it.purpose == OwnPurpose.OWN_COMMAND })
    }

    @Test
    fun `a command of hers counts its calls and keeps what the host read from its cache`() = runBlocking {
        val ledger = ledger()
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val provider = WrappedLLMProvider(Fake(cachedTokens = 64), { config })
        withContext(OwnCall(OwnPurpose.OWN_COMMAND, CountedSink(ledger, calls))) {
            coroutineScope {
                // The planner and a re-evaluation, in the job of the command.
                launch { provider.complete(request()) }
                async { provider.complete(request()) }.await()
            }
            // A picture of herself made while it runs, at its call site.
            currentCoroutineContext()[OwnCall]!!.recordAs(OwnPurpose.PICTURE, "pic-model", ok = true)
        }
        assertEquals(3, calls.get())
        val own = ledger.calls()!!.filter { it.purpose == OwnPurpose.OWN_COMMAND }
        assertEquals(listOf(64, 64), own.map { it.cachedTokens })
        assertEquals(listOf(100, 100), own.map { it.promptTokens })
        assertEquals(1, ledger.calls()!!.count { it.purpose == OwnPurpose.PICTURE })
        // The command she writes in a moment of her own is counted through it.
        val agent = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
        assertTrue(agent.contains("com.opendroid.ai.core.life.CountedSink(ownLedger, calls)"))
    }

    @Test
    fun `a failed call that left the phone is recorded as one that failed`() = runBlocking {
        val ledger = ledger()
        val provider = WrappedLLMProvider(Fake(fail = true), { config })
        withContext(ledger.call(OwnPurpose.OUTING_STEP)) { runCatching { provider.complete(request()) } }
        val calls = ledger.calls()!!
        assertEquals(1, calls.size)
        assertFalse(calls[0].ok)
        assertEquals(149, ledger.left(150))
    }

    @Test
    fun `a request refused before it is sent is not recorded`() = runBlocking {
        val ledger = ledger()
        val noKey = config.copy(apiKeys = emptyMap())
        val provider = WrappedLLMProvider(Fake(), { noKey })
        withContext(ledger.call(OwnPurpose.MOMENT)) { runCatching { provider.complete(request()) } }
        assertEquals(0, ledger.calls()!!.size)
    }

    @Test
    fun `a streamed call under OwnCall is recorded once`() = runBlocking {
        val ledger = ledger()
        val replayed = WrappedLLMProvider(Fake(), { config }, retryRuntime = com.opendroid.ai.core.llm.RetryRuntime(delayMillis = {}))
        val live = WrappedLLMProvider(Fake(streamsLive = true), { config })
        withContext(ledger.call(OwnPurpose.MOMENT)) {
            assertEquals("a line", replayed.streamComplete(request()).toList().joinToString(""))
            assertEquals("a line", live.streamComplete(request()).toList().joinToString(""))
        }
        val calls = ledger.calls()!!
        assertEquals(2, calls.size)
        assertEquals(100, calls[0].promptTokens)
        assertNull(calls[1].promptTokens)
    }

    @Test
    fun `the OpenAI-style parser fills prompt and completion tokens from usage`() {
        val parsed = ProviderResponseParser.openAiChatCompletion(
            """{"choices":[{"message":{"content":"hi"},"finish_reason":"stop"}],"usage":{"prompt_tokens":12,"completion_tokens":3,"total_tokens":15}}""",
            "OpenAI", "gpt-4o"
        )
        assertEquals(12, parsed.promptTokens)
        assertEquals(3, parsed.completionTokens)
        assertEquals(15, parsed.tokensUsed)
        val none = ProviderResponseParser.openAiChatCompletion("""{"choices":[{"message":{"content":"hi"}}]}""", "OpenAI", "gpt-4o")
        assertNull(none.promptTokens)
        assertNull(none.completionTokens)
        assertNull(none.cachedPromptTokens)
        val cached = ProviderResponseParser.openAiChatCompletion(
            """{"choices":[{"message":{"content":"hi"}}],"usage":{"prompt_tokens":2000,"completion_tokens":3,"prompt_tokens_details":{"cached_tokens":1792}}}""",
            "OpenAI", "gpt-4o"
        )
        assertEquals(1792, cached.cachedPromptTokens)
    }

    // ── Her prompt cache ─────────────────────────────────────────────────────────────

    @Test
    fun `the prompt tokens a host read from its cache are kept as a count, and the status card says the share`() = runBlocking {
        val ledger = ledger()
        // Through the wrapper, from what the provider said.
        val cachedReply = WrappedLLMProvider(Fake(cachedTokens = 64), { config })
        withContext(ledger.call(OwnPurpose.MOMENT)) { cachedReply.complete(request()) }
        assertEquals(64, ledger.calls()!!.single().cachedTokens)

        ledger.recordWithCache(OwnPurpose.OUTING_STEP, "m", 1000, 50, 900, ok = true)
        // A host that says more came from the cache than was sent is not believed past what was sent.
        ledger.recordWithCache(OwnPurpose.MOMENT, "m", 100, 5, 500, ok = true)
        // A call whose host said nothing of the cache is left out of the share.
        ledger.record(OwnPurpose.MOMENT, "m", 5000, 5, ok = true)

        val calls = ledger.calls()!!
        assertEquals(listOf(64, 900, 100, null), calls.map { it.cachedTokens })
        val summary = ledger.summary(150)!!
        assertEquals(3, summary.cacheCalls)
        assertEquals(1200L, summary.cachePromptTokens)
        assertEquals(1064L, summary.cachedTokens)
        assertEquals(
            "Her prompt cache in 24 h: 88 % of 1200 prompt tokens were read from it (1064), over 3 calls.",
            summary.cacheLine()
        )
        // Counts only, and no line at all where no host said.
        assertNull(OwnLedger.summaryOf(listOf(OwnLedger.Call(now, OwnPurpose.MOMENT, "m", 10, 1)), 150, now).cacheLine())
        // A ledger written before the count existed reads as before.
        val old = File(folder.root, "old/own_ledger.json").apply {
            parentFile!!.mkdirs()
            writeText("""[{"at":$now,"purpose":"MOMENT","model":"m","promptTokens":10,"completionTokens":1,"ok":true}]""")
        }
        assertNull(ledger(old).calls()!!.single().cachedTokens)
    }
}
