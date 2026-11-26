package com.opendroid.ai.core.persona

import com.opendroid.ai.data.models.PersonaRein

/**
 * What the chat keeps when something she started did not run, and what it shows of a
 * reply of hers while the reply is still coming in.
 *
 * A command of hers is taken out of the reply before it is shown, so without a row of
 * the app's nothing would say that she asked for anything, or what became of it. The
 * row with her command is written first ([PersonaActions.commandRecord]). Every way the
 * command can then come to nothing writes one more row from here, in plain fixed words.
 * These rows are the app's: they are not spoken, no reply is made from them, so nothing
 * can loop, and her next prompt has them among the app's lines.
 *
 * Like the rest of this package, everything here is a decision about text.
 */
object PersonaActionRows {

    /** Why a command of hers was not run. Each reason is one plain sentence of the app's. */
    enum class NotRun(val reason: String) {
        /** He has switched her own actions off. */
        ACTIONS_OFF("actions from Yume are switched off in his settings."),

        /** The planner answered with nothing to run, with talk only, or with something unreadable. */
        NO_PLAN("the planning tool gave no plan."),

        /** The planner answered with a question. */
        ASKED("the planning tool asked a question instead of making a plan."),

        /** The request to the planner did not go through. */
        CALL_FAILED("the call to the planning tool failed."),

        /** There was a plan, and checking it left nothing this phone can run. */
        NOTHING_TO_RUN("nothing in the plan could be run on this phone."),

        /** He stopped it, or wrote something new, while the plan was still being made. */
        STOPPED("it was stopped before a plan was made."),

        /** The plan was shown to him and he said no. */
        TURNED_DOWN("he turned the plan down."),

        /** The plan was shown to him, and he wrote something else instead of answering it. */
        LEFT_WAITING("the plan was still waiting for his yes when he wrote again, so it was withdrawn."),

        /** The plan was shown to him, and he pressed stop instead of answering it. */
        STOPPED_WAITING("it was stopped while the plan was waiting for his yes."),

        /** She wrote the command line somewhere other than on the last line of her reply. */
        NOT_LAST_LINE("only a command on the last line of a reply is carried out."),

        /** The last line was marked as a command and held nothing the app takes for one. */
        NOT_A_COMMAND("that line is too short, too long or without words, so the app does not take it for a command."),

        /** Her reply ran into the model's length limit, so the command at its end may be half a command. */
        CUT_OFF("the reply was cut off at the length limit, so the command at its end may be incomplete."),

        /** The reply was written where nothing can be started on the phone. */
        NOT_FROM_HERE("nothing can be started from where that reply was written."),

        /** She wrote several commands in a moment of her own; this was not the last of them. */
        NOT_THE_LAST_COMMAND("only the last command of a moment is carried out."),

        /** What she wrote in a moment of her own ran into the model's length limit, so the command at its end may be half a command. */
        MOMENT_CUT_OFF("the moment was cut off at the length limit, so the command at its end may be incomplete."),

        /**
         * It would clear the notebook or what this app keeps on the phone (the app's data, the app
         * itself, the whole phone): nothing kept of her is cleared at once by a command
         * ([PersonaFixedPoints.erasesHer]).
         */
        KEEPS_HER("it would clear the notebook or what this app keeps on the phone, and no command does that."),

        /** Anything else that went wrong before a step ran. */
        FAILED("something went wrong before the plan could start.")
    }

    /**
     * Why the command a reply of hers ended on is not handed to the planning tool, or
     * null when it is. [cutOff] is true when the reply stopped at the model's length
     * limit; [actionsEnabled] is the owner's setting; [canStartHere] is whether the reply
     * was written where an action can be started.
     */
    fun notStarted(cutOff: Boolean, actionsEnabled: Boolean, canStartHere: Boolean): NotRun? = when {
        cutOff -> NotRun.CUT_OFF
        !actionsEnabled -> NotRun.ACTIONS_OFF
        !canStartHere -> NotRun.NOT_FROM_HERE
        else -> null
    }

