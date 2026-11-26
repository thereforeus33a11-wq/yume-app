package com.opendroid.ai.core.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceApprovalParserTest {

    @Test
    fun `approve terms`() {
        for (u in listOf("approve", "Approve it", "yes", "yes please", "run", "run it", "go ahead", "okay do it")) {
            assertEquals(u, VoiceApprovalIntent.APPROVE, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `reject terms`() {
        for (u in listOf("cancel", "no", "No thanks", "stop", "reject", "don't run that", "do not run it")) {
            assertEquals(u, VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `reject wins over approve in mixed utterances`() {
        assertEquals(VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse("no, don't run it"))
        assertEquals(VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse("yes actually cancel that"))
    }

    @Test
    fun `negated approvals never approve and leave the plan waiting`() {
        for (u in listOf(
            "don't approve",
            "do not approve that",
            "don't go ahead",
            "don't let it run",
            "I don't want it to run",
            "never run that",
            "not yet, run it later",
            "nope, go ahead later"
        )) {
            assertEquals(u, VoiceApprovalIntent.NONE, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `refusals in other languages never approve`() {
        for (u in listOf(
            "run mat karo",
            "nahi, run mat karo",
            "approve mat karo",
            "isko execute mat karo",
            "nahi yaar, go ahead mat karna",
            "Não, não execute",
            "run nako",
            "nicht ausführen, run nicht"
        )) {
            assertEquals(u, VoiceApprovalIntent.NONE, VoiceApprovalParser.parse(u))
        }
        for (u in listOf("no gracias", "no lo ejecutes")) {
            assertEquals(u, VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `anything beyond a bare affirmative never approves`() {
        for (u in listOf("run it later", "do it tomorrow", "yes but wait", "go ahead with something else")) {
            assertEquals(u, VoiceApprovalIntent.NONE, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `bare affirmatives approve with punctuation, fillers and native words`() {
        for (u in listOf(
            "Yes.",
            "Go ahead!",
            "yes, run it",
            "ok, approve",
            "go ahead and run it",
            "please do it now",
            "approve the plan",
            "haan",
            "sí",
            "si",
            "sim"
        )) {
            assertEquals(u, VoiceApprovalIntent.APPROVE, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `don't run still rejects with a curly or missing apostrophe`() {
        for (u in listOf("don’t run that", "dont run that", "don’t do it", "dont execute")) {
            assertEquals(u, VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse(u))
        }
    }

    @Test
    fun `word boundaries - substrings do not match`() {
        // "know" contains "no", "canceled culture" is contrived but "runway" contains "run"
        assertEquals(VoiceApprovalIntent.NONE, VoiceApprovalParser.parse("I don't know"))
        assertEquals(VoiceApprovalIntent.NONE, VoiceApprovalParser.parse("show me the runway"))
    }

    @Test
    fun `anything else is a no-op`() {
        assertEquals(VoiceApprovalIntent.NONE, VoiceApprovalParser.parse("what's the weather"))
        assertEquals(VoiceApprovalIntent.NONE, VoiceApprovalParser.parse(""))
    }

    // ── A microphone he opened himself while a plan waits: an answer, or a new request ──

    @Test
    fun `a request that only contains a no, a stop or a cancel is not his answer to the plan`() {
        for (u in listOf(
            "stop the music",
            "cancel my seven o'clock alarm",
            "tell Sam there is no need to come",
            "no more notifications from the bee app",
            "stop the timer and call the beekeeper",
            "reject the call",
            "cancel that alarm",
            "don't run the dishwasher reminder today",
            "do not do anything before nine",
            "no lo ejecutes"
        )) {
            // The listen that follows the spoken prompt takes any of these for a no.
            assertEquals(u, VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse(u))
            // Opened by him it is a request, and is handed on as one.
            assertEquals(u, VoiceApprovalIntent.NONE, VoiceApprovalParser.parseAnswerOrRequest(u))
            assertFalse(u, VoiceApprovalParser.isBareReject(u))
        }
    }

    @Test
    fun `a no that is all he said is still a no`() {
        for (u in listOf(
            "no",
            "No.",
            "cancel",
            "Cancel it",
            "cancel that",
            "cancel the plan",
            "stop",
            "stop it",
            "reject",
            "No thanks",
            "no thank you",
            "no gracias",
            "no, cancel",
            "no no no",
            "don't run that",
            "do not run it",
            "don’t do it",
            "dont execute",
            "no, don't run it",
            "please cancel",
            "okay stop",
            "yes actually cancel that"
        )) {
            assertTrue(u, VoiceApprovalParser.isBareReject(u))
            assertEquals(u, VoiceApprovalIntent.REJECT, VoiceApprovalParser.parseAnswerOrRequest(u))
        }
    }

    @Test
    fun `a yes is understood the same way however the microphone was opened`() {
        for (u in listOf("approve", "yes", "Yes.", "go ahead and run it", "ok, approve", "haan", "sí")) {
            assertEquals(u, VoiceApprovalIntent.APPROVE, VoiceApprovalParser.parseAnswerOrRequest(u))
        }
        // What was never a yes nor a no stays neither.
        for (u in listOf("what's the weather", "run it later", "don't approve", "I don't know", "", "nope")) {
            assertEquals(u, VoiceApprovalIntent.NONE, VoiceApprovalParser.parseAnswerOrRequest(u))
            assertFalse(u, VoiceApprovalParser.isBareReject(u))
        }
    }

    @Test
    fun `nothing is a no for the listen he opened that is not one for the listen after the prompt`() {
        // The stricter rule only ever turns a no into a request, never anything into a no.
        for (u in listOf("no", "cancel it", "stop the music", "yes", "what's the weather", "know", "nothing", "cancelled")) {
            if (VoiceApprovalParser.parseAnswerOrRequest(u) == VoiceApprovalIntent.REJECT) {
                assertEquals(u, VoiceApprovalIntent.REJECT, VoiceApprovalParser.parse(u))
            }
        }
        assertFalse(VoiceApprovalParser.isBareReject("know"))
        assertFalse(VoiceApprovalParser.isBareReject("nothing"))
        assertFalse(VoiceApprovalParser.isBareReject("cancelled"))
    }
}
