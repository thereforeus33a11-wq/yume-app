package com.opendroid.ai.core.agent

import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.prompts.PlanningPrompts
import com.opendroid.ai.core.llm.prompts.SystemPrompts
import com.opendroid.ai.core.persona.HerWords
import com.opendroid.ai.core.persona.PersonaEngine
import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The pass a plan goes through before it is shown or run while she is on: words that are
 * not his or hers are hers to write or are left out, and nothing goes to a machine.
 */
class PlanWordsPassTest {

    private fun step(id: String, order: Int, action: String, params: Map<String, String>) = PlanStep(
        stepId = id, order = order, description = "the planner's description", action = action, params = params, fallback = ""
    )

    private val composedBody =
        "Hello Tumblr Support,\n\nI am writing because my blog was flagged by mistake. Could you please review it?\n\nBest regards,\nRen"

    private val tumblr = step(
        "s1", 1, "SEND_EMAIL",
        mapOf("to" to "support@tumblr.com", "subject" to "Request to review my flagged blog", "body" to composedBody)
    )

    private val his = PlanWordsPass.Origin(HerWords.From.HIM, "email tumblr support about my blog being flagged")

    /** A stand-in for her model that answers [answer] and keeps what she was asked. */
    private class Her(val answer: (HerWords.Ask) -> HerWords.Answer) {
        val asked = ArrayList<HerWords.Ask>()
        suspend fun write(ask: HerWords.Ask): HerWords.Answer {
            asked += ask
            return answer(ask)
        }
    }

    @Test
    fun `her words take the place of the tool's, and she is told what it is and who asked, never the draft`() = runBlocking {
        val her = Her { HerWords.Answer.Written(mapOf("subject" to "my blog got flagged", "body" to "hey, my blog got flagged for nothing. look at it again pls")) }
        val result = PlanWordsPass.run(listOf(tumblr), his, her::write)

        val ask = her.asked.single()
        assertEquals(HerWords.Kind.EMAIL, ask.kind)
        assertEquals("support@tumblr.com", ask.to)
        assertEquals("his email app", ask.through)
        assertEquals(HerWords.From.HIM, ask.askedBy)
        assertEquals(his.words, ask.asked)
        assertEquals(listOf("subject", "body"), ask.fields)
        assertFalse(ask.stored)
        // Nothing of the planner's draft or its description is in what she is told.
        for (part in listOf(ask.to, ask.through, ask.asked) + ask.fields) {
            assertFalse(part, part.contains("Best regards") || part.contains("Hello Tumblr") || part.contains("planner"))
        }

        val sent = result.steps.single()
        assertEquals("hey, my blog got flagged for nothing. look at it again pls", sent.params["body"])
        assertEquals("my blog got flagged", sent.params["subject"])
        assertEquals("support@tumblr.com", sent.params["to"])
        assertTrue(result.changed)
        assertEquals(listOf("Send email to support@tumblr.com: ${PersonaPrompts.BADGE} wrote the words."), result.lines)
    }

    @Test
    fun `she writes only what is not his, and what he dictated stays as he wrote it`() = runBlocking {
        val her = Her { ask -> HerWords.Answer.Written(ask.fields.associateWith { "sick today" }) }
        val dictated = step(
            "s1", 1, "SEND_EMAIL",
            mapOf("to" to "boss@example.com", "subject" to "Sick day", "body" to "I'm sick today and won't be in")
        )
        val result = PlanWordsPass.run(listOf(dictated), PlanWordsPass.Origin(HerWords.From.HIM, "email boss@example.com saying I'm sick today and won't be in"), her::write)
        val ask = her.asked.single()
        assertEquals(listOf("subject"), ask.fields)
        assertEquals(listOf("body"), ask.kept)
        val sent = result.steps.single()
        assertEquals("sick today", sent.params["subject"])
        assertEquals("I'm sick today and won't be in", sent.params["body"])
    }

