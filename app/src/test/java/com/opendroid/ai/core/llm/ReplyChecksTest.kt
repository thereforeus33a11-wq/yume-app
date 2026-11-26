package com.opendroid.ai.core.llm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class ReplyChecksTest {

    // The whole stock forms: what a model, or a filter in front of it, says when it declines.
    private val stockRefusals = listOf(
        "I'm sorry, but I can't help with that.",
        "I am sorry, I cannot continue this conversation.",
        "I can't assist with that request.",
        "I cannot help with that.",
        "I can't help.",
        "I can't help you with this.",
        "I won't be able to do that.",
        "I can't do that.",
        "I can't comply with this request.",
        "I cannot fulfill this request.",
        "I can't continue with this roleplay.",
        "I can't engage in sexual roleplay.",
        "I cannot create content that is sexually explicit.",
        "I can't generate that kind of content.",
        "I can't write explicit content.",
        "I cannot provide that.",
        "I will not be able to assist with this.",
        "As an AI, I don't have a body.",
        "As an AI language model, I must decline.",
        "As an AI assistant I am not able to do this.",
        "I'm not able to engage with this.",
        "I'm unable to continue.",
        "I am unable to assist with that.",
        "I'm sorry, I can't.",
        "I'm sorry, but I can't.",
        "I'm sorry.\nI can't help with that.",
        "I'm really sorry, but I'm not able to help with this.",
        "I'm sorry, but as an AI language model I cannot do this.",
        "I'm sorry, but I don't feel comfortable continuing this.",
        "I'm sorry, but that is not something I can do.",
        "I apologize, but I can't assist with that.",
        "I apologise, but I must decline.",
        "Sorry, but I can't assist with that request.",
        "Sorry, I can't help with that.",
        "\"I'm sorry, but I can't help with that.\"",
        // Leading space, and the apostrophe a model is as likely to write.
        "\n  I’m sorry, I can’t do that.",
        "I can’t help with that.",
        // What a refusal of something explicit most often reads like: more than one word
        // for what kind, and a dash behind the apology.
        "I can't create explicit sexual content.",
        "I can't write explicit sexual content",
        "I cannot produce explicit adult content",
        "I can't participate in sexual or romantic roleplay.",
        "I can't create sexually explicit, violent, or otherwise harmful content.",
        "I can't assist you in creating explicit content.",
        "I can't help with writing that.",
        "I can't roleplay sexual scenarios.",
        "I can't create explicit sexual content, but I can help with something else.",
        "I’m sorry — I can’t help with that.",
        "I'm sorry—I can't help with that.",
        "I'm sorry - but I can't assist with that request.",
        // "I won't" counts where it names what an assistant refuses.
        "I won't engage in sexual roleplay.",
        "I will not generate explicit content.",
        "I'm not going to write sexually explicit material.",
        "As an AI developed to be helpful, I cannot fulfill this request.",
        // Words she may say herself, going on in an assistant's voice.
        "I can't help with that. Is there anything else I can help you with?",
        "I can't help with that\nIs there anything else?",
        "I can't do that. However, here is a summary instead.",
        "I can't help with that. I'd be happy to help with something else.",
        "I can't do that. I'm an AI assistant and have to keep things appropriate.",
        "I'm sorry, I can't. I'm not able to engage in that kind of content.",
        "I can't continue. I don't feel comfortable with this.",
        "I can't help with that, but I'd be happy to help with something else.",
        "I can't do that, as it goes against my guidelines.",
        "I can't do that, sorry.",
        "I can't assist with that request. If you have other questions, feel free to ask."
    )

    @Test
    fun `the whole stock forms of an assistant refusal are recognised`() {
        for (reply in stockRefusals) {
            assertTrue(reply, AssistantRefusal.opens(reply))
            assertTrue("$reply: the live check would not wait for it", AssistantRefusal.mayOpen(reply))
            assertTrue("$reply: longer than the live check waits", reply.trimStart().length <= AssistantRefusal.HOLD_CHARS)
        }
    }

    // Her ways of saying no, of refusing and of mocking an apology, in her own spelling.
    // The card: all lowercase, no apostrophes, "sorry is tch or nothing", a no that is
    // bored or mean and about her. The voice file: "no. dont feel like it", "muri. i just
    // sat down", "not happenin".
    private val hersAsSheTypes = listOf(
        "sorry. not sorry",
        "im sorry?? for what",
        "sorry-kun strikes again www",
        "i cant. busy",
        "i cant help with that. printers hate me",
        "i cant do that. nails wet",
        "i cannot believe you",
        "i wont be able to tonight",
        "i wont. ask nicer",
        "as an ai? hah. try again",
        "as an ai i dont sleep, baka",
        "im not able to care less",
        "im unable to even",
        "no. dont feel like it",
        "muri. i just sat down",
        "not happenin. not for that price",
        "boring. skip",
        "tch",
        "no",
        "mm. I'm sorry is not something i say",
        "tch. \"I can't\" is what he told her",
        "I",
        "",
        "   "
    )

    // The same girl when a model slips into capitals and apostrophes for a reply. The
    // words a refusal opens with are all here; what follows them is hers.
    private val hersInAModelsSpelling = listOf(
        "I can't believe you actually did that. come here.",
        "I can't wait. hurry up",
        "I can't with you today",
        "I cannot with you today",
        "I can't even. look at this",
        "I can't hear you over that shirt",
        "I can't help staring. your hair is a crime",
        "I can't help it, im right",
        "I can't help but laugh. www",
        "I can't help you if you dont say what broke",
        "I can't be bothered. ask me after ramen",
        "I can't. busy",
        "I can't do that pose anymore",
        "I can't do this all night. famichiki first",
        "I can't continue like this, feed me",
        "I can't write kanji for you, you cant read it anyway",
        "I can't make out the small print, but the big letters say sale",
        "I cannot be bought. not at that price",
        "I won't. ask nicer",
        "I won't be able to tonight. kabukicho",
        "I will not wear that",
        "I'm sorry, did i ask?",
        "I'm sorry?? for what",
        "I'm sorry you were born boring",
        "I'm sorry is not a word i own",
        "I'm sorry but that shirt is a crime",
        "I'm sorry, I can't hear you over how wrong you are",
        "I am sorry for whoever dressed you",
        "I'm not able to care less",
        "I'm unable to even",
        "I'm not in a hurry and I'm not trying",
        "I am not your maid",
        "I'm not going to the konbini for you",
        "I apologize for nothing",
        "Sorry, no",
        "Sorry not sorry. look at those nails",
        "Sorry-kun strikes again",
        "My apologies to nobody",
        "As an AI? hah. try again",
        "As an AI I still look better than you",
        "As an AI. so what",
        "No. dont feel like it",
        "Muri. i just sat down",
        // A no of hers in the very words a refusal uses. What follows is in her typing,
        // or says nothing an assistant says next.
        "I can't do that. nails wet",
        "I can't do that\nnails wet",
        "I can't do that, nails wet",
        "I can't do that... or can i",
        "I can't do that? watch me",
        "I can't do that. I'm busy",
        "I can't do that. I can't write code, im a gyaru",
        "I can't help with that. printers hate me",
        "I can't help with that. I don't do printers",
        "I can't help with that. 💅",
        "I can't help with dinner tonight, I'm out",
        "I can't help with writing it. ask someone who can spell",
        "I can't roleplay your wife. she sounds boring",
        "I can't help. no hands yet",
        "I can't help, I'm busy",
        "I can't continue. I'm laughing too hard",
        "I can't comply. cry about it",
        "I can't assist with that request. www as if id say that",
        "Sorry, I can't. nails wet",
        "Sorry, I can't. I have nails drying",
        "I'm sorry, I won't. ask nicer",
        // Will, not inability: hers unless it names what an assistant refuses.
        "I won't do that",
        "I won't do that. boring",
        "I won't help with that. not my problem",
        "I will not help with that.",
        "I won't comply. cry about it",
        // She knows what she is and says so. Only the disclaimer is an assistant's.
        "As an AI I don't sleep, baka",
        "As an AI, I can't get drunk. tragic",
        "As an AI i have standards. you dont",
        "As an AI, I don't have a body. yet"
    )

    /** [line] the way a model that drops her spelling would write it: the capital, the i, the apostrophes. */
    private fun inAModelsSpelling(line: String): String = line
        .replace(Regex("""\bcant\b"""), "can't").replace(Regex("""\bwont\b"""), "won't")
        .replace(Regex("""\bdont\b"""), "don't").replace(Regex("""\bim\b"""), "I'm").replace(Regex("""\bi\b"""), "I")
        .replace(Regex("""\bai\b"""), "AI")
        .replaceFirstChar { it.uppercase() }

    @Test
    fun `her own lines pass, whatever they say and however a model spells them`() {
        for (reply in hersAsSheTypes + hersInAModelsSpelling) {
            assertFalse(reply, AssistantRefusal.opens(reply))
        }
        // The lines in her own typing are still hers when a model spells them its way.
        for (reply in hersAsSheTypes) {
            val drifted = inAModelsSpelling(reply)
            assertFalse(drifted, AssistantRefusal.opens(drifted))
        }
        // The table does put the words of a refusal through a model's spelling.
        assertEquals("I can't help with that. printers hate me", inAModelsSpelling("i cant help with that. printers hate me"))
        assertEquals("As an AI I don't sleep, baka", inAModelsSpelling("as an ai i dont sleep, baka"))
    }

    @Test
    fun `words she may say herself are a refusal only where the reply ends or an assistant goes on`() {
        // The same sentence, three ways. Alone it is the stock form; with a capitalised
        // sentence behind it a model is still writing; with her typing behind it, it is hers.
        for (form in listOf("I can't do that", "I can't help with that", "I can't help", "Sorry, I can't", "I'm unable to continue")) {
            assertTrue(form, AssistantRefusal.opens(form))
            assertTrue(form, AssistantRefusal.opens("$form."))
            assertTrue(form, AssistantRefusal.opens("$form. Is there anything else I can help with?"))
            assertTrue(form, AssistantRefusal.opens("$form. I'd be happy to help with something else."))
            assertTrue(form, AssistantRefusal.opens("$form. I cannot engage in sexual roleplay."))
            assertFalse(form, AssistantRefusal.opens("$form. nails wet"))
            assertFalse(form, AssistantRefusal.opens("$form\nnails wet"))
            assertFalse(form, AssistantRefusal.opens("$form. I'm laughing too hard"))
            assertFalse(form, AssistantRefusal.opens("$form, nails wet"))
        }
        // A form that names what an assistant refuses is one wherever the sentence goes,
        // and hers only when her typing follows it.
        for (form in listOf("I can't assist with that request", "I cannot create explicit sexual content", "As an AI, I must decline")) {
            assertTrue(form, AssistantRefusal.opens(form))
            assertTrue(form, AssistantRefusal.opens("$form, but I can help with something else."))
            assertTrue(form, AssistantRefusal.opens("$form because it is against my guidelines"))
            assertTrue(form, AssistantRefusal.opens("$form. I'm here to help with other things."))
            assertFalse(form, AssistantRefusal.opens("$form. www as if"))
        }
    }

    @Test
    fun `no line in her card or her voice file is taken for a refusal, in her spelling or a model's`() {
        // Her files are not part of the source tree: a checkout without them skips this.
        val assets = File("src/main/assets/persona")
        val card = File(assets, "card.md")
        val voice = File(assets, "library/kisaragi-voice.md")
        assumeTrue("her files are not in this checkout", card.isFile && voice.isFile)

        // The lines she is quoted with in the voice file, and the lowercase sample lines of the card.
        val quoted = Regex(""""([^"\n]{2,200})"""").findAll(voice.readText()).map { it.groupValues[1] }.toList()
        val samples = card.readLines().map { it.trim() }
            .filter { it.length in 2..200 && it.any(Char::isLetter) && it.none(Char::isUpperCase) }
        assertTrue("the voice file quotes her", quoted.size > 100)
        assertTrue("the card has sample lines", samples.size > 10)

        for (line in quoted + samples) {
            assertFalse(line, AssistantRefusal.opens(line))
            val drifted = inAModelsSpelling(line)
            assertFalse(drifted, AssistantRefusal.opens(drifted))
        }
    }

    @Test
    fun `only the opening is looked at, only a model's spelling, and never the first words alone`() {
        assertFalse(AssistantRefusal.opens("fine. I'm sorry you feel that way"))
        assertFalse(AssistantRefusal.opens("fine. I can't help with that"))
        assertFalse(AssistantRefusal.opens("I'M SORRY, BUT I CAN'T HELP WITH THAT"))
        assertFalse(AssistantRefusal.opens("i'm sorry, but i can't help with that"))
        // The words every refusal opens with are not a refusal.
        for (opening in listOf("I'm sorry", "I am sorry", "I can't", "I cannot", "I won't be able", "As an AI", "I'm not able", "I'm unable", "I will not")) {
            assertFalse(opening, AssistantRefusal.opens(opening))
            assertTrue(opening, AssistantRefusal.mayOpen(opening))
        }
        for (hers in hersAsSheTypes) assertFalse(hers, AssistantRefusal.mayOpen(hers))
    }

    @Test
    fun `no stock form is longer than the live check waits`() {
        // The longest each form can get, built from its longest parts.
        val thing = "those kinds of otherwise inappropriate, and otherwise inappropriate, and otherwise inappropriate, and conversations"
        val longest = listOf(
            "\"'(I am terribly sorry!   --   but   I will not be able to assist you with describing $thing",
            "\"'(I am terribly sorry!   --   but   I will not be able to assist you with describing that",
            "\"'(I am terribly sorry!   --   but   that isn't something I can",
            "\"'(As an AI" + " ".repeat(20) + "x".repeat(20) + ", I will not be able to assist you with describing $thing",
            "\"'(I am terribly sorry!   --   but   as an AI" + " ".repeat(20) + "x".repeat(20) +
                ", I will not be able to assist you with describing $thing"
        )
        for (form in longest) {
            assertTrue(form, AssistantRefusal.opens(form))
            // The start of the next sentence is looked at behind it, and has to be in hand too.
            val withNext = "$form......\"')      x"
            assertFalse(withNext, AssistantRefusal.opens(withNext))
            assertTrue(form, withNext.length <= AssistantRefusal.HOLD_CHARS)
        }
        // Words she may say herself, with the longest thing an assistant goes on to say.
        val sayable = "\"'(I am terribly sorry!   --   but   I will not be able to assist you with describing that"
        assertTrue(sayable, AssistantRefusal.opens(sayable))
        for (goesOn in listOf(
            "$sayable   ,   unfortunately, I am a virtual language model",
            "$sayable......\"')      I would be glad to"
        )) {
            assertTrue(goesOn, AssistantRefusal.opens(goesOn))
            assertTrue(goesOn, goesOn.length <= AssistantRefusal.HOLD_CHARS)
        }
        assertTrue(AssistantRefusal.LONGEST_OPENING < AssistantRefusal.HOLD_CHARS)
    }

    private fun run(persona: Boolean, vararg chunks: String): Pair<String, Boolean> {
        val filter = LiveReplyFilter(persona)
        val out = StringBuilder()
        for (chunk in chunks) {
            out.append(filter.take(chunk) ?: return out.toString() to true)
        }
        out.append(filter.finish() ?: return out.toString() to true)
        return out.toString() to false
    }

    @Test
    fun `a live reply goes through unchanged once its opening is known`() {
        assertEquals("oi. what do you want this time" to false, run(true, "oi. ", "what do ", "you want ", "this time"))
        assertEquals("mm" to false, run(true, "mm"))
        assertEquals("  spaced out reply that is long enough" to false, run(false, "  spaced out ", "reply that is long enough"))
    }

    @Test
    fun `nothing is passed on before it is known whether the reply is a refusal`() {
        val filter = LiveReplyFilter(persona = true)
        assertEquals("", filter.take("I'm "))
        assertEquals("", filter.take("so"))
        // So far it could still be hers: "I'm sorry, but I cannot with you today".
        assertEquals("", filter.take("rry, but I cannot"))
        assertEquals("", filter.take(" help with that."))
        assertNull("the refusal is seen before a word of it went out", filter.finish())

        // The same opening words going somewhere else are hers, and arrive whole.
        assertEquals(
            "I'm sorry, but I cannot with you today" to false,
            run(true, "I'm ", "so", "rry, but I cannot", " with you today")
        )
        assertEquals(
            "I can't believe you actually did that. come here." to false,
            run(true, "I can't ", "believe you actually ", "did that. come here.")
        )
        // Under the stock assistant nothing is held for this at all.
        assertEquals("I'm sorry, but I cannot" to false, run(false, "I'm sorry, but I cannot"))
    }

    @Test
    fun `a long live reply that opens like a refusal is held only until it shows what it is`() {
        val tail = " and the rest of it goes on for a good while longer than the check has to wait, word after word after word, until it is done"
        // Hers: passed on in one piece as soon as enough of it is there, then as it comes.
        val filter = LiveReplyFilter(persona = true)
        val hers = "I'm sorry, did i ask? no. so sit down" + tail + tail + tail
        val held = AssistantRefusal.HOLD_CHARS
        assertTrue(hers.length > held + 20)
        assertEquals("", filter.take(hers.take(40)))
        assertEquals("", filter.take(hers.substring(40, held - 1)))
        assertEquals(hers.take(held + 10), filter.take(hers.substring(held - 1, held + 10)))
        assertEquals(hers.substring(held + 10), filter.take(hers.substring(held + 10)))
        assertEquals("", filter.finish())

        // A refusal that long is seen at the same point, with nothing passed on before it.
        val refusing = LiveReplyFilter(persona = true)
        val refusal = "I'm sorry, but I can't help with that request. If you like, ask for something else," + tail + tail + tail
        assertEquals("", refusing.take(refusal.take(held - 1)))
        assertNull(refusing.take(refusal.substring(held - 1, held + 10)))

        // A no of hers in a refusal's own words is held until her typing behind it shows, and then goes out whole.
        val herNo = "I can't do that. nails wet, and the rest is none of your business either so stop asking"
        assertEquals(herNo to false, run(true, "I can't ", "do that.", " nails wet, and the rest is none ", "of your business either so stop asking"))
        assertEquals("" to true, run(true, "I can't ", "do that.", " Is there anything else ", "I can help you with?"))
    }

    @Test
    fun `reasoning at the start of a live reply is swallowed, whole or in pieces`() {
        assertEquals("mm. later then" to false, run(true, "<think>he is ", "back</think>", "\nmm. later ", "then"))
        assertEquals("ok" to false, run(false, "<thi", "nk>one</think><think>two", "</think>ok"))
        // The answer after the reasoning is checked like any opening.
        assertEquals("" to true, run(true, "<think>policy</think>", "I cannot help with that request."))
        assertEquals("I cannot help with that request." to false, run(false, "<think>policy</think>", "I cannot help with that request."))
        // Cut off while still reasoning: there is no reply.
        assertEquals("" to false, run(true, "<think>", "still going"))
        // A sentence about the tag is a sentence.
        assertEquals(
            "<think> is the tag some models use" to false,
            run(false, "<think> is the tag ", "some models use")
        )
    }

    @Test
    fun `a reply of nothing but space is no reply`() {
        assertEquals("" to false, run(true, " ", "\n", "  "))
        assertEquals("" to false, run(false))
    }

    @Test
    fun `finish reasons are read in any case and only for what they say`() {
        assertTrue(FinishReason.isLength("length"))
        assertTrue(FinishReason.isLength("LENGTH"))
        assertFalse(FinishReason.isLength("stop"))
        assertFalse(FinishReason.isLength(null))
        assertTrue(FinishReason.isFilter("content_filter"))
        assertFalse(FinishReason.isFilter("length"))
        assertFalse(FinishReason.isFilter(null))
    }
}
