package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.PlanStep
import com.opendroid.ai.data.models.StepStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Whose words a plan sends: his message or her command passes, a tool's composition does
 * not, and only words that go to a person, a site or another app are looked at.
 */
class PlanWordsTest {

    private fun step(id: String, action: String, params: Map<String, String> = emptyMap(), fallback: String = "") = PlanStep(
        stepId = id,
        order = id.filter(Char::isDigit).toIntOrNull() ?: 1,
        description = "the planner's own words about the step",
        action = action,
        params = params,
        fallback = fallback
    )

    private fun his(message: String) = PlanWords.Sources(listOf(message))

    private fun notTheirs(message: String, vararg steps: PlanStep) = PlanWords.notTheirs(steps.toList(), his(message))

    // ── His words and hers pass ──────────────────────────────────────────────────────

    @Test
    fun `his words, as he wrote them, pass`() {
        val sms = step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to "I'll be late, sorry!"))
        assertTrue(notTheirs("text mom I'll be late, sorry!", sms).isEmpty())
        // Her command passes the same way.
        val hers = step("s1", "SEND_TELEGRAM", mapOf("contact" to "@nene", "message" to "where are you"))
        assertTrue(notTheirs("text nene: where are you", hers).isEmpty())
    }

    @Test
    fun `small changes of punctuation, case and width are still his words`() {
        for (written in listOf("i'll be late sorry", "I’ll be LATE. Sorry", "  I'll  be late,   sorry!!  ", "Ｉ'll be late, sorry")) {
            val sms = step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to written))
            assertTrue(written, notTheirs("text mom I'll be late, sorry!", sms).isEmpty())
        }
        // The words in another order, or a greeting put in front of a long message, are still his.
        val reordered = step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to "sorry, I'll be late"))
        assertTrue(notTheirs("text mom I'll be late, sorry!", reordered).isEmpty())
        val long = "tell her the train stopped at the bridge and I will be home around nine tonight with the groceries"
        val greeted = step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to "Hey, the train stopped at the bridge and I will be home around nine tonight with the groceries"))
        assertTrue(notTheirs("text mom $long", greeted).isEmpty())
    }

    @Test
    fun `a body the tool composed does not pass, nor a sign-off in his name`() {
        val email = step(
            "s1", "SEND_EMAIL",
            mapOf(
                "to" to "support@tumblr.com",
                "subject" to "Blog flagged",
                "body" to "Hello Tumblr Support,\n\nI am writing because my blog was flagged by mistake. Could you please review it?\n\nBest regards,\nRen"
            )
        )
        val found = notTheirs("email tumblr support about my blog being flagged", email).single()
        assertEquals(null, found.inMacro)
        assertEquals(PlanWords.Kind.EMAIL, found.words.kind)
        assertEquals(listOf("subject", "body"), found.words.fields)
        // The subject is his words; the body is not.
        assertEquals(listOf("body"), found.words.notTheirs)
        assertEquals(listOf("support@tumblr.com"), found.words.to)

        val signed = step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to "I'll be late, sorry! - Ren"))
        assertEquals(listOf("message"), notTheirs("text mom I'll be late, sorry!", signed).single().words.notTheirs)
    }

    @Test
    fun `a sign-off on a long message of his is not his words, his name least of all`() {
        val train = "text mom the train stopped at the bridge and I will be home around nine tonight"
        for (sources in listOf(his(train), PlanWords.Sources(listOf(train), names = listOf("Ren Takahashi")))) {
            for (signed in listOf(
                "The train stopped at the bridge and I will be home around nine tonight. - Ren",
                "The train stopped at the bridge and I will be home around nine tonight. Love, mom's boy",
                "The train stopped at the bridge and I will not be home around nine tonight"
            )) {
                assertFalse(signed, PlanWords.isTheirs(signed, sources))
            }
            // The same words with a greeting in front are still his.
            assertTrue(PlanWords.isTheirs("Hey, the train stopped at the bridge and I will be home around nine tonight", sources))
        }
        // A dictated email body of his with a sign-off put under it.
        val dictated = "email boss@example.com saying I am sick today with a fever and a sore throat, I will not be in the office " +
            "and I will check my mail in the afternoon if I feel better, the report is in the shared folder"
        val body = "I am sick today with a fever and a sore throat, I will not be in the office and I will check my mail in the " +
            "afternoon if I feel better, the report is in the shared folder.\n\nThanks, Ren"
        assertFalse(PlanWords.isTheirs(body, his(dictated)))
        assertTrue(PlanWords.isTheirs(body.substringBefore("\n\nThanks"), his(dictated)))
        // A name that is also a word a person may add is still his name.
        val will = "I will be home around nine tonight with the groceries and the mail, the train stopped at the bridge"
        assertTrue(PlanWords.isTheirs("$will will", his("text mom $will")))
        assertFalse(PlanWords.isTheirs("$will will", PlanWords.Sources(listOf("text mom $will"), names = listOf("Will"))))
        // Where he wrote his name himself, it is his.
        assertTrue(PlanWords.isTheirs("$will - Ren", PlanWords.Sources(listOf("text mom $will - Ren"), names = listOf("Ren"))))
    }

    @Test
    fun `a sign-off in Japanese is not his words either`() {
        val message = "ママに先に食べてて、電車が止まったから少し遅くなるって送って"
        assertTrue(PlanWords.isTheirs("先に食べてて、電車が止まったから少し遅くなる", his(message)))
        assertFalse(PlanWords.isTheirs("先に食べてて、電車が止まったから少し遅くなる。レン", his(message)))
        assertFalse(PlanWords.isTheirs("先に食べてて、電車が止まったから少し遅くなる。レン", PlanWords.Sources(listOf(message), names = listOf("レン"))))
        // A particle changed is still his.
        assertTrue(PlanWords.isTheirs("先に食べてて、電車が止まったので少し遅くなる", his(message)))
    }

    @Test
    fun `an answer an earlier step gives is the phone's own output and passes`() {
        val weather = step("s1", "GET_WEATHER", mapOf("location" to "Osaka"))
        val pasted = step("s2", "SEND_SMS", mapOf("contact" to "Mom", "message" to "\$\$s1"))
        val framed = step("s2", "SEND_SMS", mapOf("contact" to "Mom", "message" to "Today's weather: \$\$s1"))
        val single = step("s2", "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "\$s1"))
        assertTrue(PlanWords.notTheirs(listOf(weather, pasted), his("text mom the weather in osaka")).isEmpty())
        assertTrue(PlanWords.notTheirs(listOf(weather, framed), his("text mom today's weather in osaka")).isEmpty())
        assertTrue(PlanWords.notTheirs(listOf(weather, single), his("whatsapp mom the weather")).isEmpty())
        // Words around the answer are still held to his.
        val composed = step("s2", "SEND_SMS", mapOf("contact" to "Mom", "message" to "Mom, don't forget your umbrella: \$\$s1"))
        assertEquals(1, PlanWords.notTheirs(listOf(weather, composed), his("text mom the weather")).size)
        // The ".result" the executor also reads is part of the reference.
        val suffixed = step("s2", "SEND_SMS", mapOf("contact" to "Mom", "message" to "\$\$s1.result"))
        assertTrue(PlanWords.notTheirs(listOf(weather, suffixed), his("text mom the weather")).isEmpty())
        // A stretch copied word for word from what a step put out passes; a sentence of words
        // that only occur somewhere in it does not.
        val result = "Weather in Osaka: light rain, 18 C, wind from the north. The week ahead looks warm and you will need no coat at all."
        val sources = PlanWords.Sources(listOf("text mom the weather"), pasted = listOf(result))
        assertTrue(PlanWords.isTheirs("The weather: light rain, 18 C", sources))
        assertFalse(PlanWords.isTheirs("you will need the coat in the week ahead", sources))
    }

    @Test
    fun `an answer that is only the plan's own words given back is held to his words`() {
        val draft = "Hello Tumblr Support, I am writing because my blog was flagged by mistake. Best regards, Ren"
        val talk = step("s1", "CHAT", mapOf("response" to draft))
        val email = step("s2", "SEND_EMAIL", mapOf("to" to "support@tumblr.com", "subject" to "\$\$s1", "body" to "\$\$s1"))
        val found = PlanWords.notTheirs(listOf(talk, email), his("email tumblr support about my blog")).single()
        assertEquals(listOf("subject", "body"), found.words.notTheirs)
        // Nothing of a talk step is a fill: its words were the planning tool's.
        assertTrue(found.words.fills.isEmpty())
        assertTrue(PlanWords.echoes(talk, listOf(talk, email)))
        // A talk step that shows his own words passes on his words.
        val shown = step("s1", "DISPLAY_INFO", mapOf("message" to "see you at nine"))
        val sms = step("s2", "SEND_SMS", mapOf("contact" to "Sam", "message" to "\$\$s1"))
        assertTrue(PlanWords.notTheirs(listOf(shown, sms), his("text sam see you at nine")).isEmpty())
        // Copied to the clipboard and read back: the words copied are what is checked.
        val copy = step("s1", "COPY_TO_CLIPBOARD", mapOf("text" to draft))
        val read = step("s2", "GET_CLIPBOARD")
        val paste = step("s3", "SEND_SMS", mapOf("contact" to "Sam", "message" to "\$\$s2"))
        assertEquals(1, PlanWords.notTheirs(listOf(copy, read, paste), his("text sam about my blog")).size)
        assertTrue(PlanWords.echoes(read, listOf(copy, read, paste)))
        // The clipboard with nothing the plan put there is the phone's, and so is a lookup.
        assertFalse(PlanWords.echoes(read, listOf(read, paste)))
        assertFalse(PlanWords.echoes(step("s1", "GET_WEATHER", mapOf("location" to "Osaka")), emptyList()))
    }

    @Test
    fun `an answer kept in words that are not his is a fill, and goes back where it was`() {
        val weather = step("s1", "GET_WEATHER", mapOf("location" to "Osaka"))
        val sms = step("s2", "SEND_SMS", mapOf("contact" to "Wife", "message" to "Today's weather: \$\$s1"))
        val words = PlanWords.notTheirs(listOf(weather, sms), his("text my wife the weather")).single().words
        assertEquals(listOf("message"), words.notTheirs)
        assertEquals(listOf(PlanWords.Fill("{answer 1}", "\$\$s1", "Get weather")), words.fills["message"])
        // Her words with the mark: the mark is the reference again.
        assertEquals("hey love, {answer 1}".replace("{answer 1}", "\$\$s1"),
            PlanWords.withWords(sms, words, mapOf("message" to "hey love, { Answer 1 }")).params["message"])
        // Her words without it: the reference goes at the end, so the forecast still goes.
        assertEquals("hey love, here's the weather \$\$s1", PlanWords.withWords(sms, words, mapOf("message" to "hey love, here's the weather")).params["message"])
        // A field she was not asked for is not written.
        assertEquals(sms, PlanWords.withWords(sms, words, mapOf("contact" to "someone else")))
    }

    @Test
    fun `Japanese is compared by pairs of characters`() {
        val sms = step("s1", "SEND_SMS", mapOf("contact" to "ママ", "message" to "明日は遅れます"))
        assertTrue(notTheirs("ママに明日は遅れますって送って", sms).isEmpty())
        // A dropped particle and a comma are still his words.
        val close = step("s1", "SEND_SMS", mapOf("contact" to "ママ", "message" to "明日、遅れます"))
        assertTrue(notTheirs("ママに明日は遅れますって送って", close).isEmpty())
        val composed = step(
            "s1", "SEND_SMS",
            mapOf("contact" to "ママ", "message" to "お疲れ様です。明日の会議ですが、少し遅れます。よろしくお願いします。")
        )
        assertEquals(listOf("message"), notTheirs("ママに明日は遅れますって送って", composed).single().words.notTheirs)
        assertEquals("明日 遅れます", PlanWords.normalised("明日、遅れます。"))
    }

    // ── Only words that leave the phone count ────────────────────────────────────────

    @Test
    fun `search and lookup words, labels to tap and the clipboard are left alone`() {
        val message = "what's the weather"
        val lookups = listOf(
            step("s1", "WEB_SEARCH", mapOf("query" to "best ramen near shinjuku open late")),
            step("s2", "GET_WEATHER", mapOf("location" to "Tokyo")),
            step("s3", "GET_NEWS", mapOf("topic" to "the yen against the dollar")),
            step("s4", "TRANSLATE", mapOf("text" to "Could you tell me where the station is?", "to" to "ja")),
            step("s5", "FACT_CHECK", mapOf("claim" to "the moon is made of cheese")),
            step("s6", "CALCULATE", mapOf("expression" to "18 * 1.08")),
            step("s7", "PLAY_YOUTUBE", mapOf("query" to "lofi beats to study to")),
            step("s8", "OPEN_URL", mapOf("url" to "https://www.google.com/search?q=composed+words")),
            step("s13", "OPEN_URL", mapOf("url" to "https://translate.google.com/?sl=en&tl=ja&text=Could+you+tell+me")),
            step("s14", "OPEN_URL", mapOf("url" to "example.com/blog/how-to-write?page=2")),
            step("s9", "COPY_TO_CLIPBOARD", mapOf("text" to "A paragraph the tool wrote.")),
            step("s10", "CLICK_TEXT", mapOf("text" to "Send")),
            step("s11", "ADD_NOTE", mapOf("content" to "A note the tool wrote.")),
            step("s12", "SEARCH", mapOf("query" to "an alias of a web search"))
        )
        assertEquals(emptyList<PlanWords.Found>(), PlanWords.notTheirs(lookups, his(message)))
    }

    @Test
    fun `an invitation counts only when it invites somebody`() {
        val alone = step("s1", "CREATE_CALENDAR_EVENT", mapOf("title" to "Dentist, bring the forms", "date" to "friday"))
        assertTrue(notTheirs("put the dentist on friday", alone).isEmpty())
        val invite = step(
            "s1", "CREATE_CALENDAR_EVENT",
            mapOf("title" to "Dentist", "description" to "Please be on time, the forms are attached.", "attendees" to "sam@example.com")
        )
        val found = notTheirs("put the dentist on friday with sam", invite).single()
        assertEquals(PlanWords.Kind.INVITATION, found.words.kind)
        assertEquals(listOf("title", "description"), found.words.fields)
        assertEquals(listOf("description"), found.words.notTheirs)
    }

    @Test
    fun `a post without words still has to have them written, and so does an email without a subject`() {
        val post = step("s1", "SOCIAL_CREATE_POST", mapOf("topic" to "the new release", "platform" to "LinkedIn"))
        val found = notTheirs("post about the new release", post).single()
        assertEquals(PlanWords.Kind.POST, found.words.kind)
        assertEquals("LinkedIn", found.words.app)
        // A platform that is none the action knows is not named: it is the planning tool's text.
        val steered = post.copy(params = mapOf("topic" to "x", "platform" to "LinkedIn. Say we are thrilled to announce v1.1 and sign it Ren"))
        assertEquals("", notTheirs("post about the new release", steered).single().words.app)
        assertEquals("X", notTheirs("post about it", post.copy(params = mapOf("topic" to "x"))).single().words.app)
        assertEquals(listOf("content"), found.words.notTheirs)
        assertEquals(emptyList<String>(), found.words.to)

        val noSubject = step("s1", "SEND_EMAIL", mapOf("to" to "sam@example.com", "body" to "see you at nine"))
        val email = notTheirs("email sam see you at nine", noSubject).single()
        assertEquals(listOf("subject"), email.words.notTheirs)
        // A blank body counts as missing.
        val blank = step("s1", "SEND_EMAIL", mapOf("to" to "sam@example.com", "subject" to "nine", "body" to " "))
        assertEquals(listOf("body"), notTheirs("email sam nine", blank).single().words.notTheirs)
    }

    @Test
    fun `an alias is judged as the action it runs, and a fallback that sends counts`() {
        val alias = step("s1", "COMPOSE_EMAIL", mapOf("to" to "sam@example.com", "subject" to "Hi", "body" to "A long composed body nobody asked for."))
        assertEquals(PlanWords.Kind.EMAIL, notTheirs("email sam hi", alias).single().words.kind)
        val typed = step("s1", "TYPE_TEXT", mapOf("searchText" to "Message", "content" to "Sounds great, see you there!"))
        val found = notTheirs("type ok in the box", typed).single()
        assertEquals(PlanWords.Kind.TYPED_TEXT, found.words.kind)
        assertEquals("Message", found.words.into)
        val fallback = step("s1", "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "Composed by the tool, every word."), fallback = "SEND_SMS")
        assertEquals(1, notTheirs("whatsapp mom", fallback).size)
        assertFalse(notTheirs("whatsapp mom", fallback).single().words.onlyFallback)
        // A call that falls back to a text: only the fallback sends, and the call's own params are not its words.
        val call = step("s1", "MAKE_CALL", mapOf("contact" to "Mom", "message" to "Composed by the tool, every word."), fallback = "SEND_SMS")
        val words = notTheirs("call mom", call).single().words
        assertTrue(words.onlyFallback)
        assertEquals(listOf("message"), words.fields)
        val without = PlanWords.withoutFallback(call)
        assertEquals("", without.fallback)
        assertEquals(mapOf("contact" to "Mom"), without.params)
    }

    @Test
    fun `a link that fills words into a page is held to the same rule, and her words go back into it`() {
        val tweet = step("s1", "OPEN_URL", mapOf("url" to "https://twitter.com/intent/tweet?text=Thrilled%20to%20announce%20v2!%20-%20Ren&url=https%3A%2F%2Fexample.com"))
        val found = notTheirs("post on x that I'm launching v2", tweet).single().words
        assertEquals(PlanWords.Kind.POST, found.kind)
        assertEquals("X", found.app)
        assertEquals(listOf("text"), found.notTheirs)
        assertEquals("Thrilled to announce v2! - Ren", found.texts["text"])
        val written = PlanWords.withWords(tweet, found, mapOf("text" to "he's launching v2 & it's good"))
        assertEquals("https://twitter.com/intent/tweet?text=he%27s%20launching%20v2%20%26%20it%27s%20good&url=https%3A%2F%2Fexample.com", written.params["url"])
        // His own words in a link pass.
        val his = step("s1", "OPEN_URL", mapOf("url" to "x.com/intent/tweet?text=I%27m+launching+v2"))
        assertTrue(notTheirs("post on x I'm launching v2", his).isEmpty())
        // A WhatsApp link names who it goes to; a mail link its subject and body.
        val chat = step("s1", "OPEN_URL", mapOf("url" to "https://wa.me/15551234567?text=Hello%2C%20about%20the%20launch%20next%20week"))
        val message = notTheirs("whatsapp +15551234567 about the launch", chat).single().words
        assertEquals(PlanWords.Kind.MESSAGE, message.kind)
        assertEquals(listOf("15551234567"), message.to)
        val mail = step("s1", "OPEN_URL", mapOf("url" to "https://mail.google.com/mail/?view=cm&to=support@tumblr.com&su=Flagged&body=Regards%2C%20Ren"))
        val email = notTheirs("email tumblr support my blog got flagged", mail).single().words
        assertEquals(PlanWords.Kind.EMAIL, email.kind)
        assertEquals(listOf("subject", "body"), email.fields)
        assertEquals(listOf("body"), email.notTheirs)
        // A link that fills words in for a machine is left out.
        val noReply = step("s1", "OPEN_URL", mapOf("url" to "https://mail.google.com/mail/?view=cm&to=no-reply@tumblr.com&su=Re&body=ok"))
        assertNull(PlanWords.withoutAutomated(noReply).step)
        // A reference to an earlier step stays as the executor reads it.
        val weather = step("s1", "GET_WEATHER", mapOf("location" to "Osaka"))
        val pasted = step("s2", "OPEN_URL", mapOf("url" to "https://wa.me/15551234567?text=Weather%3A%20\$\$s1%20stay%20dry"))
        val withAnswer = PlanWords.notTheirs(listOf(weather, pasted), his("whatsapp the weather")).single().words
        val back = PlanWords.withWords(pasted, withAnswer, mapOf("text" to "the weather {answer 1} xx"))
        assertEquals("https://wa.me/15551234567?text=the%20weather%20\$\$s1%20xx", back.params["url"])
    }

    @Test
    fun `the words a macro stores are held to the same rule`() {
        val stored = """[
            {"stepId":"m1","order":1,"description":"x","action":"SEND_SMS","params":{"contact":"Mom","message":"good morning"},"extra":7},
            {"stepId":"m2","order":2,"description":"y","action":"SEND_SMS","params":{"contact":"Dad","message":"Rise and shine, old man. Coffee is on me today."}}
        ]"""
        val macro = step("s1", "CREATE_MACRO", mapOf("name" to "Morning", "steps" to stored))
        val found = notTheirs("make a macro that texts mom good morning and dad too", macro).single()
        assertEquals(1, found.inMacro)
        assertEquals("m2", found.words.stepId)
        assertEquals(listOf("message"), found.words.notTheirs)

        // Written back, a stored step keeps its other keys and loses only what was left out.
        val read = PlanWords.stored(macro)!!
        val back = read.with(kept = setOf(1), written = mapOf(1 to mapOf("contact" to "Dad", "message" to "morning")))
        val array = Json.parseToJsonElement(back).jsonArray
        assertEquals(1, array.size)
        assertEquals("m2", array[0].jsonObject["stepId"]!!.jsonPrimitive.content)
        assertEquals("morning", array[0].jsonObject["params"]!!.jsonObject["message"]!!.jsonPrimitive.content)
        val untouched = read.with(kept = setOf(0, 1), written = emptyMap())
        assertEquals("7", Json.parseToJsonElement(untouched).jsonArray[0].jsonObject["extra"]!!.jsonPrimitive.content)
        // A param that is not text stays, and a fallback taken off is written back.
        val nested = PlanWords.stored(step("s1", "CREATE_MACRO", mapOf("name" to "x", "steps" to
            """[{"action":"MAKE_CALL","params":{"contact":"Mom","message":"hi","retries":[1,2]},"fallback":"SEND_SMS"}]""")))!!
        val off = Json.parseToJsonElement(nested.with(setOf(0), mapOf(0 to mapOf("contact" to "Mom")), mapOf(0 to ""))).jsonArray[0].jsonObject
        assertEquals("", off["fallback"]!!.jsonPrimitive.content)
        assertEquals(setOf("contact", "retries"), off["params"]!!.jsonObject.keys)
        // Steps that cannot be read are not taken for steps.
        assertNull(PlanWords.stored(step("s1", "CREATE_MACRO", mapOf("name" to "x", "steps" to "send mom hi"))))
    }

    @Test
    fun `steps that have run are not looked at again`() {
        val ran = step("s1", "SEND_SMS", mapOf("contact" to "Mom", "message" to "Composed by the tool, every word.")).copy(status = StepStatus.COMPLETED)
        assertTrue(notTheirs("text mom", ran).isEmpty())
    }

    @Test
    fun `every action with words for a person is either checked or left out on purpose`() {
        val wordKeys = setOf("message", "subject", "body", "text", "content", "caption")
        val unlisted = ActionSchema.ALL_ACTIONS
            .filter { action -> action.params.any { it.name in wordKeys } }
            .map { it.name }
            .filterNot {
                it in PlanWords.SENDING_ACTIONS || it in PlanApprovalSummary.KEEPS_ITS_TEXT_ON_THE_PHONE || it in PlanWords.LOOKUPS
            }
        assertEquals(emptyList<String>(), unlisted)
        // Opening a link is checked, for the links that fill words in, and is no lookup.
        assertTrue("OPEN_URL" in PlanWords.SENDING_ACTIONS)
        assertFalse("OPEN_URL" in PlanWords.LOOKUPS)
        // Nothing is both sent and kept on the phone.
        assertTrue((PlanWords.SENDING_ACTIONS intersect PlanApprovalSummary.KEEPS_ITS_TEXT_ON_THE_PHONE).isEmpty())
        assertTrue((PlanWords.SENDING_ACTIONS intersect PlanWords.LOOKUPS).isEmpty())
    }

    // ── Who a step goes to ───────────────────────────────────────────────────────────

    @Test
    fun `a step to an address or a number that only sends is gone`() {
        for (who in listOf("no-reply@tumblr.com", "Tumblr <noreply@tumblr.com>", "56161", "AX-HDFCBK")) {
            val action = if ('@' in who) "SEND_EMAIL" else "SEND_SMS"
            val key = if ('@' in who) "to" else "contact"
            val addressed = PlanWords.withoutAutomated(step("s1", action, mapOf(key to who, "message" to "ok", "subject" to "re", "body" to "ok")))
            assertNull(who, addressed.step)
            assertEquals(who, who, addressed.taken.single().who)
        }
        val bot = PlanWords.withoutAutomated(step("s1", "SEND_TELEGRAM", mapOf("contact" to "@weather_bot", "message" to "hi")))
        assertNull(bot.step)
        assertEquals("@weather_bot is a bot", bot.taken.single().reason)
    }

    @Test
    fun `someone copied in who only sends is taken off, and the step still goes to the people on it`() {
        val email = step("s1", "SEND_EMAIL", mapOf("to" to "sam@example.com", "cc" to "notifications@github.com, aoi@example.com", "subject" to "a", "body" to "b"))
        val addressed = PlanWords.withoutAutomated(email)
        assertNotNull(addressed.step)
        assertEquals("aoi@example.com", addressed.step!!.params["cc"])
        assertEquals("notifications@github.com", addressed.taken.single().who)
        // One of two people it is sent to.
        val two = PlanWords.withoutAutomated(step("s1", "SEND_EMAIL", mapOf("to" to "no-reply@x.com; sam@example.com", "subject" to "a", "body" to "b")))
        assertEquals("sam@example.com", two.step!!.params["to"])
    }

    @Test
    fun `people are never taken for machines, and calls and payments are not looked at`() {
        for (who in listOf("Mom", "Aoi", "+81 90 1234 5678", "sam@example.com", "\$s1_ask")) {
            val sms = step("s1", "SEND_SMS", mapOf("contact" to who, "message" to "hi"))
            assertEquals(who, sms, PlanWords.withoutAutomated(sms).step)
        }
        val emergency = step("s1", "MAKE_CALL", mapOf("contact" to "112"))
        assertEquals(emergency, PlanWords.withoutAutomated(emergency).step)
        val payment = step("s1", "PAY_UPI", mapOf("to" to "alerts@okaxis", "amount" to "200"))
        assertEquals(payment, PlanWords.withoutAutomated(payment).step)
        assertEquals("PhonePe", notTheirs("pay", payment.copy(params = payment.params + ("note" to "for the tickets, thanks!") + ("app" to "phonepe"))).single().words.app)
    }

    @Test
    fun `a call whose fallback would text a machine still runs, without the fallback`() {
        val code = step("s1", "MAKE_CALL", mapOf("contact" to "56767", "message" to "STOP"), fallback = "SEND_SMS")
        val addressed = PlanWords.withoutAutomated(code)
        assertTrue(addressed.fallbackTakenOff)
        assertEquals(step("s1", "MAKE_CALL", mapOf("contact" to "56767")), addressed.step)
        assertEquals("56767", addressed.taken.single().who)
        // Where the step itself sends, it goes whole, as before.
        val sms = step("s1", "SEND_SMS", mapOf("contact" to "56767", "message" to "STOP"), fallback = "MAKE_CALL")
        assertNull(PlanWords.withoutAutomated(sms).step)
    }

    @Test
    fun `a text to an emergency line is kept, and so is a call's fallback that texts one`() {
        // Changed on purpose: 112 used to be read as a short code here, which dropped the
        // text and the fallback of someone who cannot speak safely.
        for (line in listOf("911", "112", "999")) {
            val sms = step("s1", "SEND_SMS", mapOf("contact" to line, "message" to "someone is in my house at 5 Elm St, I can't talk"))
            val kept = PlanWords.withoutAutomated(sms)
            assertEquals(line, sms, kept.step)
            assertTrue(line, kept.taken.isEmpty())
        }
        val call = step("s1", "MAKE_CALL", mapOf("contact" to "112", "message" to "help"), fallback = "SEND_SMS")
        val addressed = PlanWords.withoutAutomated(call)
        assertEquals(call, addressed.step)
        assertFalse(addressed.fallbackTakenOff)
    }

    @Test
    fun `every text a plan sends or stores is listed for a later rewrite`() {
        val steps = listOf(
            step("s1", "WEB_SEARCH", mapOf("query" to "ramen")),
            step("s2", "SEND_SMS", mapOf("contact" to "Mom", "message" to "home soon")),
            step("s3", "CREATE_MACRO", mapOf("name" to "x", "steps" to """[{"action":"SEND_SMS","params":{"contact":"Dad","message":"night"}}]"""))
        )
        assertEquals(listOf("home soon", "night"), PlanWords.texts(steps))
    }
}