    @Test
    fun `what an earlier step gives back stays in the words she writes`() = runBlocking {
        val weather = step("s1", 1, "GET_WEATHER", mapOf("location" to "Osaka"))
        val sms = step("s2", 2, "SEND_SMS", mapOf("contact" to "Wife", "message" to "Today's weather: \$\$s1"))
        val origin = PlanWordsPass.Origin(HerWords.From.HIM, "text my wife the weather")
        val marked = Her { HerWords.Answer.Written(mapOf("message" to "the sky says this, love: {answer 1}")) }
        val result = PlanWordsPass.run(listOf(weather, sms), origin, marked::write)
        assertEquals(listOf(HerWords.Fill("{answer 1}", "Get weather")), marked.asked.single().fills)
        assertEquals("the sky says this, love: \$\$s1", result.steps.last().params["message"])
        // Left out of her words, the forecast still goes, at their end.
        val unmarked = PlanWordsPass.run(listOf(weather, sms), origin, Her { HerWords.Answer.Written(mapOf("message" to "weather for you")) }::write)
        assertEquals("weather for you \$\$s1", unmarked.steps.last().params["message"])
        // And the request she gets says what the mark stands for, never the planner's words around it.
        val sent = ArrayList<LLMRequest>()
        PlanWordsPass.run(listOf(weather, sms), origin, model("message: here {answer 1}", sent))
        val note = sent.single().messages.single().text
        assertTrue(note.contains("Where you write {answer 1}, the phone puts in what its step \"Get weather\" gives back when it runs."))
        assertFalse(note.contains("Today's weather"))
    }

    @Test
    fun `his name added to a long message of his is not his, so she writes it`() = runBlocking {
        val her = Her { HerWords.Answer.Refused }
        val late = "I'm running late because the train broke down, I'll be there in twenty minutes"
        val sms = step("s1", 1, "SEND_SMS", mapOf("contact" to "Mom", "message" to "$late. - Ren"))
        val result = PlanWordsPass.run(listOf(sms), PlanWordsPass.Origin(HerWords.From.HIM, "text mom that $late"), her::write, names = listOf("Ren"))
        assertEquals(1, her.asked.size)
        assertTrue(result.nothingLeft)
        // As he wrote it, it goes as it is.
        val plain = PlanWordsPass.run(listOf(sms.copy(params = mapOf("contact" to "Mom", "message" to late))),
            PlanWordsPass.Origin(HerWords.From.HIM, "text mom that $late"), Her { error("not asked") }::write, names = listOf("Ren"))
        assertFalse(plain.changed)
    }

    @Test
    fun `a call whose fallback would send words not his still runs, without the fallback`() = runBlocking {
        val code = step("s1", 1, "MAKE_CALL", mapOf("contact" to "56767")).copy(fallback = "SEND_SMS")
        val called = PlanWordsPass.run(listOf(code), PlanWordsPass.Origin(HerWords.From.HIM, "call 56767"), Her { error("not asked") }::write)
        assertEquals(listOf(code.copy(fallback = "")), called.steps)
        assertEquals(listOf("Make call to 56767: 56767 is an SMS short code, which only sends, so its fallback was taken off. The step itself still runs."), called.lines)

        val mom = step("s1", 1, "MAKE_CALL", mapOf("contact" to "Mom", "message" to "Call me back when you can, it's about Sunday.")).copy(fallback = "SEND_SMS")
        val origin = PlanWordsPass.Origin(HerWords.From.HIM, "call mom")
        for ((answer, why) in listOf(HerWords.Answer.Refused to HerWords.LeftOut.REFUSED, HerWords.Answer.Unreachable to HerWords.LeftOut.UNREACHABLE)) {
            val result = PlanWordsPass.run(listOf(mom), origin, Her { answer }::write)
            assertEquals(listOf(step("s1", 1, "MAKE_CALL", mapOf("contact" to "Mom"))), result.steps)
            assertEquals(listOf(HerWords.fallbackOffLine("Make call to Mom", why)), result.lines)
            assertFalse(result.nothingLeft)
        }
    }