    /**
     * Why a command she wrote in a moment of her own is not handed to the planning tool,
     * or null when it is. On every rein it is then a command of hers like one from a
     * reply, and her rein decides what runs and what is shown
     * ([PersonaActions.decideStart]). On [PersonaRein.ASK] that means it is planned and
     * the plan waits in the chat for his yes, with a notification that says only that a
     * command from her waits for his yes: nobody has to be there when she writes it.
     */
    fun notStartedInOwnTime(actionsEnabled: Boolean, canStartHere: Boolean): NotRun? = when {
        !actionsEnabled -> NotRun.ACTIONS_OFF
        !canStartHere -> NotRun.NOT_FROM_HERE
        else -> null
    }

    /**
     * The phone's own line under a line she wrote to him in a moment of her own, in the
     * notification that shows her words, when she wrote a command for the phone with it.
     * Her line is hers and may speak of the command as done. The notification is the one
     * thing he sees without opening the chat, so her line must not stand there alone as
     * the record of what the phone did: the phone says, on a line of its own after hers,
     * that there was a command, and when it is known that nothing was run, says that.
     * What came of it is in the chat.
     */
    enum class CommandNote(val mark: String) {
        /** Nothing she wrote for the phone in that moment was run. The rows in the chat say why. */
        NOT_RUN("The phone: the command with this line was not run. See the chat."),

        /** A command of hers was handed on. The rows in the chat say what came of it. */
        HANDED_ON("The phone: a command came with this line. See the chat.")
    }

    private const val NOT_RUN = "Not run:"
    private const val STOPPED_PARTWAY = "Stopped partway:"

    /** The app's sentence for a command of hers that was not run at all. */
    fun notRun(reason: NotRun): String = "$NOT_RUN ${reason.reason}"

    /**
     * Badge of the app's rows about what became of a plan she started once it was out of
     * her hands: that it left the approval gate without his yes, that it was stopped
     * while it was being made, or that the planning tool changed it while it ran.
     *
     * Two things set these rows apart from the ones that keep her command
     * ([PersonaActions.COMMAND_BADGE]):
     *
     *  - They can stand right after a message of his: he wrote while her plan was
     *    waiting, or turned it down and wrote on. Such a row answers nothing. Her history
     *    looks past it when it works out what answered his message ([isPlanRow] in
     *    PersonaPrompts.shapeHistory), so it neither makes his talk read as a command the
     *    app took, nor hides that a command of his was one.
     *  - They can repeat what a step reported or what the planning tool wrote. Those are
     *    not her own words, so a later command of hers is still held against them.
     */
    const val PLAN_BADGE = "Her plan"

    /** True for a row with [PLAN_BADGE], also when it is marked as one only a private route may be given. */
    fun isPlanRow(badge: String?): Boolean =
        badge == PLAN_BADGE || badge == PersonaPrompts.privateBadge(PLAN_BADGE)

    /** How a plan of hers left the approval gate without his yes. */
    enum class LeftGate(val notRun: NotRun, val rest: String) {
        /** He said no. */
        TURNED_DOWN(NotRun.TURNED_DOWN, "he turned down the rest of the plan."),

        /** He wrote something else instead of answering. */
        LEFT_WAITING(NotRun.LEFT_WAITING, "the rest of the plan was withdrawn when he wrote again instead of answering."),

        /** He pressed stop. */
        STOPPED(NotRun.STOPPED_WAITING, "the rest of the plan was stopped while it waited for his yes.")
    }

