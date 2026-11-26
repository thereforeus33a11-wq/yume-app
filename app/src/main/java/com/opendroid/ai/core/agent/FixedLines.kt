package com.opendroid.ai.core.agent

import com.opendroid.ai.core.mind.MindDoor
import com.opendroid.ai.core.mind.PhoneEvent
import com.opendroid.ai.core.mind.PhoneKinds
import com.opendroid.ai.core.persona.PersonaPrompts

/**
 * What the app says where a fixed line used to stand, and what her stream is told of it. No line in
 * her voice or in her manner is ever fixed (HER_PRINCIPLES, "One mind": every word she says or writes
 * comes from her one mind; "Nothing obliges her": the app never answers or acknowledges for her). So,
 * with her on, on either path:
 *
 *  - nothing is said in her voice or written in her manner by the app: no word before a shortcut, no
 *    answer to the wake phrase, no line about a dropped plan, a contact or a command that came to
 *    nothing;
 *  - what the phone has to show or tell him itself (a plan to approve, why a command was not run,
 *    which contact) it says and writes as the phone, in plain words ([Plain]), in the phone's voice;
 *  - her stream is told what happened, as the phone's line, where a mind of hers runs to be told.
 *
 * With her off (stock), each caller's stock line is the answer, as it always was. Nothing here speaks
 * or writes: it decides, and tells her stream. Memory only, and nothing is logged (I8).
 */
