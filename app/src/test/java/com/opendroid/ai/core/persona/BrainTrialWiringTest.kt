package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * How "Try her brain" is wired: her prompt in a try is built from the same pieces as her reply
 * in the chat, it goes through the same gate with the settings she would have, and nothing on
 * its way writes anything of hers or counts as a call of hers. The chat loop needs a phone to
 * run, so these tests read its source and fail when a piece of it moves away from the try's.
 */
class BrainTrialWiringTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    private val loop = source("core/agent/AgentLoop.kt")
    private val engine = source("core/persona/PersonaEngine.kt")
    private val reply = loop.substringAfter("private suspend fun executeSimpleQuery(").substringBefore("val replyId = ")
    private val trialRequest = engine.substringAfter("suspend fun trialRequest(").substringBefore("    /**\n     * True when no earlier talk")

    @Test
    fun `her prompt in a try is built from the same pieces as her reply to his talk in the chat`() {
        // What is held back: the route of her replies, in both.
        assertTrue(reply.contains("val holdsBack = if (personaOn) chatConfig.herRouteHoldsBack() else chatConfig.mainRouteHoldsBack()"))
        assertTrue(source("core/agent/RouteHoldBack.kt").contains("internal fun LLMConfig.herRouteHoldsBack(): Boolean = holdsBackDetails(RouteClassifier.personaRoute(this))"))
        assertTrue(trialRequest.contains("val heldBack = config.holdsBackDetails(RouteClassifier.personaRoute(config))"))
        // The context about him, read for his message.
        assertTrue(reply.contains("val relevantContext = memoryManager.getRelevantContext(userMsg.text, lean = holdsBack)"))
        assertTrue(trialRequest.contains("val readForHim = memoryManager.getRelevantContext(his, lean = heldBack)"))
        assertTrue(trialRequest.contains("relevantContext = readForHim,"))
        // The rows, shaped the same way, and as many of them.
        assertTrue(reply.contains("if (personaOn) PERSONA_HISTORY_MESSAGES else 10"))
        assertTrue(loop.contains("private const val PERSONA_HISTORY_MESSAGES = ${BrainTrial.HISTORY_ROWS}"))
        assertTrue(reply.contains("holdBackPrivateResults = holdsBack,"))
        assertTrue(trialRequest.contains("PersonaPrompts.shapeHistory("))
        assertTrue(trialRequest.contains("holdBackPrivateResults = heldBack,"))
        assertTrue(trialRequest.contains("nowMillis = clock()"))
        // Her prompt: the one builder, with the same pieces.
        val herPrompt = reply.substringAfter("suspend fun herPrompt(").substringBefore("promptWithoutPicture = ")
        assertTrue(herPrompt.contains("persona.chatSystemPrompt("))
        assertTrue(herPrompt.contains("relevantContext = relevantContext,"))
        assertTrue(herPrompt.contains("deviceActivity = shaped.deviceActivity +"))
        assertTrue(herPrompt.contains("cues = persona.libraryCues(shaped.dialogue),"))
        assertTrue(herPrompt.contains("lookFact(chatConfig)"))
        assertTrue(trialRequest.contains("chatSystemPrompt("))
        assertTrue(trialRequest.contains("deviceActivity = shaped.deviceActivity,"))
        assertTrue(trialRequest.contains("cues = libraryCues(shaped.dialogue),"))
        assertTrue(trialRequest.contains("lookLine = lookLine,"))
        assertTrue(trialRequest.contains("screenshotAttached = false,"))
        assertTrue(trialRequest.contains("trial = true"))
        // What the chat adds for a talk turn with nothing more on it is nothing: no heard line, no sight line, no planner's note.
        assertTrue(source("core/persona/PersonaPrompts.kt").contains("note?.trim()?.takeIf { it.isNotEmpty() }?.let {"))
        // The line about looks is worded in one place for both.
        val look = loop.substringAfter("private suspend fun lookFact(").substringBefore("private fun seenTurnMessages(")
        assertTrue(look.contains("hisLooks.get().replyFact(config, makesPictures = persona.makesPictures(config))"))
        assertTrue(source("ui/viewmodel/BrainTrialViewModel.kt").contains("hisLooks.get().replyFact(config, makesPictures = engine.makesPictures(config))"))
        // The request: her reply's own sampling, room and format, marked as hers.
        val request = loop.substringAfter("val chatRequest = LLMRequest(").substringBefore("provider.streamComplete(")
        assertTrue(request.contains("temperature = if (personaOn) com.opendroid.ai.core.persona.PersonaEngine.CHAT_TEMPERATURE else 0.5f"))
        assertTrue(request.contains("maxTokens = if (personaOn) com.opendroid.ai.core.persona.PersonaEngine.CHAT_MAX_TOKENS else 500"))
        assertTrue(request.contains("responseFormat = ResponseFormat.TEXT"))
        assertTrue(loop.contains("if (personaOn) persona.withChatModel(chatRequest, chatConfig) else chatRequest"))
        val replyRequest = engine.substringAfter("internal fun replyRequest(").substringBefore("/** Her replies want more variety")
        assertTrue(replyRequest.contains("temperature = CHAT_TEMPERATURE,"))
        assertTrue(replyRequest.contains("maxTokens = CHAT_MAX_TOKENS,"))
        assertTrue(replyRequest.contains("responseFormat = ResponseFormat.TEXT"))
        assertTrue(trialRequest.contains("return withChatModel(replyRequest(systemPrompt, shaped.dialogue), config)"))
    }

    @Test
    fun `a try goes through the same gate, judged with the settings she would have, and ties no key`() {
        val viewModel = source("ui/viewmodel/BrainTrialViewModel.kt")
        assertTrue(viewModel.contains("send = { config, request -> factory.providerFor(HerBrain.PROVIDER, config).complete(request) }"))
        val factory = source("core/llm/LLMProviderFactory.kt")
        val providerFor = factory.substringAfter("fun providerFor(name: String, config: LLMConfig): LLMProvider {").substringBefore("private fun rawProvider(")
        assertTrue(providerFor.contains("configProvider = { config },"))
        assertFalse(providerFor.contains("tieKey"))
        assertFalse(providerFor.contains("updateConfig"))
        // Each model is asked with the settings "Use this one" would leave.
        val trial = source("core/persona/BrainTrial.kt")
        assertTrue(trial.contains("val asIfHers = BrainChoice.withBrain(config, model)"))
        assertTrue(trial.contains("val request = prompt(asIfHers, rows)"))
        assertTrue(trial.contains("val response = send(asIfHers, request)"))
        // The chat he is in is read, never made.
        assertTrue(viewModel.contains("conversations.currentSessionId.first()?.let { conversations.getLastMessages(it, HISTORY_ROWS) }.orEmpty()"))
        assertFalse(viewModel.contains("ensureCurrentSessionId"))
    }

    @Test
    fun `nothing on a try's way writes anything of hers, uses up what she overheard, or counts as her own call`() {
        val prompt = engine.substringAfter("suspend fun chatSystemPrompt(").substringBefore("suspend fun trialRequest(")
        assertTrue(prompt.contains("(if (trial) ownLife.overheardNow(config) else ownLife.overheard(config))"))
        assertEquals(1, Regex("""ownLife\.overheard\(config\)""").findAll(prompt).count())
        val life = source("core/life/OwnLife.kt")
        assertTrue(life.contains("if (config.personaOwnLife && config.personaOpenMic) heard?.peek() else null"))
        val peek = source("core/life/ears/Overheard.kt").substringAfter("fun peek(): Taken? = synchronized(lock) {").substringBefore("/** How many lines")
        for (write in listOf("lines.clear()", "since = ", "shown = ", "shownAt = ", "othersMillis = ", "anyoneMillis = ")) {
            assertFalse(write, peek.contains(write))
        }
        val writes = listOf(
            "insertMessage", "storeMessage", "deleteMessage", "withoutThoughts", "keepThought", "thoughts.keep", "saveOwnTime",
            "updateMood", "recordReflection", "onReply(", "memory.apply", "HerLog", "herLog", "OwnCall", "counted(", "ownPictureFor",
            "turnTaken", "ownLife.overheard(", "updateConfig", "ensureCurrentSessionId", "createSession"
        )
        val trial = source("core/persona/BrainTrial.kt")
        val viewModel = source("ui/viewmodel/BrainTrialViewModel.kt")
        // The screen's one write is "Use this one", his choice, through save.
        val tryPath = viewModel.substringAfter("fun start() {").substringBefore("fun stop() {")
        for (write in writes) {
            assertFalse("trialRequest: $write", trialRequest.contains(write))
            assertFalse("BrainTrial: $write", trial.contains(write))
            assertFalse("the try in the screen: $write", tryPath.contains(write) || tryPath.contains("save {"))
        }
        assertEquals(1, Regex("""save \{""").findAll(viewModel).count())
        assertTrue(viewModel.substringAfter("fun use(id: String) {").contains("save { BrainChoice.use(it, id) }"))
    }
}
