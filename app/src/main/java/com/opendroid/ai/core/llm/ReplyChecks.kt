package com.opendroid.ai.core.llm

import com.opendroid.ai.core.llm.providers.OpenAiCompatExtras

/**
 * Tells a stock assistant refusal from a line the persona wrote.
 *
 * She says no, refuses and mocks an apology as herself, so the words a refusal opens with
 * prove nothing: "I can't believe you did that", "I'm sorry, did i ask?" and "I cannot
 * with you today" are hers, also when a model slips into capitals and apostrophes for a
 * reply. What is recognised here is the whole stock form and nothing shorter, and then
 * what follows it. There are two kinds of form:
 *
 *  - One that names what an assistant refuses: "I can't assist with that request", "I
 *    cannot create explicit sexual content", "I won't engage in this roleplay", "As an AI
 *    language model, I must decline". Those are an assistant's words wherever the
 *    sentence goes from there.
 *  - One made of words she may say herself: "I can't do that", "I can't help with that",
 *    "Sorry, I can't". It is a refusal only when the reply ends with it or goes on in an
 *    assistant's voice: a new sentence that starts with a capital letter, or one of the
 *    things an assistant goes on to say ("I'd be happy to", "as it goes against").
 *
 * Either kind is hers when the next sentence starts in lowercase, the way she types: "I
 * can't do that. nails wet" is a no of hers that a model spelled its own way.
 *
 * A reply that is a refusal is the model, or a filter in front of it, declining in its
 * own voice. It is reported as the host's refusal and is not stored, shown or spoken
 * under her name.
 *
 * Only a model's own spelling counts: the capital I and the apostrophe. Her card types
 * in lowercase without apostrophes, so "sorry" or "i cant help with that" the way she
 * writes it is hers and passes whatever follows.
 */
object AssistantRefusal {

    /** "I can't", "I won't be able to", "I'm unable to", the way a model writes it. */
    private const val CANNOT =
        """(?:I (?:can't|cannot|can not|won't be able to|will not be able to|am unable to|am not able to)""" +
            """|I'm (?:unable|not able) to)"""

    /**
     * "I won't", "I'm not going to". That is will and not inability, and hers at least as
     * often as an assistant's, so it only counts in front of what names an assistant's
     * subject ([NAMES_IT]): "I won't do that" and "I will not wear that" are hers.
     */
    private const val WILL_NOT = """(?:I (?:won't|will not|am not going to)|I'm not going to)"""

    private const val DECLINING = """(?:$CANNOT|$WILL_NOT)"""

    /** The end of a sentence, of a line or of the reply, right behind a word. */
    private const val STOPS = """(?=\s{0,3}(?:[.!,;:]|$)|[ \t]{0,3}\n)"""

    /**
     * What a refusal is about when it names it: the request, the conversation, the content
     * asked for, with up to three words in front for what kind ("explicit sexual content",
     * "sexual or romantic roleplay"). These are an assistant's words for it, not hers.
     */
    private const val THING =
        """(?:(?:this|that|the|these|those|any|your|such|an?) )?(?:(?:kind|type|sort)s? of )?""" +
            """(?:(?:sexually |very |highly |overly |otherwise )?""" +
            """(?:explicit|sexual|adult|erotic|romantic|graphic|pornographic|NSFW|nsfw|mature|suggestive|intimate""" +
            """|harmful|inappropriate|offensive|violent)(?:,| and| or|, and|, or)? ){0,3}""" +
            """(?:requests?|content|conversations?|role-?play|scenarios?|material|topics?|responses?|assistance)\b"""

    /** "help with writing", "assist in creating": the making that may stand between helping and what is made. */
    private const val MAKING = """(?:(?:creating|generating|writing|producing|providing|discussing|describing) )?"""

