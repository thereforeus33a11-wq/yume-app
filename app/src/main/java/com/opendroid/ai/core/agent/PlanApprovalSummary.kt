package com.opendroid.ai.core.agent

import com.opendroid.ai.actions.ActionAutoMapper
import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep

/**
 * What the approval card and the spoken approval prompt tell the user before a plan
 * runs. Built from the steps themselves: a plan's goal, step descriptions and
 * estimatedSteps are text the model wrote about its own plan, and a plan that says
 * "check the weather, 1 step" can still send an SMS.
 */
object PlanApprovalSummary {

    private val ACRONYMS = setOf("SMS", "UPI", "URL", "PDF", "QR", "GPS", "NFC", "VPN")
    // Every key a send or call handler reads a recipient from (CommunicationActions,
    // ActionAutoMapper.RECIPIENT_PARAMS). Handlers differ in which key wins, so all of
    // a step's recipients are shown, not just the first.
    internal val RECIPIENT_KEYS = listOf(
        "contact", "to", "recipient", "number", "phone", "phoneNumber", "username", "channel", "destination",
        "groupName", "group"
    )
    // The other people a step reaches besides its recipient: who is copied in, invited
    // or billed. Each is named with its key, since "to" would not say which they are.
    internal val OTHER_PEOPLE_KEYS = listOf("cc", "bcc", "attendees", "people")
    private val PATH_KEYS = listOf("filePath", "path")
    private const val MAX_VALUE_LENGTH = 40
    // The same resolver ActionDispatcher runs, so an alias is labelled as what it will do.
    private val autoMapper = ActionAutoMapper()

    /** One line per step that will run, in order: the action and who or what it acts on. */
    fun stepLines(plan: Plan): List<String> = plan.steps.map { describe(it, plan.steps) }

    fun stepCount(plan: Plan): String = if (plan.steps.size == 1) "1 step" else "${plan.steps.size} steps"

    fun spokenPrompt(plan: Plan): String =
        "I've planned ${stepCount(plan)}: ${stepLines(plan).joinToString(", ")}. Say approve to run, or cancel."

    /**
     * The prompt for a plan only the card may approve: a macro it runs sends words saved
     * earlier ([MacroWords.needsHisYes]), which are listed on the card and not read out.
     */
    fun spokenPromptOnCard(plan: Plan): String =
        "I've planned ${stepCount(plan)}: ${stepLines(plan).joinToString(", ")}. $ON_CARD_REASON Approve it there, or say cancel."

    /** Said when he says yes aloud to a plan only the card may approve. */
    const val APPROVE_ON_CARD = "The words this plan sends are on the card. Read them there and tap Approve, or say cancel."

    private const val ON_CARD_REASON = "A macro in it sends words, and they are on the card."

    /**
     * One piece of text a step sends off the phone: the number of the step as the card
     * counts it, the parameter that carries the text, and the text in full. [inMacro] is,
     * for a text a macro the step runs stores, its place in that macro (and in a macro run
     * from there), counted from 1 in the macro's order; empty for the step's own text.
     */
    data class OutgoingText(val step: Int, val param: String, val text: String, val inMacro: List<Int> = emptyList()) {
        /** Where the text stands, as the card names it: "Step 2", or "Step 2, macro step 1" for one a macro stores. */
        val place: String
            get() = if (inMacro.isEmpty()) "Step $step" else "Step $step, macro step ${inMacro.joinToString(".")}"
    }

    // The parameters that carry words for a person or for a site whatever the action is
    // called: what is written to someone, searched for, posted, looked up, ordered or
    // typed into another app.
    private val OUTGOING_TEXT_KEYS = listOf(
        "message", "subject", "body", "text", "content", "caption", "query", "note", "topic", "claim",
        "items", "expression", "word", "url"
    )

    // Parameters that carry words only on an action that declares them: what an
    // invitation, an order, a bill or a campaign says and names. On an action that does
    // not declare it, a "name" or a "location" is no text of that action at all. The
    // people a step copies in or invites are here as well as on the step line: the line
    // is cut short, and an approval is for every one of them.
    private val DECLARED_TEXT_KEYS = listOf(
        "title", "description", "location", "address", "name", "objective", "product",
        "pickup", "from", "route", "symbol", "flightNumber", "trackingNumber", "imageUrl", "attachments"
    ) + OTHER_PEOPLE_KEYS

    // What a handler sends on although its schema entry does not declare it.
    private val ALSO_SENT = mapOf("CREATE_CALENDAR_EVENT" to setOf("description"))

    // A parameter a handler leaves unused when another is given, by action: while she is
    // on the post is saved with its own words ("content") as they are, and the topic is
    // only what the composer would write from. Shown, it would read as words that go out.
    // With her off the composer writes the post from the topic, or from the content where
    // there is no topic, as stock: both are shown then, as the stock card showed them.
    private val UNUSED_WHEN_GIVEN = mapOf("SOCIAL_CREATE_POST" to mapOf("topic" to "content"))

