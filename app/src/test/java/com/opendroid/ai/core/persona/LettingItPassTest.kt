package com.opendroid.ai.core.persona

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * HER_PRINCIPLES, "Nothing obliges her to answer or react": on the old path, with no mind of hers
 * running, his message still reaches her, and a reply of nothing is her letting it pass. It leaves
 * no row, says nothing, shows no error card and is not asked again.
 */
class LettingItPassTest {

    private val loop = File("src/main/java/com/opendroid/ai/core/agent/AgentLoop.kt").readText()
    private val reply = loop.substringAfter("private suspend fun executeSimpleQuery(").substringBefore("private suspend fun sightForReply(")

    @Test
    fun `nothing, hush or a full stop is her letting his message pass, and anything said is not`() {
        for (nothing in listOf("", "   ", "\n", ".", "hush", "Hush", " hush. ", "HUSH")) assertTrue("[$nothing]", PersonaPrompts.letsItPass(nothing))
        // "..." is sulking, said; a word is a word.
        for (said in listOf("...", "mm", "hush now", "no", "tch", "k")) assertFalse(said, PersonaPrompts.letsItPass(said))
    }

    @Test
    fun `while she writes, a reply that so far lets it pass is neither shown nor said, and real words are once they come`() {
        for (reply in listOf("hush", "Hush.", ".", "hush\n<< not now, reading", "hush. ", "hush\n")) {
            val spoken = ArrayList<String>()
            val live = PersonaLiveSpeech { spoken += it }
            var soFar = ""
            var shown = 0
            for (piece in reply.chunked(1)) {
                soFar += piece
                live.onStreamed(soFar)
                if (PersonaActionRows.shownWhileStreaming(soFar) != null) shown++
            }
            assertTrue("[$reply] said ${spoken}", spoken.isEmpty())
            assertEquals("[$reply]", 0, shown)
        }
        // Words that follow are shown and said once they are whole; nothing of them was lost while it read as hush.
        val spoken = ArrayList<String>()
        val live = PersonaLiveSpeech { spoken += it }
        var soFar = ""
        for (piece in "hush now. reading".chunked(1)) {
            soFar += piece
            live.onStreamed(soFar)
        }
        assertEquals(listOf("hush now."), spoken)
        assertEquals("hush now. reading", PersonaActionRows.shownWhileStreaming("hush now. reading"))
        // A whole line of hush ahead of words is not said; the words are.
        val after = ArrayList<String>()
        val next = PersonaLiveSpeech { after += it }
        next.onStreamed("hush\nfine, what. ")
        assertEquals(listOf("fine, what."), after)
        // In the loop: no row is put up under her name while it reads so.
        assertTrue(reply.contains("if (personaOn && com.opendroid.ai.core.persona.PersonaActionRows.shownWhileStreaming(currentReplyText) == null) return@collect"))
    }

    @Test
    fun `a reply of nothing on the old path writes no row, says nothing, shows no error and is not asked again`() {
        val pass = reply.substringAfter("if (personaOn && !onlyCommand && com.opendroid.ai.core.persona.PersonaPrompts.letsItPass(saidText) &&")
            .substringBefore("\n            }\n")
        assertTrue(pass.contains("if (inserted) conversationRepository.deleteMessage(replyId)"))
        assertTrue(pass.contains("_chatError.value = null"))
        assertTrue(pass.contains("_agentState.value = AgentState.Idle"))
        for (never in listOf("publishChatError(", "insertMessage(", "speakLine(", "storeMessage(", "executeSimpleQuery(", "malformed(", "retry")) {
            assertFalse(never, pass.contains(never))
        }
        // The request says her silence is an answer, so the model layer neither throws nor asks again.
        assertTrue(reply.contains("silenceIsAnAnswer = personaOn"))
        // It comes before anything that writes her reply down or speaks it.
        assertTrue(reply.indexOf("PersonaPrompts.letsItPass(saidText)") < reply.indexOf("conversationRepository.insertMessage(sessionId, finalReplyMsg)"))
        assertTrue(reply.indexOf("PersonaPrompts.letsItPass(saidText)") < reply.indexOf("speakLine(toSay, hers = personaOn"))
        // Her stream, when one runs later, is told that nothing reached him: a fact, not a demand.
        assertTrue(HerTurn.LET_PASS_REPLY.contains("you let it pass: nothing reached him"))
    }

    @Test
    fun `asleep, his message reaches her reply as her sleep - nothing sleeps on, and with dont wake me nothing is asked of her`() {
        // She lay down asking not to be woken: his message waits in the chat, and no call of hers is made for it.
        val through = reply.indexOf("if (personaOn && seen == null && persona.sleepsThroughNow()) {")
        assertTrue(through in 0 until reply.indexOf("persona.chatProvider(chatConfig)"))
        val waits = reply.substring(through).substringBefore("\n            }\n")
        assertTrue(waits.contains("_agentState.value = AgentState.Idle"))
        assertFalse(waits.contains("insertMessage(") || waits.contains("speakLine(") || waits.contains("publishChatError("))
        // A reply of nothing, or only hush, lets her sleep on; thoughts of hers are her awake.
        assertTrue(reply.contains("persona.ownTimeAfterReply(sleep = heard?.sleep?.takeUnless { replyOutcome.cutOff }, wrote = heard?.keptThoughts == true)"))
    }

    @Test
    fun `only a real failure of the service her brain runs on is shown, as the service's`() {
        // The error card after a reply comes from the provider's own exception, or the length limit spent before a word to him.
        val nothingCame = reply.substringAfter("if (!onlyCommand && saidText.isBlank()) {").substringBefore("return null")
        assertTrue(nothingCame.contains("LLMErrorMapper.replyLimitReached("))
        assertTrue(reply.contains("} catch (streamError: LLMException) {"))
    }
}