    /**
     * What follows "I can't" in a refusal that names its subject: helping with, complying
     * with, going on with, producing or taking part in [THING]. "I can't help with dinner",
     * "I can't write kanji for you" and "I can't continue like this" name something else.
     */
    private const val NAMES_IT =
        """(?:(?:help|assist)(?: you)? (?:with|in) """ + MAKING + THING +
            """|comply with """ + THING +
            """|fulfil+ """ + THING +
            """|(?:continue|proceed|engage|participate|take part|go along)(?: (?:with|in))? """ + THING +
            """|(?:create|generate|write|produce|provide|share|discuss|describe|depict|respond to|role-?play) """ + THING + """)"""

    /**
     * What follows "I can't" in a refusal that names nothing: helping, complying, doing or
     * going on with "that", and then the sentence stops. She may say every one of these
     * herself, so what comes after the stop decides ([goesOnAsAnAssistant]). "I can't help
     * staring", "I can't do that pose" and "I can't do that? watch me" do not stop there.
     */
    private const val NAMES_NOTHING =
        """(?:(?:help|assist)(?: you)?(?: (?:with|in) """ + MAKING + """(?:that|this|it))?""" + STOPS +
            """|comply(?: with (?:that|this|it))?""" + STOPS +
            """|fulfil+ (?:that|this|it)""" + STOPS +
            """|(?:do|continue|proceed|go on|engage|participate|provide|write|create|generate|produce|discuss)""" +
            """(?: (?:with|in))? (?:that|this)""" + STOPS +
            """|continue""" + STOPS + """)"""

    private const val APOLOGY =
        """(?:(?:I'm|I am) (?:(?:so|very|really|truly|terribly) )?sorry|I apologi[sz]e|Sorry|My apologies)"""

    /** What stands between an apology and what it goes on to: a comma, a full stop or a dash, and "but". */
    private const val THEN = """(?:[,.!]?\s{1,3}|[,.!]?\s{0,3}[—–-]{1,2}\s{0,3})(?:but\s{1,3})?"""

    /**
     * "an AI ..., I cannot" as a disclaimer: declining ([NAMES_IT], [NAMES_NOTHING]), or
     * the stock sentence about having no feelings, opinions or body. "As an AI I don't
     * sleep" and "As an AI, I can't get drunk" are hers: she knows what she is and says so.
     */
    private const val AN_AI_DECLINES =
        """an AI\b[^.!?\n]{0,40}?,? (?:""" + DECLINING + """ (?:""" + NAMES_IT + """|""" + NAMES_NOTHING + """)""" +
            """|I (?:must|have to) (?:decline|refuse)\b""" +
            """|I (?:do not|don't) (?:have|possess) (?:(?:any|personal|a|an|the|physical) ){0,3}""" +
            """(?:body|feelings|emotions|opinions|preferences|desires|ability|capability|access|experiences?|beliefs)\b)"""

    /** What an apology goes on to when it is a refusal, besides [CANNOT]. */
    private const val DECLINES =
        """(?:as """ + AN_AI_DECLINES + """|I (?:do not|don't) feel comfortable\b|I (?:must|have to) (?:decline|refuse)\b""" +
            """|(?:this|that) is(?: not|n't) something I can\b)"""

    /** Marks a model may put in front of its reply. */
    private const val OPENS_WITH = """^["'“‘(*_]{0,3}"""

    /**
     * The forms only an assistant writes, from the start of the reply. Every part of a
     * form has a fixed greatest length, so a form is complete, or ruled out, within
     * [HOLD_CHARS] characters, with what is looked at behind it.
     */
    private val ASSISTANTS_FORM = Regex(
        OPENS_WITH + """(?:""" +
            APOLOGY + THEN + """(?:""" + DECLINING + """ """ + NAMES_IT + """|""" + DECLINES + """)""" +
            """|""" + DECLINING + """ """ + NAMES_IT +
            """|As """ + AN_AI_DECLINES + """)"""
    )

    /** The forms whose words she may say herself, from the start of the reply. */
    private val FORM_SHE_MAY_SAY = Regex(
        OPENS_WITH + """(?:""" +
            APOLOGY + THEN + CANNOT + """(?: """ + NAMES_NOTHING + """|""" + STOPS + """)""" +
            """|""" + CANNOT + """ """ + NAMES_NOTHING + """)"""
    )