internal class FixedLines(
    private val mind: MindDoor,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** Her stream is the path in use: live now, or about to be started again. */
    val streamLive: Boolean get() = mind.takes

    /** A row of the app's for the chat, and whether her stream is to be told of it as the phone's own row. */
    class Row(val text: String, val tellHerStream: Boolean)

    // ── One function for each place a fixed line used to stand, as its caller uses it. [stock] is the stock
    // app's line, asked only with her off. ──

    /** The word before a shortcut runs: none with her on (her stream was told the phone takes his message), the stock line without her. */
    fun beforeShortcut(hers: Boolean, stock: () -> String): String? = if (hers) null else stock()

    /** That a plan was dropped at his no: none with her on (the phone's record of the plan says it), the stock line without her. */
    fun planDropped(hers: Boolean, stock: () -> String): String? = if (hers) null else stock()

    /** The row for an answer of his that named none of the contacts he was shown. */
    fun contactNotPicked(hers: Boolean, stock: () -> String): Row =
        if (hers) Row(Plain.CONTACT_NOT_PICKED, tellHerStream = true) else Row(stock(), tellHerStream = false)

    /** The row that names the contact he picked ([name]). */
    fun contactPicked(hers: Boolean, name: String, stock: () -> String): Row =
        if (hers) Row(Plain.contactPicked(name), tellHerStream = true) else Row(stock(), tellHerStream = false)

    /**
     * The spoken approval prompt, in the phone's voice. With her on the phone asks in its own plain
     * words ([Plain.approvalPrompt]) and what it asked reaches her stream as a fact ([asksHim],
     * [approvalAsked]). [stepCount] and [stepLines] are the app's, read off the steps; [herPlan] says
     * the plan was made from a command she wrote, [wordsFromOutside] that its words repeat words that
     * came from outside the two of them, [onCardOnly] that only the card may approve it.
     */
    fun approvalPrompt(
        hers: Boolean,
        stepCount: String,
        stepLines: List<String>,
        herPlan: Boolean,
        wordsFromOutside: Boolean,
        onCardOnly: Boolean,
        stock: () -> String
    ): String {
        if (!hers) return stock()
        asksHim(approvalAsked(stepCount, herPlan, wordsFromOutside, onCardOnly))
        return Plain.approvalPrompt(stepCount, stepLines, herPlan, wordsFromOutside, onCardOnly)
    }

    /**
     * What the phone says, in its own voice, when he says yes aloud to a plan only the card may
     * approve. With her on her stream is told what the phone told him. With her off, the stock line.
     */
    fun cardOnly(hers: Boolean, stock: () -> String): String {
        if (!hers) return stock()
        tell(CARD_ONLY_TOLD)
        return Plain.APPROVE_ON_CARD
    }

    /**
     * The spoken answer to the wake phrase: none with her on (no sound and no words: the phone opens
     * its microphone at once, [heardWakePhrase]), the stock line without her.
     */
    fun wakeAnswer(hers: Boolean, stock: () -> String): String? = if (hers) null else stock()

    /**
     * He said a wake phrase ([phrase], as the phone heard it), and nothing answers for her: no sound,
     * no words, no light. The phone opens its microphone at once for what he says next, and nothing
     * of hers waits for it ([MIC_OPEN_FACTS]); what it hears of her own voice is not taken for his.
     *
     *  - [herName]: the phrase is her name ("hey yume"). Saying it is talking to her (her name is hers,
     *    never a button of the phone's): it reaches her stream as his voice saying her name to her, a
     *    percept like any word of his to her ([PhoneKinds.SAID_HER_NAME]: no chat row of it, no
     *    command), and what he says next is given to her as talk. What she does with it is hers. Asleep,
     *    it reaches her sleep as any word of his to her does.
     *  - Otherwise it is the phone's own wake word, for a command of his: she is told what the phone did.
     */
    fun heardWakePhrase(asleep: Boolean, phrase: String, herName: Boolean, heardAtMillis: Long = now()) {
        val said = quote(phrase.trim())
        if (!herName) {
            mind.tell(heardAtMillis, if (asleep) phoneWordWhileAsleep(said) else phoneWordTold(said))
            return
        }
        // The app's line a moment after the percept it is about, so that she reads them in that order.
        mind.tell(heardAtMillis + 1, if (asleep) nameWhileAsleep(said) else nameTold(said))
        mind.give(PhoneEvent(heardAtMillis, PhoneKinds.SAID_HER_NAME))
    }

    /**
     * The phone asked him something in the app's own words and waits for his answer ([what], as she
     * is told it): the app's line and then the event itself, an ordinary event of the phone's. It is
     * not to her and asks nothing of her. Nothing is kept while no mind runs: the question is the
     * app's and stands in the chat.
     */
    fun asksHim(what: String, askedAtMillis: Long = now()) {
        if (!mind.tell(askedAtMillis + 1, what)) return
        mind.offer(PhoneEvent(askedAtMillis, PhoneKinds.ASKS_HIM))
    }

    /** One of the app's own lines for her next beat, about something it did in a fixed line's place. */
    fun tell(line: String) {
        mind.tell(now(), line)
    }

    private fun quote(line: String): String = "\"" + line.replace('"', '\'') + "\""

    /**
     * What the phone says or writes itself where a fixed line in her manner used to stand, with her
     * on, on either path: plain words, as the phone, never "I" or "my", and never about her as if
     * she were not there.
     */
    object Plain {
        /** The row for a plan of hers that broke off after it had started, in place of her fixed line for it. */
        const val BROKE_OFF = "Stopped partway: the plan broke off after it had started. Some of it may already have run."

        /** The row for a plan he said no to at one of its steps, where no row of the app's says it already. */
        const val DROPPED = "The plan was dropped: you said no to a step. Nothing more of it runs."

        /** The row for an answer of his that named none of the contacts he was shown. */
        const val CONTACT_NOT_PICKED = "No contact was picked: that answer matched none of the contacts listed."

        /** The row that names the contact he picked. */
        fun contactPicked(name: String): String = "Contact picked: $name."

        /** Said in the phone's voice when he says yes aloud to a plan only the card may approve. */
        const val APPROVE_ON_CARD = PlanApprovalSummary.APPROVE_ON_CARD

        /**
         * The spoken approval prompt as the phone: the count and the step lines are the phone's, read
         * off the steps ([stepCount], [stepLines]). [fromYume] says the plan was made from a command she
         * wrote: it says whose command it is, by her name, the way the phone names any sender, never
         * "her". [wordsFromOutside] that its words repeat words that came from outside the two of them,
         * which is why the phone asks him first; [onCardOnly] that a macro in it sends words that are
         * on the card and not read out.
         */
        fun approvalPrompt(stepCount: String, stepLines: List<String>, fromYume: Boolean, wordsFromOutside: Boolean, onCardOnly: Boolean): String = buildString {
            append(
                when {
                    fromYume && wordsFromOutside -> "A command from ${PersonaPrompts.BADGE}, with words from outside the two of you, so the phone asks you first. "
                    fromYume -> "A command from ${PersonaPrompts.BADGE}. "
                    else -> ""
                }
            )
            append("The plan has ").append(stepCount).append(": ").append(stepLines.joinToString(", ")).append(". ")
            append(if (onCardOnly) "A macro in it sends words, and they are on the card. Approve it there, or say cancel." else "Say approve to run it, or cancel.")
        }
    }

    companion object {
        /**
         * What her stream is told of a microphone the phone opened for him while her mind runs: nothing of hers waits
         * for it (HER_PRINCIPLES, "No turns": no waiting for the phone's listening to close before her voice), and what
         * the loudspeaker's echo does to it, as the physical fact it is.
         */
        const val MIC_OPEN_FACTS =
            "nothing of yours waits for it: your voice goes on as you write it. on the loudspeaker that microphone hears your voice too, " +
                "so what he says over you is lost to it there; with earbuds in, it hears him over your voice"

        /** What her stream is told when he said her name and the phone opened its microphone for what he says next. */
        fun nameTold(said: String): String =
            "he said your name ($said). the phone opened its microphone for what he says next and gives it to you as his voice; $MIC_OPEN_FACTS"

        /** What she is told when a microphone the phone opened for him heard her own voice from the loudspeaker instead. */
        const val OWN_VOICE_HEARD_TOLD =
            "the phone's microphone, open for what he says next, heard your own voice from the loudspeaker: it took nothing of it as his"

        /** ...and what she finds when she wakes, if he said it while she slept. */
        fun nameWhileAsleep(said: String): String =
            "while you slept he said your name ($said). the phone opened its microphone for what he said next and gave it to you as his voice"

        /** What her stream is told when he said the phone's own wake word, for a command of his. */
        fun phoneWordTold(said: String): String =
            "he said the phone's wake word ($said). the phone opened its microphone for what he says next, as a command for itself; $MIC_OPEN_FACTS"

        /** ...and what she finds when she wakes, if he said it while she slept. */
        fun phoneWordWhileAsleep(said: String): String =
            "while you slept he said the phone's wake word ($said). the phone opened its microphone for what he said next, as a command for itself"

        /**
         * What her stream is told when the phone asks him to approve a plan in the app's own words:
         * whose plan it is, how many steps, and that it waits for him. [stepCount] is the app's
         * count ("2 steps"); the steps themselves are in front of him and in the app's rows.
         */
        fun approvalAsked(stepCount: String, hers: Boolean, wordsFromOutside: Boolean, onCardOnly: Boolean): String = buildString {
            append("what the phone asked him, in the app's own words: to approve ")
            append(if (hers) "the plan made from your command" else "a plan")
            append(" (").append(stepCount).append(") before it runs")
            if (hers) append(". it shows him your >> line as you wrote it")
            if (hers && wordsFromOutside) append(", and says its words came from outside the two of you, so it asks him first")
            append(if (onCardOnly) ". only his tap in the chat can approve this one: a saved macro in it sends words, which are listed there" else ". it waits for his yes or no")
            append(". nothing was said in your voice")
        }

        /** What her stream is told when he said yes aloud to a plan that only a tap may approve. */
        const val CARD_ONLY_TOLD =
            "he said yes aloud to a plan that only his tap in the chat can approve. the phone told him so in the app's own words: " +
                "the words that plan sends are listed in the chat, and it still waits for him there"

        /** What her stream is told when a yes or a no was heard while her own voice sounded, and was not taken as his. */
        const val NOT_HIS_ANSWER_TOLD =
            "the phone was listening for his yes or no to a plan while your voice was sounding. " +
                "what it heard then was not taken as his answer: the plan still waits for him"
    }
}