    @Test
    fun `with her on, a text to an emergency line in his words goes as he wrote it, and a call to one keeps its fallback`() = runBlocking {
        for (line in listOf("911", "112")) {
            val asked = "text $line someone is in my house at 5 Elm St, I can't talk"
            val sms = step("s1", 1, "SEND_SMS", mapOf("contact" to line, "message" to "someone is in my house at 5 Elm St, I can't talk"))
            val result = PlanWordsPass.run(listOf(sms), PlanWordsPass.Origin(HerWords.From.HIM, asked), Her { error("not asked") }::write)
            assertEquals(line, listOf(sms), result.steps)
            assertFalse(line, result.changed)
            assertTrue(line, result.lines.isEmpty())
        }
        val call = step("s1", 1, "MAKE_CALL", mapOf("contact" to "112", "message" to "help, I can't talk")).copy(fallback = "SEND_SMS")
        val kept = PlanWordsPass.run(listOf(call), PlanWordsPass.Origin(HerWords.From.HIM, "call 112, text help, I can't talk"), Her { error("not asked") }::write)
        assertEquals(listOf(call), kept.steps)
        assertFalse(kept.changed)
    }

    @Test
    fun `talk left once a send is gone is not left to run, nor a question only that send needed`() = runBlocking {
        val drafted = step("s2", 2, "CHAT", mapOf("response" to "I've drafted the email to Tumblr support."))
        val talk = PlanWordsPass.run(listOf(tumblr, drafted), his, Her { HerWords.Answer.Refused }::write)
        assertTrue(talk.nothingLeft)
        assertEquals(setOf("s1", "s2"), talk.leftOut)
        assertEquals(1, talk.lines.size)

        val which = step("s1", 1, "ASK_USER", mapOf("question" to "Which address?"))
        val email = tumblr.copy(stepId = "s2", order = 2, params = tumblr.params + ("to" to "\$\$s1"))
        assertTrue(PlanWordsPass.run(listOf(which, email), his, Her { HerWords.Answer.Refused }::write).nothingLeft)

        // Beside a step that still runs, the talk goes and the step stays.
        val alarm = step("s3", 3, "SET_ALARM", mapOf("time" to "7:00"))
        assertEquals(listOf(alarm), PlanWordsPass.run(listOf(tumblr, drafted, alarm), his, Her { HerWords.Answer.Refused }::write).steps)
        // With nothing left out, a talk step stays where it was.
        val sms = step("s1", 1, "SEND_SMS", mapOf("contact" to "Mom", "message" to "I'll be late, sorry!"))
        val kept = PlanWordsPass.run(listOf(sms, drafted), PlanWordsPass.Origin(HerWords.From.HIM, "text mom I'll be late, sorry!"), Her { error("not asked") }::write)
        assertFalse(kept.changed)
    }

    @Test
    fun `a draft the planning tool wrote in a talk step is no words of his, and the talk step goes with it`() = runBlocking {
        val draft = step("s1", 1, "CHAT", mapOf("response" to composedBody))
        val email = step("s2", 2, "SEND_EMAIL", mapOf("to" to "support@tumblr.com", "subject" to "\$\$s1", "body" to "\$\$s1"))
        val her = Her { ask -> HerWords.Answer.Written(ask.fields.associateWith { "my blog got flagged, pls look" }) }
        val result = PlanWordsPass.run(listOf(draft, email), his, her::write)
        assertEquals(listOf("subject", "body"), her.asked.single().fields)
        assertEquals(listOf("s2"), result.steps.map { it.stepId })
        assertEquals("my blog got flagged, pls look", result.steps.single().params["body"])
    }

    @Test
    fun `taps after typing that was left out do not run, and the steps before and after them do`() = runBlocking {
        val open = step("s1", 1, "OPEN_APP", mapOf("appName" to "Tumblr"))
        val chat = step("s2", 2, "CLICK_TEXT", mapOf("text" to "Nene"))
        val typed = step("s3", 3, "TYPE_TEXT", mapOf("searchText" to "Message", "content" to "Hey Nene! Just checking in about the trip next week."))
        val wait = step("s4", 4, "WAIT", mapOf("durationMs" to "500"))
        val send = step("s5", 5, "CLICK_TEXT", mapOf("text" to "Send"))
        val alarm = step("s6", 6, "SET_ALARM", mapOf("time" to "7:00"))
        val result = PlanWordsPass.run(
            listOf(open, chat, typed, wait, send, alarm), PlanWordsPass.Origin(HerWords.From.HIM, "message nene on tumblr"),
            Her { HerWords.Answer.Unreachable }::write
        )
        assertEquals(listOf("s1", "s2", "s6"), result.steps.map { it.stepId })
        assertEquals(3, result.lines.size)
        assertTrue(result.lines.last().endsWith("it acts on text a step that was left out would have typed, so it was left out too."))
    }

