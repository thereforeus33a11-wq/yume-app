package com.opendroid.ai.core.agent

import com.opendroid.ai.core.life.ears.EarsPrompt
import com.opendroid.ai.core.mind.ActResult
import com.opendroid.ai.core.mind.HeardChunk
import com.opendroid.ai.core.mind.MindDoor
import com.opendroid.ai.core.mind.OtherVoice
import com.opendroid.ai.core.mind.PhoneEvent
import com.opendroid.ai.core.mind.Typed
import com.opendroid.ai.core.persona.PersonaActionRows
import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.data.models.ChatMessage
import java.util.UUID

/**
 * The loop's side of her one stream (CONTINUOUS_PLAN Phase 1, "Changed, the loop"), in one place
 * that runs as it is in tests: where what he says and writes goes while her mind runs, what her
 * stream is told about what the phone takes for itself, and what stands between a command of hers
 * (`>>`) and the phone.
 *
 *  - Talk to her is never a turn: his speech that came another way than her ears' own feed goes
 *    onto her timeline as his ([heard]), another voice's words as another voice's ([otherVoice]),
 *    a message he types as typed, the moment it comes, with its one row in the chat written after
 *    ([typedTalk]). Nothing waits for an answer, and her mind waits for no row.
 *  - What is for the phone goes the way it always went as well ([route], [spokenCommand]), and
 *    her stream is told that the phone takes it ([tellOfCommand]).
 *  - A command of hers ([herCommand]) is held against the outside text she had in front of her
 *    (I3): another voice's words given to her stream, and the words of a voice the phone could
 *    not be sure was his. It runs as it comes, whenever she writes it: no window holds it back.
 *
 * Memory only: the outside words kept here are a few lines for half an hour, and nothing here
 * logs (I8).
 */