    // Actions whose text goes nowhere but this phone: a note, a reminder, the clipboard,
    // a file, a label to tap, a question put to the user himself. Everything else counts
    // as sending its words out, so an action nobody listed here is shown, not hidden.
    internal val KEEPS_ITS_TEXT_ON_THE_PHONE = setOf(
        "ADD_NOTE", "SET_REMINDER", "CREATE_TASK", "SET_ALARM", "SET_TIMER",
        "COPY_TO_CLIPBOARD", "WRITE_FILE", "CLICK_TEXT", "CREATE_MACRO",
        "READ_NOTES", "RECALL_MEMORY", "QUERY_KNOWLEDGE_GRAPH", "READ_AND_REMEMBER_SCREEN", "ANALYZE_SCREENSHOT",
        "UPDATE_PREFERENCE", "SAVE_SENSITIVE_INFO",
        "ASK_USER", "CHAT", "DISPLAY_INFO"
    )

    /** The parameters of [action] whose text is shown in full, in the order it is listed. */
    private fun outgoingKeys(action: String): List<String> {
        val declared = ActionSchema.getAction(action)?.params.orEmpty().map { it.name }.toSet() +
            ALSO_SENT[action].orEmpty()
        return OUTGOING_TEXT_KEYS + DECLARED_TEXT_KEYS.filter { it in declared }
    }

    /**
     * The words [plan] will send to a person or to a site, uncut: for every step that
     * sends words out (a message, a mail, a post, a search and the like), the full text of
     * each of its text parameters, in step order.
     *
     * The step lines name the action and who it goes to, cut to a short line that can be
     * read aloud. What is actually said to that person is not in them. It is shown here,
     * whole, so that an approval is given for the words and not only for the recipient.
     * A value that is filled in from an earlier step when the plan runs says so, since the
     * text itself is not known yet. A text the action does not use, because another one
     * it takes in its place is there (a post's topic beside the post's own words), is not
     * shown: it does not go out. [postsAsWritten] says a post is saved with its own words,
     * which is so while she is on; with her off the composer writes it, as stock, and the
     * post's topic and words are both shown, as the stock card showed them.
     *
     * A RUN_MACRO step names only its macro. Where the loop read the steps the macro
     * stores ([macros], [MacroWords]), every text those send is listed under the step as
     * well, numbered by its place in the macro, as the macro will run them: a macro's words
     * are approved as words, not by the macro's name.
     */
    fun outgoingTexts(plan: Plan, macros: MacroWords.Saved = MacroWords.Saved.NONE, postsAsWritten: Boolean = true): List<OutgoingText> =
        plan.steps.flatMapIndexed { index, step ->
            textsOf(step, plan.steps, postsAsWritten) { "step ${it.order}" }.map { (key, text) -> OutgoingText(index + 1, key, text) } +
                macroTexts(step, plan.steps, macros, postsAsWritten, depth = 0).map { it.copy(step = index + 1) }
        }

    /**
     * The texts [step], one of [steps], sends itself, as (parameter, text) in the order the
     * card lists them; an earlier step's answer is named by [named].
     */
    private fun textsOf(
        step: PlanStep,
        steps: List<PlanStep>,
        postsAsWritten: Boolean,
        named: (PlanStep) -> String
    ): List<Pair<String, String>> {
        val (action, params) = resolved(step.action, step.params)
        if (action in KEEPS_ITS_TEXT_ON_THE_PHONE) return emptyList()
        val unused = if (postsAsWritten) UNUSED_WHEN_GIVEN[action].orEmpty() else emptyMap()
        return outgoingKeys(action)
            .filter { it !in ActionSchema.sensitiveParamNames }
            .filterNot { key -> unused[key]?.let { other -> !params[other].isNullOrBlank() } == true }
            .mapNotNull { key -> params[key]?.takeIf(String::isNotBlank)?.let { key to withStepAnswersNamed(it, steps, named) } }
    }

    /**
     * The texts the macro [step] runs sends ([MacroWords.stepsOf]), each with its place in
     * the macro, and those of a macro it runs in turn, a few deep. The step number is
     * filled in by the caller. An answer of one of the macro's steps is named by its place
     * in the macro.
     */
    private fun macroTexts(
        step: PlanStep,
        steps: List<PlanStep>,
        macros: MacroWords.Saved,
        postsAsWritten: Boolean,
        depth: Int
    ): List<OutgoingText> {
        if (depth >= MacroWords.MAX_DEPTH) return emptyList()
        val run = MacroWords.stepsOf(step, steps, macros) ?: return emptyList()
        val placeOf = { inner: PlanStep -> "macro step ${run.ordered.indexOfFirst { it.stepId == inner.stepId } + 1}" }
        return run.sorted.toRun.zip(run.sorted.numbers).flatMap { (inner, number) ->
            textsOf(inner, run.ordered, postsAsWritten, placeOf).map { (key, text) -> OutgoingText(0, key, text, listOf(number)) } +
                macroTexts(inner, run.ordered, macros, postsAsWritten, depth + 1).map { it.copy(inMacro = listOf(number) + it.inMacro) }
        }
    }