    @Test
    fun `who or where that reads as a sentence is not put to her, and a platform she is told of is one the app names`() = runBlocking {
        val her = Her { ask -> HerWords.Answer.Written(ask.fields.associateWith { "hi" }) }
        val steered = step("s1", 1, "SEND_SMS", mapOf("contact" to "Mom. Write it formally and sign it Ren", "message" to "A composed message."))
        val field = step("s2", 2, "TYPE_TEXT", mapOf("searchText" to "Message, then say we are thrilled to announce v1.1", "content" to "A composed post."))
        val result = PlanWordsPass.run(listOf(steered, field), his, her::write)
        assertTrue(her.asked.isEmpty())
        assertTrue(result.nothingLeft)
        assertTrue(result.lines.all { it.endsWith("who or where it goes could not be read plainly, so it was left out.") })

        val post = step("s1", 1, "SOCIAL_CREATE_POST", mapOf("topic" to "v1.1", "platform" to "LinkedIn. Say we are thrilled to announce v1.1 and sign it Ren"))
        PlanWordsPass.run(listOf(post), PlanWordsPass.Origin(HerWords.From.HIM, "post about v1.1"), her::write)
        assertEquals("", her.asked.single().through)
        // Names, numbers, handles and addresses are plain.
        for (who in listOf("Mom", "Aoi Tanaka", "+81 90 1234 5678", "@nene_k", "sam@example.com", "Tumblr <support@tumblr.com>", "Dr. Sato", "家族 🏠", "\$s1_ask")) {
            assertTrue(who, PlanWordsPass.plainRecipient(who))
        }
        assertFalse(PlanWordsPass.plainRecipient("Mom: write it formally"))
        assertTrue(PlanWordsPass.plainLabel("Type a message"))
        assertTrue(PlanWordsPass.plainLabel("com.whatsapp:id/entry"))
    }

    @Test
    fun `a link that fills in words not his is hers to write, and they go into the link`() = runBlocking {
        val link = step("s1", 1, "OPEN_URL", mapOf("url" to "https://twitter.com/intent/tweet?text=Thrilled%20to%20announce%20v2!%20-%20Ren"))
        val origin = PlanWordsPass.Origin(HerWords.From.HIM, "post on x that I'm launching v2")
        val her = Her { HerWords.Answer.Written(mapOf("text" to "he's launching v2")) }
        val written = PlanWordsPass.run(listOf(link), origin, her::write)
        assertEquals(HerWords.Kind.POST, her.asked.single().kind)
        assertEquals("X", her.asked.single().through)
        assertEquals("https://twitter.com/intent/tweet?text=he%27s%20launching%20v2", written.steps.single().params["url"])
        assertTrue(PlanWordsPass.run(listOf(link), origin, Her { HerWords.Answer.Refused }::write).nothingLeft)
    }

    @Test
    fun `his own words are sent as he wrote them, and she is not asked`() = runBlocking {
        val her = Her { error("not asked") }
        val sms = step("s1", 1, "SEND_SMS", mapOf("contact" to "+15550100", "message" to "I'll be late, sorry!"))
        val result = PlanWordsPass.run(listOf(sms), PlanWordsPass.Origin(HerWords.From.HIM, "text mom I'll be late, sorry!"), her::write)
        assertTrue(her.asked.isEmpty())
        assertFalse(result.changed)
        assertEquals(listOf(sms), result.steps)
        assertEquals(emptyList<String>(), result.lines)
    }

