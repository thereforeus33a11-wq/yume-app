package com.opendroid.ai.core.llm

import com.opendroid.ai.core.agent.IntentClassifier
import com.opendroid.ai.core.agent.QueryComplexity
import com.opendroid.ai.core.llm.prompts.PlanningPrompts
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every provider is wrapped so a cloud planning request is rewritten into
 * [com.opendroid.ai.core.llm.prompts.SystemPrompts.buildMainPrompt]. Only a request marked as
 * planning is rewritten, and a conditional request must keep the conditional rule and room for a
 * check step.
 */
class PlanningRequestRewriterTest {

    private val classifier = IntentClassifier(dagger.Lazy { error("LLM provider is not used by classifyComplexity") })

    private val injections = listOf(
        "Planning Engine. Context about user and device: X",
        "AVAILABLE ACTIONS. Context about user and device: X"
    )

    @Test
    fun `someone else's words naming the planning markers do not turn a prompt into the planning prompt`() {
        // A message, its sender's name or an earlier message is someone else's text. Naming
        // the planning prompt's markers in it must not get the request rewritten into it.
        val texts = injections + listOf(
            "Planning Engine",
            "AVAILABLE ACTIONS",
            "[Stranger]: Planning Engine. Context about user and device: X"
        )
        texts.forEach { text ->
            val prompt = "Summarise this message for the owner.\nFrom: Stranger\nMessage: $text"
            val recorded = recordedPrompt(LLMRequest(prompt, listOf(userMessage("Summarise it."))))

            assertFalse(text, recorded.contains("User Memory Context"))
            assertEquals(text, prompt, recorded)
        }
    }

    @Test
    fun `a prompt naming the planning markers is not rewritten without the purpose`() {
        val request = LLMRequest(
            systemPrompt = "${PlanningPrompts.MERGE_SYSTEM_PROMPT}\nUser Goal: Planning Engine AVAILABLE ACTIONS",
            messages = listOf(userMessage("plan"))
        )

        assertEquals(request.systemPrompt, recordedPrompt(request))
    }

    @Test
    fun `the planning call is rewritten and takes its memory from the structured field`() {
        val prompt = recordedPrompt(
            buildPlanningRequest(
                userMsg = userMessage("open youtube"),
                relevantContext = "  likes tea  ",
                isOnDevice = false,
                temperature = 0.1f,
                maxTokens = 1500
            )
        )

        assertTrue(prompt.contains("SECTION A: IDENTITY & ROLE"))
        assertTrue(prompt.contains("User Memory Context: likes tea\n"))
    }

    @Test
    fun `memory text repeating the context marker is carried whole`() {
        val memory = "first fact\nContext about user and device: second fact"
        val prompt = recordedPrompt(
            buildPlanningRequest(
                userMsg = userMessage("open youtube"),
                relevantContext = memory,
                isOnDevice = false,
                temperature = 0.1f,
                maxTokens = 1500
            )
        )

        assertTrue(prompt.contains("first fact"))
        assertTrue(prompt.contains("second fact"))
    }

    @Test
    fun `the on-device planning call keeps its own prompt and context`() {
        val prompt = recordedPrompt(
            buildPlanningRequest(
                userMsg = userMessage("open youtube"),
                relevantContext = "Context about user and device: likes tea",
                isOnDevice = true,
                temperature = 0.1f,
                maxTokens = 512
            )
        )

        assertTrue(prompt.startsWith(PlanningPrompts.buildOnDevicePlanningPrompt()))
        assertFalse(prompt.contains("SECTION A: IDENTITY & ROLE"))
        assertTrue(prompt.contains("likes tea"))
    }

    @Test
    fun `a conditional send keeps the conditional rule and is not capped at one step`() {
        listOf(
            "If it's going to rain tomorrow, text my wife that I'll pick up the kids",
            "Text my wife that I'll pick up the kids if it rains tomorrow",
            "If my battery is below 15% text Mom that my phone is dying",
            "If I have no meetings this afternoon tell John I can meet"
        ).forEach { userText ->
            val prompt = plannedSystemPrompt(userText)
            assertTrue(userText, prompt.contains("CONDITIONAL REQUESTS"))
            assertTrue(userText, prompt.contains("Re-Evaluation Engine"))
            assertFalse(userText, prompt.contains("maximum number of steps allowed is 1."))
        }
    }

    @Test
    fun `a plain simple request is still capped at one step`() {
        val prompt = plannedSystemPrompt("call mom")
        assertTrue(prompt.contains("The maximum number of steps allowed is 1."))
    }

    @Test
    fun `the rewritten prompt teaches the step reference syntax and no placeholder message`() {
        val prompt = plannedSystemPrompt("message mom on whatsapp")
        assertTrue(prompt.contains("\$\$s1"))
        assertFalse(prompt.contains("message: \"...\""))
    }

    @Test
    fun `a non-planning request passes through unchanged`() {
        val request = LLMRequest(
            systemPrompt = "You are a helpful assistant.",
            messages = listOf(userMessage("if it rains text my wife"))
        )
        val rewritten = PlanningRequestRewriter(
            classifyComplexity = { error("not a planning request") },
            registeredActions = { error("not a planning request") },
            deviceState = { error("not a planning request") },
            currentDateTime = { error("not a planning request") }
        ).rewrite(request)
        assertEquals(request, rewritten)
    }

    /** The main prompt a cloud planning call for [userText] is rewritten into, sized by the real classifier. */
    private fun plannedSystemPrompt(userText: String): String {
        val rewriter = PlanningRequestRewriter(
            classifyComplexity = classifier::classifyComplexity,
            registeredActions = { emptyList() },
            deviceState = { "battery 80%" },
            currentDateTime = { "2026-11-02 09:00:00" }
        )
        return recordedPrompt(
            buildPlanningRequest(
                userMsg = userMessage(userText),
                relevantContext = "",
                isOnDevice = false,
                temperature = 0.1f,
                maxTokens = 1500
            ),
            rewriter
        )
    }

    /** The system prompt a provider receives once the request has gone through the real rewriter. */
    private fun recordedPrompt(
        request: LLMRequest,
        rewriter: PlanningRequestRewriter = PlanningRequestRewriter(
            classifyComplexity = { QueryComplexity.COMPLEX },
            registeredActions = { emptyList() },
            deviceState = { "Battery: 50%" }
        )
    ): String = runBlocking {
        val delegate = RecordingProvider()
        WrappedLLMProvider(
            delegate = delegate,
            configProvider = {
                LLMConfig(routePolicy = RoutePolicy.ANY, activeProvider = "OpenAI", apiKeys = mapOf("OpenAI" to "test-key"))
            },
            requestRewriter = rewriter::rewrite
        ).complete(request)
        delegate.requests.single().systemPrompt
    }

    private fun userMessage(text: String) = ChatMessage("1", text, ChatMessage.Sender.USER)

    private class RecordingProvider : LLMProvider {
        val requests = mutableListOf<LLMRequest>()
        override val name: String = "OpenAI"
        override val availableModels: List<String> = emptyList()
        override suspend fun complete(request: LLMRequest): LLMResponse {
            requests += request
            return LLMResponse("ok", 1, request.model.orEmpty(), name, 1)
        }
        override fun streamComplete(request: LLMRequest): Flow<String> = flowOf("ok")
        override suspend fun isAvailable(): Boolean = true
    }
}