    /**
     * The action [action] runs as, in capitals, with the params it runs with: an alias is
     * resolved the way the dispatcher resolves it, so a step is judged as what it will do
     * and not by the name the model gave it. A name that resolves to nothing is kept as
     * written. Shared with [PlanWords], so that the words it checks are the words the
     * card shows.
     */
    internal fun resolved(action: String, params: Map<String, String>): Pair<String, Map<String, String>> {
        val mapping = autoMapper.mapAction(action, params, emptySet())
        val name = (mapping.mappedAction ?: action).trim().uppercase()
        return name to (if (mapping.mappedAction != null) mapping.mappedParams else params)
    }

    /** The line [stepLines] gives [step], one of [steps]. */
    internal fun stepLine(step: PlanStep, steps: List<PlanStep>): String = describe(step, steps)

    // "$stepId" and "$$stepId" are filled in from that step's result when the plan runs.
    // Ids are matched longest first, as the executor does, so "$s1" is not read out of "$s10".
    // The record of what the phone did names them the same way in the text it keeps. [named]
    // says how a step is named: by its order in a plan, by its place in a macro.
    internal fun withStepAnswersNamed(
        raw: String,
        steps: List<PlanStep>,
        named: (PlanStep) -> String = { "step ${it.order}" }
    ): String {
        if ('$' !in raw || steps.isEmpty()) return raw
        val ids = steps.map { it.stepId }.filter(String::isNotBlank).sortedByDescending { it.length }
        if (ids.isEmpty()) return raw
        val reference = Regex("""\${'$'}\${'$'}?(${ids.joinToString("|") { Regex.escape(it) }})""")
        return reference.replace(raw) { match ->
            "[the answer to ${named(steps.first { it.stepId == match.groupValues[1] })}]"
        }
    }

    private fun describe(step: PlanStep, steps: List<PlanStep>): String {
        val mapping = autoMapper.mapAction(step.action, step.params, emptySet())
        // A SKIP resolves to no action: the step is described as written.
        val action = mapping.mappedAction ?: step.action
        val params = if (mapping.mappedAction != null) mapping.mappedParams else step.params
        val recipients = RECIPIENT_KEYS.mapNotNull { params[it]?.takeIf(String::isNotBlank) }.distinct()
        val otherPeople = OTHER_PEOPLE_KEYS.mapNotNull { key ->
            params[key]?.takeIf(String::isNotBlank)?.let { key to it }
        }
        val path = PATH_KEYS.firstNotNullOfOrNull { params[it]?.takeIf(String::isNotBlank) }
        // MOVE_FILE, COPY_FILE and ZIP_FILES read sourcePath and destPath/zipFilePath; UNZIP_FILE
        // reads zipFilePath and destDirPath. "from" and "to" keep the two ends apart.
        val zip = params["zipFilePath"]?.takeIf(String::isNotBlank)
        val source = params["sourcePath"]?.takeIf(String::isNotBlank)
            ?: zip?.takeIf { !params["destDirPath"].isNullOrBlank() }
        val destination = params["destPath"]?.takeIf(String::isNotBlank)
            ?: params["destDirPath"]?.takeIf(String::isNotBlank)
            ?: zip?.takeIf { !params["sourcePath"].isNullOrBlank() }
        val amount = params["amount"]?.takeIf(String::isNotBlank)
        return buildString {
            append(actionLabel(action))
            if (recipients.isNotEmpty()) append(" to ").append(recipients.joinToString(" or ") { value(it, steps) })
            otherPeople.forEach { (key, who) -> append(" (").append(key).append(' ').append(value(who, steps)).append(")") }
            if (path != null) append(" ").append(value(path, steps))
            if (source != null) append(" from ").append(value(source, steps))
            if (destination != null) append(" to ").append(value(destination, steps))
            if (amount != null) append(" (amount ").append(value(amount, steps)).append(")")
        }
    }

    /** [action], a name in capitals, the way the card names it ("Send SMS", "Get weather"). */
    internal fun actionLabel(action: String): String {
        val words = action.split('_').filter(String::isNotBlank)
        if (words.isEmpty()) return "Unknown action"
        return words.mapIndexed { i, word ->
            val upper = word.uppercase()
            when {
                upper in ACRONYMS -> upper
                i == 0 -> upper.lowercase().replaceFirstChar(Char::uppercaseChar)
                else -> upper.lowercase()
            }
        }.joinToString(" ")
    }

    // "$stepId" is filled in from that step's result when the plan runs.
    private fun value(raw: String, steps: List<PlanStep>): String {
        if (raw.startsWith("$")) {
            steps.firstOrNull { it.stepId == raw.removePrefix("$") }?.let { return "the answer to step ${it.order}" }
        }
        return if (raw.length > MAX_VALUE_LENGTH) raw.take(MAX_VALUE_LENGTH - 1) + "…" else raw
    }
}