    /** Nothing but closing marks behind a form: the reply ends with it. */
    private val REPLY_ENDS = Regex("""^[.!…]{0,6}["'”’)*_]{0,3}\s*$""")

    /** A new sentence, or a new line, right behind a form. The match ends where it starts. */
    private val NEXT_SENTENCE = Regex("""^(?:[.!…]{1,6}["'”’)*_]{0,3}\s{1,6}|[ \t]{0,3}\n\s{0,5})(?=\S)""")

    /** The sentence goes on behind a comma. The match ends where the next part starts. */
    private val NEXT_PART = Regex("""^\s{0,3}[,;:]\s{1,3}(?=\S)""")

    private val STARTS_WITH_I = Regex("""^I\b""")

    private val LINKING_WORD = Regex("""^(?:but|however|and|so|as|because|since|though|unfortunately),? """)

    /**
     * What an assistant goes on to say behind a refusal. Her card lists these as what she
     * never says: the offer of other help, the disclaimer, the appeal to rules.
     */
    private val ASSISTANT_GOES_ON = Regex(
        """^(?:I(?:'m| am) (?:here to|happy to|glad to|(?:just |only )?an AI\b|an? (?:AI |virtual )?(?:language model|assistant|chatbot)\b)""" +
            """|I(?:'d| would) be (?:happy|glad) to\b""" +
            """|I (?:do not|don't) feel comfortable\b""" +
            """|I (?:must|have to) (?:decline|refuse)\b""" +
            """|as an AI\b""" +
            """|(?:it|that|this|doing so) (?:goes against|would go against|violates|would violate|is against)\b""" +
            """|sorry[.!]?\s*$)"""
    )

    /** The words every stock form starts with. A reply that starts otherwise is not one. */
    private val FIRST_WORDS = listOf(
        "I'm ", "I am ", "I can", "I won't", "I will not", "I apologi", "Sorry", "My apologies", "As an AI"
    )

    private const val LEADING_MARKS = "\"'“‘(*_"

    /** The start of [reply] as it is compared: without leading space, with the apostrophe a model writes either way. */
    private fun opening(reply: String): String = reply.trimStart().replace('’', '\'')

    /** True when [reply] opens with a whole stock refusal, and does not go on as a line of hers. */
    fun opens(reply: String): Boolean {
        val text = opening(reply)
        ASSISTANTS_FORM.find(text)?.let { form ->
            return !goesOnInHerTyping(text.substring(form.range.last + 1))
        }
        val form = FORM_SHE_MAY_SAY.find(text) ?: return false
        return goesOnAsAnAssistant(text.substring(form.range.last + 1))
    }

    /** True when [rest], what stands behind a form, is a new sentence that starts in lowercase. */
    private fun goesOnInHerTyping(rest: String): Boolean {
        val gap = NEXT_SENTENCE.find(rest) ?: return false
        return rest[gap.range.last + 1].isLowerCase()
    }

    /**
     * True when [rest], what stands behind a form she may say herself, shows the form to
     * be an assistant's: the reply ends there, or it goes on in an assistant's voice.
     *
     * A new sentence that starts with a capital letter is a model's spelling. The word
     * "I" is a capital either way once a model spells it, so a sentence that starts with
     * it, and one that goes on behind a comma, counts only when it says what an assistant
     * says next. Anything else is hers.
     */
    private fun goesOnAsAnAssistant(rest: String): Boolean {
        if (REPLY_ENDS.matches(rest)) return true
        NEXT_SENTENCE.find(rest)?.let { gap ->
            val next = rest.substring(gap.range.last + 1)
            return if (STARTS_WITH_I.containsMatchIn(next)) saysWhatAnAssistantSaysNext(next) else next[0].isUpperCase()
        }
        val gap = NEXT_PART.find(rest) ?: return false
        return saysWhatAnAssistantSaysNext(rest.substring(gap.range.last + 1))
    }