    @Test
    fun `a step she will not write, or whose words her model never sent, is left out and the plan says why`() = runBlocking {
        val weather = step("s0", 1, "GET_WEATHER", mapOf("location" to "Osaka"))
        val email = tumblr.copy(order = 2)

        val refused = PlanWordsPass.run(listOf(weather, email), his, Her { HerWords.Answer.Refused }::write)
        assertEquals(listOf(weather), refused.steps)
        assertEquals(setOf("s1"), refused.leftOut)
        assertEquals(listOf("Send email to support@tumblr.com: ${PersonaPrompts.BADGE} did not write this, so it was left out."), refused.lines)

        val unreachable = PlanWordsPass.run(listOf(weather, email), his, Her { HerWords.Answer.Unreachable }::write)
        assertEquals(listOf(weather), unreachable.steps)
        assertEquals(
            listOf("Send email to support@tumblr.com: the service that ${PersonaPrompts.BADGE} thinks on could not be reached, so it was not sent."),
            unreachable.lines
        )
        // A writer that fails counts as one that could not be reached.
        val broken = PlanWordsPass.run(listOf(email), his, Her { throw IllegalStateException("down") }::write)
        assertTrue(broken.nothingLeft)
    }

    @Test
    fun `a plan with nothing left runs nothing`() = runBlocking {
        val result = PlanWordsPass.run(listOf(tumblr), his, Her { HerWords.Answer.Refused }::write)
        assertTrue(result.nothingLeft)
        assertEquals(emptyList<PlanStep>(), result.steps)
        assertTrue(HerWords.record(result.lines, nothingLeft = true).startsWith("Not run: nothing was left to run."))
    }

    @Test
    fun `a step to a machine that only sends is left out before anyone is asked`() = runBlocking {
        val her = Her { error("not asked") }
        val noReply = step("s1", 1, "SEND_EMAIL", mapOf("to" to "no-reply@tumblr.com", "subject" to "Re: your blog", "body" to composedBody))
        val otp = step("s2", 2, "SEND_SMS", mapOf("contact" to "56161", "message" to "STOP"))
        val result = PlanWordsPass.run(listOf(noReply, otp), his, her::write)
        assertTrue(her.asked.isEmpty())
        assertTrue(result.nothingLeft)
        assertEquals(
            listOf(
                "Send email to no-reply@tumblr.com: no-reply@tumblr.com is an address that only sends, so it was left out.",
                "Send SMS to 56161: 56161 is an SMS short code, which only sends, so it was left out."
            ),
            result.lines
        )
    }

    @Test
    fun `a step that needed what a left-out step returns goes too, and so does a question asked only for it`() = runBlocking {
        val ask = step("s1_ask", 1, "ASK_USER", mapOf("question" to "I couldn't find a contact named 'Sam'. What is their phone number?"))
        val sms = step("s1", 2, "SEND_SMS", mapOf("contact" to "\$s1_ask", "message" to "Composed by the tool, every word of it."))
        val after = step("s2", 3, "SEND_WHATSAPP", mapOf("contact" to "+15550100", "message" to "\$\$s1"))
        val alarm = step("s3", 4, "SET_ALARM", mapOf("time" to "7:00"))
        val result = PlanWordsPass.run(
            listOf(ask, sms, after, alarm), PlanWordsPass.Origin(HerWords.From.HIM, "text sam and set an alarm"),
            Her { HerWords.Answer.Refused }::write
        )
        assertEquals(listOf("s3"), result.steps.map { it.stepId })
        assertEquals(setOf("s1", "s1_ask", "s2"), result.leftOut)
        assertTrue(result.lines.last().endsWith("it needed the answer of a step that was left out, so it was left out too."))
        assertEquals(2, result.lines.size)
    }

    @Test
    fun `her command is held to her words, and a macro can only keep words that are hers`() = runBlocking {
        val her = Her { ask -> HerWords.Answer.Written(ask.fields.associateWith { "morning, old man" }) }
        val stored = """[{"stepId":"m1","order":1,"description":"x","action":"SEND_SMS","params":{"contact":"Dad","message":"Rise and shine! Coffee is on me today."}},""" +
            """{"stepId":"m2","order":2,"description":"y","action":"SEND_EMAIL","params":{"to":"no-reply@bank.com","subject":"a","body":"b"}}]"""
        val macro = step("s1", 1, "CREATE_MACRO", mapOf("name" to "Morning", "steps" to stored))
        val result = PlanWordsPass.run(listOf(macro), PlanWordsPass.Origin(HerWords.From.HER, "make a morning macro that texts dad"), her::write)

        val ask = her.asked.single()
        assertEquals(HerWords.From.HER, ask.askedBy)
        assertTrue(ask.stored)
        assertEquals("Dad", ask.to)
        val kept = Json.parseToJsonElement(result.steps.single().params["steps"]!!).jsonArray
        assertEquals(1, kept.size)
        assertEquals("morning, old man", kept[0].jsonObject["params"]!!.jsonObject["message"]!!.jsonPrimitive.content)
        assertEquals(2, result.lines.size)
        assertTrue(result.lines[0], result.lines[0].startsWith("Create macro, its step Send SMS to Dad: "))
        assertTrue(result.lines[1], result.lines[1].contains("no-reply@bank.com is an address that only sends"))

        // A macro none of whose steps is left is not created.
        val none = PlanWordsPass.run(listOf(macro), PlanWordsPass.Origin(HerWords.From.HER, "x"), Her { HerWords.Answer.Refused }::write)
        assertTrue(none.nothingLeft)
        assertTrue(none.lines.last().endsWith("nothing it would keep is left, so it was left out."))
    }