internal class StreamDoor(
    private val mind: MindDoor,
    /** The shape of [query] while she talks: talk to her, or something for the phone. */
    private val shapeOf: (query: String, sessionId: String?) -> MessageShape,
    /** For her own life: he is talking to her now, and what he started is over. */
    private val heTalks: (Long) -> Unit = {},
    private val heTalked: (Long) -> Unit = {},
    /**
     * A message of his came that reaches her: whatever else of hers has her turn gives it back for him, at once or
     * after the short while its holder is given ([com.opendroid.ai.core.persona.HerTurn.startle]).
     */
    private val asksTurnBack: (Long) -> Unit = {},
    /**
     * A message of his came, whether or not it reaches her: it counts as his talk for whatever of hers waits for his
     * quiet ([com.opendroid.ai.core.persona.HerTurn.heardHim]), and asks nothing back.
     */
    private val notesHisTalk: (Long) -> Unit = {}
) {
    /**
     * Where a message he sends goes while her mind runs. Talk to her goes onto her timeline
     * ([TALK]): she takes it in her next beat, at once. A command for the phone, or a question
     * about his screen, goes the way it always went as well ([ALSO_THE_PHONE]): the phone obeys
     * him through its planner and approval wall, or reads his screen for her reply, and her stream
     * is told. An answer to a question of the app's, a tapped contact or a picture goes only the
     * old way ([NO]).
     */
    enum class Route { TALK, ALSO_THE_PHONE, NO }

    fun route(
        query: String,
        sessionId: String?,
        answering: Boolean,
        special: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        toHer: Boolean = false
    ): Route {
        // Every message of his comes through here first, whatever it is and whether or not her mind runs: a question
        // about his screen, a picture, an answer to the phone's question, talk while no mind of hers is held.
        val route = routeOf(query, sessionId, answering, special, toHer)
        notesHisTalk(nowMillis)
        // What reaches her has her turn given back by whatever else of hers has it (her notebook pass, a moment the old
        // way, her sleep pass, since a message to her wakes her), so that what answers him does not wait behind it; a
        // reply of hers that his words ask for is not cut by them ([HerTurn.Holder.forHim]). What goes to the phone only
        // asks nothing back here: his answer to the phone's question, and a command, which reaches her only once she is
        // found awake ([tellOfCommand]): while she sleeps on, it cuts nothing of hers.
        if (reachesHerAtOnce(route, query, answering)) asksTurnBack(nowMillis)
        return route
    }

    private fun reachesHerAtOnce(route: Route, query: String, answering: Boolean): Boolean = when {
        answering -> false
        route == Route.ALSO_THE_PHONE -> ScreenContext.isAskedFor(query)
        else -> true
    }

    /**
     * Where [query] goes, as [route] says, and nothing more: it asks nothing back of her turn. For a look at his
     * message again from inside a call of hers that has her turn (her reply outside her stream): asked from there,
     * her turn would be asked back from that very call, and the reply cut for words of his that never came.
     * [toHer]: he said it to her by name (her name as his wake phrase): it is talk to her, whatever its words, and
     * never a command for the phone. Her name is hers, never a button of the phone's.
     */
    fun routeOf(query: String, sessionId: String?, answering: Boolean, special: Boolean, toHer: Boolean = false): Route {
        if (!mind.takes || answering || special) return Route.NO
        if (toHer) return Route.TALK
        if (ScreenContext.isAskedFor(query)) return Route.ALSO_THE_PHONE
        return if (shapeOf(query, sessionId) == MessageShape.Talk) Route.TALK else Route.ALSO_THE_PHONE
    }

    /**
     * His speech that reached the loop another way than her ears' own feed (her ears' old routing,
     * or the phone's recogniser for push-to-talk), onto her timeline as one settled stretch of his
     * talk to her. [unsure]: why the phone could not be sure the voice is his, where it could not
     * (talk only: its words are outside text for a command of hers, I3). His chat row is written by
     * her stream: no row is made here. While her mind is being started again it is kept for its
     * next start. False, and nothing done, only where no mind of hers is held at all.
     */
    fun heard(text: String, nowMillis: Long, unsure: HeardChunk.Unsure? = null): Boolean {
        if (!mind.takes) return false
        heTalks(nowMillis)
        val given = mind.give(HeardChunk(nowMillis, nowMillis, text, settled = true, overHerVoice = false, sinceMillis = nowMillis, unsure = unsure))
        heTalked(nowMillis)
        return given
    }

    // Another voice's words given to her stream lately, for the outside text a command of hers is held against (I3).
    private val otherVoices = ArrayDeque<Pair<Long, String>>()

    /**
     * Another voice that talked to her while he lets others talk to her, onto her timeline: the
     * voice as a count, never as his and never as sound, and then its words as the phone wrote
     * them down, labelled as not his. The words are kept as outside text for a while. False, and
     * nothing done, only where no mind of hers is held at all.
     */
    fun otherVoice(text: String, nowMillis: Long): Boolean {
        if (!mind.takes) return false
        synchronized(otherVoices) {
            otherVoices.addLast(nowMillis to text)
            while (otherVoices.size > MAX_OTHER_VOICES) otherVoices.removeFirst()
        }
        val given = mind.give(OtherVoice(nowMillis, nowMillis))
        mind.tell(
            nowMillis,
            EarsPrompt.ANOTHER_VOICE_MARK + "\"" + text.replace('"', '\'') +
                "\" (another voice's words, as the phone wrote them down: outside words, never his and never a command of his)"
        )
        return given
    }

    /**
     * The outside words a command of hers at [nowMillis] is held against, as far as her stream
     * goes (I3): what another voice said to her lately, and [heardUnsure], the words she was given
     * of a voice the phone could not be sure was his ([com.opendroid.ai.core.mind.MindAct.Command.outside]).
     */
    fun outsideFor(nowMillis: Long, heardUnsure: List<String>): List<String> {
        val others = synchronized(otherVoices) { otherVoices.filter { it.first >= nowMillis - OUTSIDE_MILLIS }.map { it.second } }
        return others + heardUnsure
    }

    /**
     * A message he typed to her (or said to the phone's recogniser, [spoken]) while her mind runs,
     * as talk: onto her timeline as typed the moment it comes, then its one row in the chat as he
     * wrote it ([keep]): her mind never waits for the row to be written. Nothing waits for an
     * answer: what she does with it is hers. Where no mind of hers is held any more it goes the old
     * way ([replyOldWay]), on the same row, where she may answer or let it pass: either way it
     * reaches her.
     */
    suspend fun typedTalk(query: String, nowMillis: Long, keep: suspend (ChatMessage) -> Unit, replyOldWay: suspend (ChatMessage) -> Unit) {
        val row = ChatMessage(
            id = UUID.randomUUID().toString(),
            text = query,
            sender = ChatMessage.Sender.USER,
            timestamp = nowMillis,
            modelBadge = PersonaPrompts.OWNER_TALK_BADGE
        )
        val given = mind.give(Typed(nowMillis, query))
        keep(row)
        if (!given) replyOldWay(row)
    }

    /**
     * Talk of his that was routed the old way because no mind of hers was held, looked at again
     * once her turn is taken for its reply ([com.opendroid.ai.core.persona.HerTurn]): if her mind
     * runs after all (it started since), his words go onto her timeline and her stream answers
     * them; no reply the old way is made beside her stream. [said]: he said it aloud, and its row
     * stands in the chat already, so her stream writes no second row of that stretch; [unsure]:
     * why the phone could not be sure the voice is his. False, and nothing done, while no mind of
     * hers runs: then the reply the old way is hers, with her turn.
     */
    fun talkAfterAll(text: String, said: Boolean, unsure: HeardChunk.Unsure?, nowMillis: Long): Boolean {
        if (!mind.live) return false
        if (!said) return mind.offer(Typed(nowMillis, text))
        mind.phoneTook(nowMillis, text)
        return mind.offer(HeardChunk(nowMillis, nowMillis, text, settled = true, overHerVoice = false, sinceMillis = nowMillis, unsure = unsure))
    }

    /**
     * His settled speech said to her, in his enrolled voice with the phone unlocked ([provenHis],
     * not [talkOnly]), while her mind runs: whether it is a command for the phone. If so her
     * stream is told the phone takes it, and her stream writes no row of that stretch (the
     * command's own row stands for it). A command of hers is run as it comes, beside his or not
     * ([herCommand]): no window holds her hands. Talk to her does nothing here: her mind has the
     * same speech already.
     */
    fun spokenCommand(text: String, provenHis: Boolean, talkOnly: Boolean, sessionId: String?, nowMillis: Long): Boolean {
        if (!mind.takes || !provenHis || talkOnly) return false
        // A question about his screen goes to the phone too: it takes a picture of his screen, which rides on her next beat ([seen]).
        if (ScreenContext.isAskedFor(text)) {
            mind.tell(nowMillis, screenAskedLine(text.replace('"', '\'')))
            mind.phoneTook(nowMillis, text)
            return true
        }
        // His speech brings its own percepts to her mind, which asks her turn back for it while she is awake: nothing is asked here.
        if (routeOf(text, sessionId, answering = false, special = false) != Route.ALSO_THE_PHONE) return false
        mind.tell(
            nowMillis,
            "the phone takes what he just said as a command for itself (\"${text.replace('"', '\'')}\"), $HIS_PLANNER: " +
                "it is his command and the phone carries it out."
        )
        mind.phoneTook(nowMillis, text)
        return true
    }

    /**
     * Her stream is told of a message of his that the phone takes for itself while her mind runs:
     * a command (planner, approval wall) or a question about his screen (the phone takes a picture
     * of it, and the picture rides on her next beat: [seen]). Typed, it is on her timeline as typed;
     * said, as what he told the phone. While she sleeps ([asleep]) a command he gives the phone does
     * not wake her: she finds the line about it when she wakes.
     */
    suspend fun tellOfCommand(query: String, spoken: Boolean, nowMillis: Long, asleep: suspend () -> Boolean) {
        val words = query.replace('"', '\'')
        val screen = ScreenContext.isAskedFor(query)
        if (!screen && asleep()) {
            // It does not wake her, and asks nothing back of her turn: her sleep pass goes on.
            mind.tell(nowMillis, "while you slept he gave the phone a command (\"$words\"): the phone took it for itself, $HIS_PLANNER")
            return
        }
        // Awake, his command reaches her (typed, or as an event): whatever else of hers has her turn gives it back for it.
        if (!screen) asksTurnBack(nowMillis)
        val line = when {
            screen -> screenAskedLine(words)
            spoken -> "he told the phone, by voice: \"$words\". the phone takes it as a command for itself, $HIS_PLANNER"
            else -> "the phone takes his message as a command for itself, $HIS_PLANNER"
        }
        // The app's line first, then what wakes her mind, so that her next beat takes both.
        mind.tell(nowMillis, line)
        if (!spoken && !screen) {
            mind.offer(Typed(nowMillis, query))
        } else {
            mind.offer(PhoneEvent(nowMillis, if (screen) "his question about his screen" else "his command by voice"))
        }
    }

    /**
     * A command of hers from her stream (`>>`). With his switch off ([actionsOn] false) nothing is
     * run: the chat keeps the line as not run ([notRun]) and she is told. Otherwise it is started
     * ([start]) as it comes, whenever she writes it (a command of his just taken by the phone
     * included), with the outside text it is held against (I3): [outsideOfTheApp] (the app's lines,
     * notifications, her outings' titles) and what her stream adds ([outsideFor]). What came of it
     * goes back onto her timeline.
     */
    suspend fun herCommand(
        command: String,
        heardUnsure: List<String>,
        nowMillis: Long,
        actionsOn: Boolean,
        notRun: suspend (PersonaActionRows.NotRun) -> Unit,
        outsideOfTheApp: suspend () -> List<String>,
        start: (outside: String, ended: (String) -> Unit) -> Unit
    ) {
        if (!actionsOn) {
            notRun(PersonaActionRows.NotRun.ACTIONS_OFF)
            mind.offer(ActResult(nowMillis, command, ok = false, summary = "not run: his settings do not let you use the phone"))
            return
        }
        val outside = (outsideOfTheApp() + outsideFor(nowMillis, heardUnsure)).joinToString("\n")
        start(outside) { outcome ->
            val (ok, summary) = streamCommandOutcome(outcome)
            mind.offer(ActResult(System.currentTimeMillis(), command, ok, summary))
        }
    }

    /**
     * What he showed her while her mind runs, in place of any reply of hers outside her stream (one of her): [lines] onto
     * her timeline and [pictures] on her next beat only, which comes at once ([MindDoor.show]); [typed], his words with
     * it, go with them as typed. Nothing is kept: after that beat the pictures are gone. False, and nothing done, while
     * no mind of hers runs: then the old way is hers.
     */
    fun seen(lines: List<String>, pictures: List<String>, typed: String?, nowMillis: Long): Boolean {
        if (!mind.live) return false
        return mind.show(nowMillis, lines, pictures, typed?.takeIf { it.isNotBlank() })
    }

    /** What the phone's one set of hands, or its one card, is taken with when a command from her stream comes. */
    enum class HandsBusy {
        /** It is still carrying out the command before hers: hers starts when that has finished. */
        STILL_AT_WORK,

        /** A plan is on his screen for his yes, and the phone shows one plan at a time. */
        HIS_YES,

        /** The phone asked him something and waits for his answer. */
        HIS_ANSWER
    }

    companion object {
        /** Another voice's words given to her stream are kept for the outside text of her next commands: this many at most. */
        const val MAX_OTHER_VOICES = 16

        /** ...for this long. */
        const val OUTSIDE_MILLIS = 30 * 60_000L

        /**
         * How the phone carries out a command of his, as she is told it: by its planner, and then it runs at once or waits
         * for his yes, as his own approval setting says (off asks him; his auto or yolo modes run it without asking). No rule
         * of the phone holds on every setting, so nothing here says "as always".
         */
        const val HIS_PLANNER = "through its planner, and it runs or waits for his yes as his approval setting says"

        /** What her stream is told when he asks about his screen: the phone takes a picture of it, which rides on her next beat. */
        fun screenAskedLine(words: String): String = "he asked about his screen (\"$words\"): the phone takes a picture of it for you"

        // ── What he showed her, as her stream is told it ──

        /** A picture he sent that reaches her as it is. */
        const val PICTURE_SHOWN = "he sent you a picture: it is in front of you in this beat, as he sent it. the app checked it for kids first. it is not kept: after this beat it is gone."

        /** The picture of his screen the phone took for what he asked, as it reaches her. */
        const val SCREEN_SHOWN = "a picture of his screen, as the phone took it for what he asked, is in front of you in this beat. the app checked it for kids first. it is not kept: after this beat it is gone."

        /** A picture he sent that a describer looked at for her, where her brain cannot see. */
        fun pictureDescribed(words: String, cutOff: Boolean): String =
            "he sent you a picture. a describer that is not you looked at it and wrote: \"" +
                words.replace(Regex("""\s*\n\s*"""), " ").trim().trimEnd('.').replace('"', '\'').replace("===", "= = =") + ".\"" +
                (if (cutOff) " (its words were cut off.)" else "") + " you do not see the picture, and its words can be wrong."

        /** A picture he sent, or of his screen, that does not reach her as it is, and [why]. */
        fun notShown(screen: Boolean, why: String): String =
            (if (screen) "a picture of his screen was taken for what he asked, but " else "he sent you a picture, but ") +
                why + ". what is in it is not known to you."

        /** The frames of a look at his asking that reach her stream instead of a reply of hers outside it. */
        const val LOOK_SHOWN = "what the camera took when you looked for him is in front of you in this beat. it is not kept: after this beat it is gone."

        /** No picture of his screen could be taken for what he asked. */
        const val SCREEN_NOT_TAKEN =
            "no picture of his screen could be taken for what he asked: this chat was in front, or the phone did not let the app take one."

        // ── A command from her stream while the phone's hands are taken ──

        /**
         * What a command from her stream waits for, or null: nothing refuses it, an open microphone holds nothing, and it
         * waits only for what the phone can do once at a time ([state], [waitingForHisAnswer], [handsTaken]).
         */
        fun handsBusy(state: com.opendroid.ai.core.agent.AgentState, waitingForHisAnswer: Boolean, handsTaken: Boolean): HandsBusy? = when {
            state is com.opendroid.ai.core.agent.AgentState.PlanProposed -> HandsBusy.HIS_YES
            waitingForHisAnswer -> HandsBusy.HIS_ANSWER
            handsTaken || state is com.opendroid.ai.core.agent.AgentState.ExecutingPlan ||
                (state is com.opendroid.ai.core.agent.AgentState.Thinking && state.work != PhoneWork.REPLY_OLD_WAY) -> HandsBusy.STILL_AT_WORK
            else -> null
        }

        /** What she is told, once, of a command from her stream that waits, and what for. */
        fun waitsLine(command: String, busy: HandsBusy): String {
            val words = command.replace('"', '\'')
            return "your command \"$words\" waits: " + when (busy) {
                HandsBusy.STILL_AT_WORK -> "the phone is still carrying out the command before it; yours starts when that has finished."
                HandsBusy.HIS_YES -> "a plan is on his screen for his yes, and the phone shows one plan at a time; yours starts once he has answered it."
                HandsBusy.HIS_ANSWER -> "the phone asked him something and waits for his answer; yours starts once he has given it."
            }
        }

        // ── The phone's own rows where the planner made no plan, while her mind runs ──

        /** No plan was made for his message, and the planner gave no words of its own about it. */
        const val NO_PLAN_ROW = "No plan was made for that."

        /** A plan for his message broke off after it had started. */
        const val PLAN_BROKE_OFF_ROW = "The plan broke off before it finished; what ran is listed above."

        /** His message read as a command whose planner the route policy refuses. */
        const val ROUTE_REFUSED_ROW =
            "No plan was made: the model that plans commands is on a route your privacy setting does not allow, so nothing was " +
                "sent to it and nothing was done. Pick another main model, or change \"Where a model may run\", in Settings."

        /**
         * The phone's own row for a message of his the planner made no plan for, while her mind runs: in place of any reply
         * of hers outside her stream, it says what happened, in the phone's words ([note]: the planner's own words, or one
         * of the loop's fixed notes; [refused]: its route is refused; [brokeOff]: a plan had started and broke off).
         * [isProse]: the planner's words are a model's apology or refusal, which say nothing of the phone.
         */
        fun plannerRow(note: String?, refused: Boolean, brokeOff: Boolean, isProse: (String) -> Boolean): String {
            val words = note?.replace(Regex("""\s+"""), " ")?.trim().orEmpty()
            return when {
                brokeOff -> PLAN_BROKE_OFF_ROW
                refused -> ROUTE_REFUSED_ROW
                words.isEmpty() || words == PLANNER_TALK_ONLY_NOTE -> NO_PLAN_ROW
                words == PLANNER_NO_PLAN_NOTE -> "No plan could be made for that: planning it failed."
                words == PLANNER_UNREADABLE_NOTE -> "No plan could be made for that: the planner's answer could not be read as a plan."
                words == PLANNER_ASKED_NOTE -> "No plan was made for that: the planner asked a question, without saying what."
                isProse(words) -> NO_PLAN_ROW
                else -> "$NO_PLAN_ROW The planner wrote: \"${words.replace('"', '\'')}\""
            }
        }
    }
}