    /**
     * The app's sentence for a plan of hers that left the approval gate without his yes.
     * It is kept short: her next prompt gets one line of it, cut off at a fixed length.
     *
     * A plan that was waiting there for the first time was not run. A plan that the
     * planning tool changed while it ran is shown to him a second time, with steps
     * already behind it. Of that one it would be false to say "not run": the sentence
     * says that it stopped partway and how many steps were over by then ([ran] that
     * worked, [failed] that did not). No summary follows such a plan, so what the steps
     * that ran reported ([reported], word for word) is kept here as well.
     */
    fun leftGate(how: LeftGate, ran: Int, failed: Int, reported: List<String> = emptyList()): String {
        if (ran <= 0 && failed <= 0) return notRun(how.notRun)
        val over = listOfNotNull(
            stepCount(ran)?.let { "$it had run" },
            stepCount(failed)?.let { "$it had failed" }
        ).joinToString(" and ")
        return buildString {
            append(STOPPED_PARTWAY).append(' ').append(how.rest)
            append(" Before that ").append(over).append('.')
            if (reported.isNotEmpty()) {
                append(" What the phone reported: ").append(reported.joinToString(". "))
            }
        }
    }

    private fun stepCount(count: Int): String? = when {
        count <= 0 -> null
        count == 1 -> "1 step"
        else -> "$count steps"
    }

    /**
     * The row for a change to a plan of hers that ran on her rein. His own setting would
     * have shown him the changed plan; her rein let it run, so the chat keeps what was
     * added, the way it keeps the steps of a plan that starts on her rein. [stepLines]
     * are the new and the changed steps as the approval card would name them, and
     * [outgoingTexts] the words those steps send off the phone, in full. The row says
     * whose work the steps are: the planning tool's, not hers. [who] is her name as the
     * chat shows it. The opening is kept short, so that the steps still fit into the one
     * line her next prompt gets of the row.
     */
    fun changedOnReinRecord(who: String, stepLines: List<String>, outgoingTexts: List<String>): String = buildString {
        append("The planning tool changed this plan while it ran (")
        append(stepCount(stepLines.size) ?: "no step")
        append(", written by the planning tool, not by $who). It ran without asking, by the rein in his settings:")
        stepLines.forEach { append("\n• ").append(it) }
        if (outgoingTexts.isNotEmpty()) {
            append("\nWords the new steps send, in full:")
            outgoingTexts.forEach { append("\n\"").append(it).append('"') }
        }
    }

    /** A command line of a reply of hers that was taken out without being carried out, and why. */
    data class Unrun(val command: String, val reason: NotRun)