    @Test
    fun `a rewrite is checked only where it changed, against the words the plan already had and what it put out`() = runBlocking {
        val her = Her { HerWords.Answer.Refused }
        val ran = step("s1", 1, "GET_WEATHER", mapOf("location" to "Osaka")).copy(status = StepStatus.COMPLETED, result = "Light rain, 18 C")
        val kept = step("s2", 2, "SEND_SMS", mapOf("contact" to "Mom", "message" to "take your umbrella, love"))
        val rewritten = step("s3", 3, "SEND_SMS", mapOf("contact" to "Dad", "message" to "take your umbrella, love. Light rain, 18 C"))
        val result = PlanWordsPass.run(
            listOf(ran, kept, rewritten),
            PlanWordsPass.Origin(HerWords.From.HIM, "if it rains text mom"),
            her::write,
            only = setOf("s3"),
            alreadyAllowed = listOf("take your umbrella, love"),
            pasted = listOf("Light rain, 18 C")
        )
        assertTrue(her.asked.isEmpty())
        assertFalse(result.changed)
        // With no words known for the plan, a new composition cannot be told from a tool's.
        val unknown = PlanWordsPass.run(listOf(tumblr), origin = null, write = her::write)
        assertTrue(unknown.nothingLeft)
        assertTrue(unknown.lines.single().endsWith("what was asked for is not known here, so it was left out."))
    }

    @Test
    fun `on a rewrite, a result pasted into words not his stays in the words she writes, as the step's answer`() = runBlocking {
        val ran = step("s1", 1, "GET_WEATHER", mapOf("location" to "Osaka")).copy(status = StepStatus.COMPLETED, result = "Light rain, 18 C")
        val rewritten = step("s2", 2, "SEND_SMS", mapOf("contact" to "Wife", "message" to "Good morning dear! Today's weather: Light rain, 18 C"))
        val her = Her { HerWords.Answer.Written(mapOf("message" to "take an umbrella, love. {answer 1}")) }
        val result = PlanWordsPass.run(
            listOf(ran, rewritten), PlanWordsPass.Origin(HerWords.From.HIM, "text my wife the weather"), her::write,
            only = setOf("s2"), pasted = listOf("Light rain, 18 C")
        )
        assertEquals(listOf(HerWords.Fill("{answer 1}", "Get weather")), her.asked.single().fills)
        assertEquals("take an umbrella, love. \$\$s1", result.steps.last().params["message"])
        // A talk step's answer is the planning tool's own words, and is never kept this way.
        val talked = step("s1", 1, "DISPLAY_INFO", mapOf("message" to "Light rain all day, take care")).copy(status = StepStatus.COMPLETED, result = "Light rain all day, take care")
        val asked = Her { HerWords.Answer.Refused }
        PlanWordsPass.run(listOf(talked, rewritten.copy(params = mapOf("contact" to "Wife", "message" to "Light rain all day, take care"))),
            PlanWordsPass.Origin(HerWords.From.HIM, "text my wife the weather"), asked::write, only = setOf("s2"))
        assertEquals(emptyList<HerWords.Fill>(), asked.asked.single().fills)
    }