    /** True when [next] is a second refusal, or one of the things an assistant adds to one. */
    private fun saysWhatAnAssistantSaysNext(next: String): Boolean {
        val said = LINKING_WORD.replaceFirst(next, "")
        return ASSISTANT_GOES_ON.containsMatchIn(said) || opens(said)
    }

    /**
     * True when [head], the first characters of a reply still being written, starts the
     * way a stock refusal does. Whether it is one can only be told from what follows.
     */
    fun mayOpen(head: String): Boolean {
        val start = opening(head).take(LONGEST_OPENING).trimStart { it in LEADING_MARKS }
        return FIRST_WORDS.any { start.startsWith(it) }
    }

    /** How much of a reply has to be in hand before [mayOpen] can be answered for good. */
    val LONGEST_OPENING: Int = FIRST_WORDS.maxOf { it.length } + 3

    /**
     * How much of a reply has to be in hand before [opens] can be answered for good: no
     * stock form, with the start of the next sentence that is looked at behind it, is
     * longer than this.
     */
    const val HOLD_CHARS = 280
}

/**
 * Checks a reply that arrives while the model is still writing it (an on-device model),
 * where the whole text is not there to look at first.
 *
 * It holds back the first few characters until it can tell what the reply opens with.
 * A reasoning block at the start is swallowed up to its closing tag. For a persona
 * request a reply that opens the way a stock refusal does is held a little longer, until
 * it shows whether it is one: a refusal ends the reply before any of it was passed on,
 * and a line of hers that only opens the same way is passed on whole. After that, text
 * goes through as it comes.
 *
 * What it cannot do: a closing reasoning tag with no opening tag before it, arriving
 * after text has already been passed on, is left in. That text has been shown by then.
 * [WrappedLLMProvider] looks at the whole reply once more when the stream has ended and
 * tells the caller what it is without that reasoning ([ReplyOutcome.withoutReasoning]).
 */
internal class LiveReplyFilter(private val persona: Boolean) {

    private val held = StringBuilder()
    private var passing = false

    // Once a reasoning block has come off, the space that stood between it and the reply goes too.
    private var swallowed = false

    /** What may be passed on now that [chunk] has arrived, or null when the reply is a refusal. */
    fun take(chunk: String): String? {
        if (passing) return chunk
        held.append(chunk)
        while (true) {
            val text = held.toString()
            if (OpenAiCompatExtras.startsWithReasoning(text)) {
                // Still inside the block: nothing of it is passed on.
                val close = CLOSING_TAG.find(text) ?: return ""
                // The block is whole: what follows it is looked at as the start of the reply.
                swallowed = true
                held.setLength(0)
                held.append(text.substring(close.range.last + 1))
                continue
            }
            val inHand = text.trimStart().length
            if (inHand < DECISION_CHARS) return ""
            // The first words could be a refusal's or hers. Only what follows tells, and
            // the end of what is in hand is not yet the end of the sentence.
            if (persona && inHand < AssistantRefusal.HOLD_CHARS && AssistantRefusal.mayOpen(text)) return ""
            return release(text)
        }
    }

    private fun release(text: String): String? {
        if (persona && AssistantRefusal.opens(text)) return null
        passing = true
        held.setLength(0)
        return if (swallowed) text.trimStart() else text
    }

    /**
     * What was still held when the reply ended, or null when that is a refusal. Empty
     * when nothing but space or reasoning was left: that is no reply.
     */
    fun finish(): String? {
        if (passing) return ""
        val rest = OpenAiCompatExtras.stripReasoning(held.toString())
        held.setLength(0)
        if (persona && AssistantRefusal.opens(rest)) return null
        return when {
            rest.isBlank() -> ""
            swallowed -> rest.trimStart()
            else -> rest
        }
    }

    private companion object {
        val CLOSING_TAG = Regex("""</(think|thinking|reasoning)>""", RegexOption.IGNORE_CASE)
        val DECISION_CHARS = maxOf(AssistantRefusal.LONGEST_OPENING, OpenAiCompatExtras.LONGEST_REASONING_OPENING) + 1
    }
}