    /**
     * The command lines of [reply] that [PersonaActions.split] takes out and does not
     * hand on: a line that is not the last one, and a last line that holds nothing the
     * app takes for a command. Without a row for each, something she tried to start would
     * be gone from the reply and from the chat, and her next reply could not know that
     * it never ran. A marker with nothing after it asked for nothing and is not listed.
     */
    fun unrunCommands(reply: String): List<Unrun> {
        val lines = reply.lines()
        val last = lines.indexOfLast { it.isNotBlank() }
        val handedOn = PersonaActions.split(reply).command
        return lines.mapIndexedNotNull { index, line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith(PersonaActions.MARKER)) return@mapIndexedNotNull null
            val written = trimmed.removePrefix(PersonaActions.MARKER).trim().trim('`', '"').trim()
            when {
                written.isEmpty() -> null
                index != last -> Unrun(written, NotRun.NOT_LAST_LINE)
                handedOn == null -> Unrun(written, NotRun.NOT_A_COMMAND)
                else -> null
            }
        }
    }

    /**
     * The app's sentence for a plan of hers whose step needed something her command did
     * not give ([what], see [needed]). Nobody is asked for it: the question would take
     * the owner's next message as its answer, whatever he meant to say. [ranBefore] is
     * true when earlier steps of the plan had already run, and then the sentence does
     * not claim that nothing happened.
     */
    fun notRunNeeding(what: String, ranBefore: Boolean): String =
        if (ranBefore) "$STOPPED_PARTWAY the next step needed $what." else "$NOT_RUN it needed $what."

    /**
     * What a plan of hers was missing when one of its steps was a question to the owner.
     * His answer would have been whatever he typed next, and he may have meant that for
     * her. The question's own words are the planner's and are not repeated.
     */
    const val NEEDED_AN_ANSWER = "an answer from him first"

    private val WHO_PARAMS = setOf("contact", "to", "recipient", "number", "phone", "phonenumber", "username", "groupname")
    private val WORDS_PARAMS = setOf("message", "body", "text", "content", "subject")

    /**
     * What a step was missing, in plain words. [param] is the name of the parameter the
     * action asked for, when it said; [contactChoice] is true when the action found
     * several contacts and wanted one picked. No name and no value goes into the
     * sentence, so the row can be read on any route.
     */
    fun needed(param: String?, contactChoice: Boolean): String {
        val name = param?.trim().orEmpty()
        return when {
            contactChoice -> "to know which of several contacts was meant"
            name.isEmpty() || name == "value" -> "a detail the command did not give"
            name.lowercase() in WHO_PARAMS -> "to know who it goes to"
            name.lowercase() in WORDS_PARAMS -> "the words to send"
            else -> "the " + name.replace('_', ' ').replace(Regex("(?<=[a-z])(?=[A-Z])"), " ").lowercase()
        }
    }

    /**
     * The row that says why a plan she started is shown to him again after it had begun:
     * the planner changed it while it ran. The new steps are the planner's answer to
     * what the first steps returned. They are not her words, and the row says so instead
     * of letting the prompt call the changed plan her idea. [who] is her name as the
     * chat shows it.
     */
    fun changedPlanRecord(who: String): String =
        "Shown to you first: this plan changed while it ran. The new steps were written by the " +
            "planning tool from what the first steps returned, not by $who."

    /**
     * The row for a change to a plan of hers on her free rein that was not run
     * ([com.opendroid.ai.core.agent.PlanModification.requiresApprovalForOwnPlan]): the planner wrote it after a step had
     * brought back other people's words, so it is neither hers nor his, and her plan went on as it stood. [steps] is how
     * many steps it added or changed.
     */
    fun changeNotRunRecord(who: String, steps: Int): String =
        "Not run as $who's: the planning tool changed her plan while it ran (" + (stepCount(steps) ?: "no step") + "), " +
            "after a step had brought back other people's words. Her plan went on as she started it. She is told, and can " +
            "write it as her own command."

    /** What her stream is told of it ([changeNotRunRecord]): plain facts, and the choice stays hers. */
    const val CHANGE_NOT_RUN_TOLD =
        "the phone's planner changed the plan for your command while it ran, after a step had brought back other people's " +
            "words (a notification, a message, a page): what it added or changed did not run, and your plan went on as you " +
            "started it. a command you write yourself runs as yours."

    /**
     * What the chat bubble shows of a reply of hers that is still streaming in, and what
     * is kept of one that was cut off: the reply as it will stand, without any command
     * line, without any line she keeps to herself ([PersonaThoughtLines]) and tidied the
     * way the finished reply is. A marker that has only half arrived (a single angle
     * bracket alone on the last line, of either kind) is not shown either. Blank when
     * there is nothing of hers to show yet.
     */
    fun shownSoFar(streamed: String): String {
        // Her thoughts go first: what is left is read the way it always was.
        val lines = PersonaThoughtLines.hidden(streamed).lines()
        val last = lines.indexOfLast { it.isNotBlank() }
        val whole = if (last >= 0 && lines[last].trim() == HALF_MARKER) lines.take(last) else lines
        val said = PersonaActions.split(whole.joinToString("\n")).text
        return if (said.isBlank()) "" else PersonaPrompts.cleanReply(said)
    }

    /**
     * What of her reply, as streamed so far, the chat shows under her name while she writes it: [shownSoFar], or null while
     * there is nothing to show (a reply that opens with its command line) or what there is still reads as her letting his
     * message pass ([PersonaPrompts.mayLetItPass]). A "hush" or a "." flashes no row of hers.
     */
    fun shownWhileStreaming(streamed: String): String? =
        shownSoFar(streamed).takeUnless { it.isBlank() || PersonaPrompts.mayLetItPass(it) }

    private const val HALF_MARKER = ">"

    /** Put in front of a row of hers that was cut off, when her history is replayed to her. */
    const val CUT_OFF_LABEL = "(cut off)"
}