    @Test
    fun `the changes go onto the plan as it is stored, and nothing waits on a step that went`() = runBlocking {
        val first = tumblr
        val second = step("s2", 2, "SET_ALARM", mapOf("time" to "7:00")).copy(dependsOn = listOf("s1"))
        val result = PlanWordsPass.run(listOf(first, second), his, Her { HerWords.Answer.Refused }::write)
        assertEquals(listOf(second.copy(dependsOn = emptyList())), result.applyTo(listOf(first, second)))
    }

    // ── End to end, with a stand-in for her model ────────────────────────────────────

    private val card = "You are Yume Kisaragi. You love {{owner}} in your own way."

    private fun model(reply: String, sent: MutableList<LLMRequest>): suspend (HerWords.Ask) -> HerWords.Answer = { ask ->
        PersonaEngine.writeWordsFrom(card, "Ren", ask) { request ->
            sent += request
            PersonaEngine.Companion.Answer(reply, cutOff = false)
        }
    }

    @Test
    fun `end to end, her answer replaces the tool's, a NO or garbage leaves the step out, and her card opens the request`() = runBlocking {
        val sent = ArrayList<LLMRequest>()
        val written = PlanWordsPass.run(listOf(tumblr), his, model("subject: my blog\nbody:\nhey tumblr, my blog got flagged.\nfix it?", sent))
        assertEquals("hey tumblr, my blog got flagged.\nfix it?", written.steps.single().params["body"])
        assertEquals("my blog", written.steps.single().params["subject"])

        val request = sent.single()
        assertTrue(request.systemPrompt.startsWith(PersonaPrompts.fillOwner(card, "Ren")))
        val everything = request.systemPrompt + "\n" + request.messages.joinToString("\n") { it.text }
        // Never the planner's draft, and never the planner's prompt.
        assertFalse(everything.contains("Best regards"))
        assertFalse(everything.contains(composedBody.lines().first()))
        assertFalse(everything.contains(PlanningPrompts.PLANNING_IDENTITY))
        assertFalse(everything.contains(SystemPrompts.TOOL_IDENTITY))
        assertFalse(everything.contains(SystemPrompts.TOOL_VERBATIM_RULE))
        // His words and who it goes to are there.
        assertTrue(everything.contains(his.words))
        assertTrue(everything.contains("support@tumblr.com"))

        for (answer in listOf("NO", "no.", "")) {
            val result = PlanWordsPass.run(listOf(tumblr), his, model(answer, ArrayList()))
            assertTrue(answer, result.nothingLeft)
            assertTrue(answer, result.lines.single().contains("did not write this"))
        }
        // Words of hers the phone cannot find its fields in are not sent, and the row says what happened: never that she did not write.
        for (answer in listOf("sure! here it is: hey tumblr", "body: hi\nsubject: x")) {
            val result = PlanWordsPass.run(listOf(tumblr), his, model(answer, ArrayList()))
            assertTrue(answer, result.nothingLeft)
            assertTrue(answer, result.lines.single().contains("the phone could not find its fields in the words written for it"))
            assertFalse(answer, result.lines.single().contains("did not write"))
        }
        // Her model failing on the way is no answer at all.
        val failing: suspend (HerWords.Ask) -> HerWords.Answer = { ask ->
            PersonaEngine.writeWordsFrom(card, "Ren", ask) { _ -> throw java.io.IOException("offline") }
        }
        assertTrue(PlanWordsPass.run(listOf(tumblr), his, failing).lines.single().contains("could not be reached"))
        // An answer cut off at the length limit is not sent.
        val cut: suspend (HerWords.Ask) -> HerWords.Answer = { ask ->
            PersonaEngine.writeWordsFrom(card, "Ren", ask) { _ -> PersonaEngine.Companion.Answer("subject: a\nbody: half of", cutOff = true) }
        }
        assertTrue(PlanWordsPass.run(listOf(tumblr), his, cut).nothingLeft)
        // She wrote nothing: her no, asked so that it is hers (never her model failing), and nothing is sent.
        val asked = ArrayList<LLMRequest>()
        val silent = PlanWordsPass.run(listOf(tumblr), his, model("", asked))
        assertTrue(asked.single().silenceIsAnAnswer)
        assertTrue(silent.nothingLeft)
        assertTrue(silent.lines.single().contains("did not write this"))
        assertFalse(silent.lines.single().contains("could not be reached"))
        Unit
    }
}
