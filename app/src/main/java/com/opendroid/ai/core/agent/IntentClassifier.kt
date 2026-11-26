package com.opendroid.ai.core.agent

import com.opendroid.ai.core.llm.LLMProviderFactory
import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RouteClassifier
import com.opendroid.ai.core.llm.allows
import com.opendroid.ai.core.llm.holdsBackDetails
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import java.util.UUID
import java.util.regex.Pattern
import javax.inject.Inject
import javax.inject.Singleton

enum class QueryComplexity {
    SIMPLE, MEDIUM, COMPLEX
}

/** What the loop does with a message once it is sorted. */
internal enum class MessageHandling {
    /** A command: the planner makes a plan from it. */
    PLAN,

    /** Talk: the chat reply answers it. */
    TALK,

    /**
     * It reads like a command, but the route policy refuses the planner's route, so no
     * plan can be made. Her reply answers it instead, and is told why the phone did nothing.
     */
    TALK_PLANNER_REFUSED
}

/**
 * What a message is while the persona is the one who talks, see
 * [IntentClassifier.shapeWhilePersonaTalks]. Worked out on the phone from the words alone.
 */
internal sealed interface MessageShape {
    /** Talk. Her reply answers it. */
    object Talk : MessageShape

    /**
     * He asks what is on the screen and her model can look at a picture: the screenshot
     * taken for the message goes to her and she answers, instead of the app's own reader.
     */
    object ScreenTalk : MessageShape

    /** The whole message is a shortcut. The app runs [hint] without asking any model. */
    data class Shortcut(val hint: AliasResolver.ActionHint) : MessageShape

    /** It is shaped like a command: the planner makes a plan from it. */
    object Command : MessageShape
}

@Singleton
class IntentClassifier @Inject constructor(
    private val llmProviderFactory: dagger.Lazy<LLMProviderFactory>
) {
    /**
     * Whether [query] is a command for the planner or talk for the chat reply.
     *
     * With [askModel] false nothing is sent anywhere: the answer is [decideLocally]. The
     * caller passes false when the main model may not read his message at all, see
     * [mayAskModel]. Sorting a message is never worth showing it to someone.
     */
    suspend fun requiresAction(query: String, askModel: Boolean = true): Boolean {
        // Sorted on the phone, a forced word is weighed with the rest of the sentence
        // instead of deciding by itself: see [decideLocally].
        if (!askModel) return decideLocally(query)

        // Broad local heuristic check for action words
        val hasActionKeyword = ACTION_KEYWORDS.any { query.contains(it, ignoreCase = true) }

        // FORCED action queries — these should NEVER be treated as conversational
        // even if the LLM classifier says so. They always need device actions.
        if (isForcedAction(query)) return true

        return try {
            val provider = llmProviderFactory.get().getActiveProvider()
            val prompt = """
                Classify the user's intent: "$query".
                Does this request require executing one or more device/app actions (e.g. opening an app, toggling a setting like flashlight/wifi/bluetooth, setting volume/brightness, sending a message/email, making a call, setting an alarm/timer/reminder, playing music, booking a ride, checking weather/news, paying via UPI, etc.)?
                Return strictly "ACTION" if it requires executing an action, or "CONVERSATIONAL" if it is a general chat, question, or statement that can be answered directly with a conversational text response.
            """.trimIndent()

            val response = provider.complete(
                LLMRequest(
                    systemPrompt = "You are an intent classification routing helper.",
                    messages = listOf(
                        ChatMessage(
                            id = UUID.randomUUID().toString(),
                            text = prompt,
                            sender = ChatMessage.Sender.USER
                        )
                    ),
                    temperature = 0.0f,
                    maxTokens = 5,
                    responseFormat = ResponseFormat.TEXT
                )
            )
            val responseText = response.content.uppercase()
            when {
                responseText.contains("ACTION") -> true
                responseText.contains("CONVERSATIONAL") -> false
                else -> hasActionKeyword
            }
        } catch (e: Exception) {
            // Fallback to keyword heuristics if LLM is unreachable or offline
            hasActionKeyword
        }
    }

    /**
     * Sorts [query] for the loop under [config]: whether the main model may be asked at
     * all ([mayAskModel]), what the message is, and what becomes of it ([handling]).
     * [personaActive] says the chat reply is hers, written on her own route.
     *
     * With her on, no model is ever asked: nothing he types is sent anywhere just to be
     * sorted. The loop sorts such a message with [shapeWhilePersonaTalks] and does not
     * come here; this keeps the same promise for any other caller.
     */
    internal suspend fun sort(query: String, config: LLMConfig, personaActive: Boolean): MessageHandling {
        val askModel = !personaActive && mayAskModel(config, replyOnOwnRoute = false)
        return handling(config, personaActive, requiresAction(query, askModel))
    }

    fun classifyComplexity(query: String): QueryComplexity {
        val lowercaseQuery = query.lowercase()

        val compoundIndicators = listOf(
            " and then ", " then ", " after that ", " after ",
            " also ", " plus ", "and send", "and message",
            "and call", "and tell", "and notify", "and text",
            "and book", "and set", "and create", "and open",
            "then send", "then call", "then message",
            "then open", "then set", "then play",
            "and also ", "followed by", "afterwards"
        )
        val compoundCount = compoundIndicators.count { lowercaseQuery.contains(it) }

        // A conditional ("if it rains, text my wife …") needs a step that checks the
        // condition before the action, so it never gets the 1-step SIMPLE cap or a
        // single-action shortcut. Checked before every SIMPLE fast-path below.
        // MEDIUM is a floor: several actions behind the condition still score COMPLEX.
        if (hasConditionalMarker(lowercaseQuery)) {
            if (compoundCount >= 2) return QueryComplexity.COMPLEX
            return maxOf(QueryComplexity.MEDIUM, scoreComplexity(query, lowercaseQuery))
        }

        // ── Fast-path: "open youtube and search X" / "youtube search X" /
        //    "search X on youtube" style phrasings. These LOOK compound (an "and"
        //    with an action verb on both sides, e.g. "open" + "search") and would
        //    otherwise fall through to the LLM planner, which has no way to wait for
        //    YouTube to cold-start or submit a typed search. AliasResolver resolves
        //    the exact same phrasing straight to the working single-shot PLAY_YOUTUBE
        //    action, so this must be checked BEFORE the compound-indicator check below.
        if (AliasResolver.extractYoutubeQuery(lowercaseQuery) != null) {
            return QueryComplexity.SIMPLE
        }

        // ── Fast-path: Recall memory queries
        if (AliasResolver.isRecallMemoryRequest(lowercaseQuery)) {
            return QueryComplexity.SIMPLE
        }

        // Check for compound indicators FIRST — these always indicate multi-step tasks
        val isCompound = compoundCount > 0

        // Additionally check for " and " with action verbs on both sides
        val andWithActions = hasActionsAroundAnd(lowercaseQuery)

        if (isCompound || andWithActions) {
            // Compound tasks are ALWAYS at least MEDIUM
            // Check if it's complex (3+ actions)
            return if (compoundCount >= 2) QueryComplexity.COMPLEX else QueryComplexity.MEDIUM
        }

        // ── Fast-path: Read & Remember screen. Checked after the compound check so
        //    "remember this and then text mom" keeps its second half.
        if (AliasResolver.isReadAndRememberRequest(lowercaseQuery)) {
            return QueryComplexity.SIMPLE
        }

        // ── Fast-path: known single-intent patterns that happen to contain
        //    multiple action keywords (e.g. "set" + "brightness").
        //    These must be classified as SIMPLE so the AliasResolver handles them.
        //    Only checked AFTER confirming there are no compound indicators.
        val singleIntentPatterns = listOf(
            "set brightness", "set volume", "set alarm", "set timer", "set reminder",
            "turn on flashlight", "turn off flashlight", "turn on wifi", "turn off wifi",
            "turn on bluetooth", "turn off bluetooth", "turn on hotspot", "turn off hotspot",
            "turn on dnd", "turn off dnd", "turn on torch", "turn off torch",
            "take screenshot", "take a screenshot", "take ss",
            "enable wifi", "disable wifi", "enable bluetooth", "disable bluetooth",
            "enable hotspot", "disable hotspot", "enable dnd", "disable dnd",
            "toggle flashlight", "toggle wifi", "toggle bluetooth", "toggle hotspot", "toggle dnd",
            "open settings", "open camera", "lock screen", "lock phone",
            "play music", "pause music", "resume music", "next song", "previous song",
            "mute phone", "unmute phone", "set wallpaper"
        )
        if (singleIntentPatterns.any { lowercaseQuery.startsWith(it) || lowercaseQuery == it }) {
            return QueryComplexity.SIMPLE
        }

        // ONLY then check for complexity scoring using original logic
        return scoreComplexity(query, lowercaseQuery)
    }

    private fun scoreComplexity(query: String, lowercaseQuery: String): QueryComplexity {
        val actionTriggers = listOf(
            "open", "launch", "start", "turn", "toggle", "enable", "disable", "set", "lock", "restart",
            "take", "record", "send", "make", "play", "pause", "resume", "next", "prev", "order", "search",
            "pay", "check", "split", "run", "create", "schedule", "list", "read", "write", "delete", "click",
            "type", "scroll", "get", "show", "whatsapp", "call", "sms", "email", "alarm", "timer", "reminder",
            "note", "notes", "calendar", "weather", "news", "flashlight", "flash", "wifi", "bluetooth",
            "brightness", "volume", "screenshot", "dnd", "mute", "unmute"
        )
        
        val sequenceConjunctions = listOf(
            "and then", "then", "after that", "next", "also", "followed by", "afterwards", "later"
        )
        
        // Check for multiple commands separated by punctuation
        val commandSeparators = Pattern.compile("[,.;]")
        val matcher = commandSeparators.matcher(query)
        var separatorCount = 0
        while (matcher.find()) {
            separatorCount++
        }

        val triggerCount = actionTriggers.count { lowercaseQuery.contains(it) }
        val conjunctionCount = sequenceConjunctions.count { lowercaseQuery.contains(it) }
        
        val totalComplexityScore = triggerCount + conjunctionCount + (separatorCount * 0.5)

        return when {
            totalComplexityScore >= 4.0 || lowercaseQuery.contains("loop") || lowercaseQuery.contains("repeat") -> QueryComplexity.COMPLEX
            totalComplexityScore >= 2.0 -> QueryComplexity.MEDIUM
            else -> QueryComplexity.SIMPLE
        }
    }

    private fun hasActionsAroundAnd(query: String): Boolean {
        // Detect patterns like "open X and send Y" where "and" connects two action verbs
        val actionVerbs = listOf(
            "open", "send", "call", "message", "set", "play", "book",
            "create", "make", "turn", "toggle", "take", "record",
            "search", "order", "pay", "check", "read", "write"
        )
        val andIndex = query.indexOf(" and ")
        if (andIndex == -1) return false

        val before = query.substring(0, andIndex)
        val after = query.substring(andIndex + 5)

        val hasActionBefore = actionVerbs.any { before.contains(it) }
        val hasActionAfter = actionVerbs.any { after.contains(it) }

        return hasActionBefore && hasActionAfter
    }

    companion object {
        /** The action keywords that are things on the phone rather than something to do. */
        private val PHONE_THING_KEYWORDS = listOf(
            "whatsapp", "sms", "email", "alarm", "timer", "reminder", "note", "notes", "calendar", "weather",
            "news", "flashlight", "flash", "wifi", "bluetooth", "brightness", "volume", "screenshot", "dnd",
            "post", "tweet", "social", "campaign"
        )

        private val ACTION_KEYWORDS = listOf(
            "open", "launch", "start", "turn", "toggle", "enable", "disable", "set", "lock", "restart",
            "take", "record", "send", "make", "play", "pause", "resume", "next", "prev", "order", "search",
            "pay", "check", "split", "run", "create", "schedule", "list", "read", "write", "delete", "click",
            "type", "scroll", "get", "show", "call", "mute", "unmute", "remember", "save", "extract"
        ) + PHONE_THING_KEYWORDS

        /**
         * Whether his message may be shown to the main model just to be sorted into talk
         * or command. It may not when:
         *
         *  - the route policy refuses the main route: the call would be refused anyway, and
         *    a refused sorting call must not decide what becomes of his message;
         *  - the main route is one his details are held back from while the model that
         *    writes the reply is on a private route ([replyOnOwnRoute]): what he says in
         *    plain talk would reach a host that could read it before the private reply
         *    is even built.
         *
         * In both cases the message is sorted on the phone, see [decideLocally].
         */
        internal fun mayAskModel(config: LLMConfig, replyOnOwnRoute: Boolean): Boolean {
            val main = RouteClassifier.mainRoute(config)
            if (!config.routePolicy.allows(main)) return false
            if (replyOnOwnRoute && config.holdsBackDetails(main) &&
                RouteClassifier.personaRoute(config).isPrivate
            ) {
                return false
            }
            return true
        }

        /**
         * What becomes of a message that was sorted as a command ([isCommand]) or as talk.
         * Talk is answered. A command is planned, with one exception: when the route
         * policy refuses the planner's route while her own reply may still be written
         * ([personaActive] and her route is allowed), no plan is attempted. The gate would
         * refuse it and his message would end in an error card with no answer, although
         * what looked like a command is often just talk that opens like one. She answers
         * instead and is told, in the app's words, why the phone did nothing.
         */
        internal fun handling(config: LLMConfig, personaActive: Boolean, isCommand: Boolean): MessageHandling = when {
            !isCommand -> MessageHandling.TALK
            personaActive &&
                !config.routePolicy.allows(RouteClassifier.mainRoute(config)) &&
                config.routePolicy.allows(RouteClassifier.personaRoute(config)) ->
                MessageHandling.TALK_PLANNER_REFUSED
            else -> MessageHandling.PLAN
        }

        /**
         * Sorts [query] without a model, from the words the classifier already knows. It
         * is a command when one of these holds:
         *
         *  - it names something only the phone can answer for, wherever the word stands
         *    ([PHONE_CONTROLS]: "what's the weather", "is the wifi on");
         *  - it opens with a forced-action word, after an optional lead-in ("please",
         *    "can you", a name and a comma): "call dad", "can you text Sam I'm late",
         *    "play something loud";
         *  - it opens with an action keyword and names a thing on the phone: "show me my
         *    calendar", "create a note about the hive", "lock the screen".
         *
         * A forced-action word in the middle of a sentence decides nothing here. With a
         * model to ask, such a word sends the message to the planner; sorted on the phone
         * it would send "i can't find the words" and "what music did you grow up with"
         * there too. The same goes for the keyword list matched anywhere, as the offline
         * fallback does it ("i get it", "that makes sense"), and for an opening verb alone
         * ("take your time", "show me"). A call or a message to himself or to her is not
         * a phone command either ([isAddressedToHer]): "call me when you wake up".
         *
         * A wrong "command" is what costs here: it hands his words to the planner, which
         * on these configurations may not read them. So the doubt goes the other way. A
         * message that is not clearly a command is talk and reaches the reply on its
         * private route, where a command that was missed can still be carried out.
         */
        internal fun decideLocally(query: String): Boolean {
            val opening = opening(query)
            if (isAddressedToHer(opening)) return false
            return PHONE_CONTROLS.any { startsAWord(query, it) } ||
                FORCED_ACTION_PATTERNS.any { opensWith(opening, it) } ||
                (opensWithActionKeyword(opening) && namesAPhoneThing(query))
        }

        /**
         * The forced-action words that name a control or a reading of the phone itself.
         * Nothing else answers to them, so they count wherever they stand.
         */
        private val PHONE_CONTROLS = listOf(
            "weather", "flashlight", "torch", "wifi", "bluetooth", "brightness", "volume", "screenshot",
            "dnd", "hotspot"
        )

        /**
         * More things on the phone than the keyword list has, as whole words. They only
         * count together with an opening action keyword: "read my notifications", "take a
         * photo", "lock the screen", "check the battery".
         */
        private val PHONE_NOUN = Regex(
            """(?<![\p{L}\p{N}])(?:notification|photo|picture|selfie|camera|screen|phone|contact|clipboard|""" +
                """battery|app|file|message|call|text|music)s?(?![\p{L}\p{N}])""",
            RegexOption.IGNORE_CASE
        )

        private fun namesAPhoneThing(query: String): Boolean =
            PHONE_THING_KEYWORDS.any { startsAWord(query, it) } || PHONE_NOUN.containsMatchIn(query)

        // ── While the persona talks ──────────────────────────────────────────────────

        /** What may stand in front of a command when he speaks to her: a call, a please, a "can you". */
        private val ADDRESS_WORDS = listOf("hey", "oi", "ok", "okay", "please", "pls", "plz")

        /** The polite openings of a request. A question mark after one of these still ends a command. */
        private val REQUEST_OPENINGS = listOf("can you", "could you", "would you", "will you", "can u", "could u")

        private val ARTICLE = Regex("""\b(?:the|a|an|my)\s+""")

        /** The small words that lead on to who something is said to: "play with me", "search for you". */
        private val TOWARDS = setOf("to", "with", "for", "at", "on", "about")

        /**
         * What follows a word when the sentence is about the thing and not an order to
         * it: "music is too loud", "the wifi was down", "phone keeps dying". Words that
         * are also names ("will", "may") are left out, so that "call will" is still a call.
         */
        private val SAYS_SOMETHING_ABOUT_IT = setOf(
            "is", "isn't", "isnt", "are", "aren't", "arent", "was", "wasn't", "wasnt", "were", "weren't", "werent",
            "has", "hasn't", "hasnt", "had", "does", "doesn't", "doesnt", "did", "didn't", "didnt",
            "keeps", "kept", "seems", "seemed", "feels", "felt"
        )

        /** His message past any address, in lower case, and whether a "can you" stood in front of it. */
        private data class Addressed(val said: String, val asked: Boolean)

        private fun pastAddress(query: String, names: Collection<String>): Addressed {
            val openings = (ADDRESS_WORDS + REQUEST_OPENINGS + names.map { it.trim().lowercase() })
                .filter { it.isNotEmpty() }
                .sortedByDescending { it.length }
            var rest = query.trim().lowercase().replace('\u2019', '\'').trimStart { !it.isLetterOrDigit() }
            var asked = false
            while (true) {
                val opening = openings.firstOrNull { rest == it || rest.startsWith("$it ") || rest.startsWith("$it,") }
                    ?: break
                if (opening in REQUEST_OPENINGS) asked = true
                rest = rest.removePrefix(opening).trimStart { !it.isLetterOrDigit() }
            }
            return Addressed(rest, asked)
        }

        /**
         * The forced-action word or phrase [said] opens with, and what follows it, or
         * null. Articles and "my" after the first word are skipped over, so that "set an
         * alarm" opens with "set alarm" and "read my screen" with "read screen". An
         * article in front is not: "the flashlight died" is a sentence about a
         * flashlight. The longest match wins: "take me to" before any shorter word.
         */
        private fun openingOrder(said: String): Pair<String, String>? {
            val firstWordEnd = said.indexOf(' ')
            val text = if (firstWordEnd < 0) {
                said
            } else {
                said.substring(0, firstWordEnd + 1) + ARTICLE.replace(said.substring(firstWordEnd + 1), "")
            }
            val pattern = FORCED_ACTION_PATTERNS.filter { opensWith(text, it) }.maxByOrNull { it.length }
                ?: return null
            return pattern to text.substring(pattern.length)
        }

        /**
         * True when what follows an opening order shows that it was no order: it is said
         * to her or about himself ("flash me", "call you later", "play with me", "send it"),
         * or it says something about the thing ("music is too loud").
         */
        private fun turnsIntoTalk(afterOrder: String): Boolean {
            val words = WORD.findAll(afterOrder).map { it.value }.take(2).toList()
            val first = words.getOrNull(0) ?: return false
            if (first in NOT_A_CONTACT || first in SAYS_SOMETHING_ABOUT_IT) return true
            val second = words.getOrNull(1) ?: return false
            return first in TOWARDS && second in NOT_A_CONTACT
        }

        /**
         * Openings that are an order for the app only as a whole message, where they are
         * an alias ("remember this" saves what is on the screen). With more behind them
         * they ask her to remember something, and remembering is hers to do.
         */
        private val HERS_TO_DO = setOf("remember this")

        /**
         * What his message is while the persona is the one who talks. Nothing is sent
         * anywhere to find out: the words decide, here on the phone.
         *
         * With her on, a message is hers unless it is plainly for the phone, because she
         * can hand a real command on herself and a sentence taken from her cannot be
         * given back. So a message is [MessageShape.Talk] unless one of these holds:
         *
         *  - The whole message is an alias ([AliasResolver.resolveWhole]): "flashlight",
         *    "turn on the wifi", "volume 40", "read my screen". An alias inside a sentence
         *    does not count, a question is not a shortcut, and the shortcuts that answer
         *    for the app's own memory ("what do you remember about ...") never fire: a
         *    question is put to her, and she has a notebook of her own. A word that is
         *    also ordinary talk ("sleep", "light", "loud") counts only quite alone, with
         *    no address in front of it.
         *  - It follows up on the last switch ("turn it off"), except for the phrases
         *    that are said to a person ([AliasResolver.talkFollowUps]).
         *  - After an optional address (one of [names], "hey", "oi", "ok", "please", "can
         *    you" and the like, each with a comma or a space), it opens with one of the
         *    forced-action words: "open spotify", "call mom", "set an alarm for 7". It
         *    does not count when the next words turn it into talk ([turnsIntoTalk]), when
         *    it asks her to remember something ([HERS_TO_DO]), or when it ends in a
         *    question mark that no "can you" explains ("text him back?" asks her what
         *    she thinks).
         *
         * A command that sets an alarm or a timer the app can read by itself becomes a
         * shortcut, as it does without her. A question about the screen is
         * [MessageShape.ScreenTalk] when [screenshotReachesHer]: a screenshot was taken for
         * the message and the model that writes her replies is given pictures. That holds
         * for the bare question and for one with more behind it ("read my screen and tell
         * me what it says"), but not for a wish to save what is on the screen, which stays
         * the app's own action. Otherwise the app's own reader runs: as a shortcut for the
         * bare question, through the planner for a longer one.
         *
         * [multiStep] is the loop's finding that the message asks for several things. It
         * is a count of action words, so it holds the follow-up on the last switch and the
         * alarm and timer shortcuts back, which read only part of the message. It does not
         * hold a whole-message alias back: a message that is an alias and nothing else is
         * one action, however many action words it is made of ("turn on the flashlight"
         * counts three). [lastAction] and [lastParams] are the last thing that ran in
         * this chat.
         */
        internal fun shapeWhilePersonaTalks(
            query: String,
            names: Collection<String>,
            multiStep: Boolean,
            screenshotReachesHer: Boolean,
            lastAction: String? = null,
            lastParams: Map<String, String>? = null
        ): MessageShape {
            val (said, asked) = pastAddress(query, names)
            if (said.isEmpty()) return MessageShape.Talk

            if (!multiStep) {
                AliasResolver.resolveContextual(said, lastAction, lastParams, AliasResolver.talkFollowUps)
                    ?.let { return MessageShape.Shortcut(it) }
            }
            // Not behind [multiStep]: the whole message is the alias, so there is nothing
            // else in it that a shortcut could drop.
            val alias = AliasResolver.resolveWhole(query)
                ?: AliasResolver.resolveWhole(said)?.takeUnless { AliasResolver.isTalkWord(said) }
            if (alias != null) {
                val asksAboutScreen = alias.action == "ANALYZE_SCREENSHOT"
                return if (asksAboutScreen && screenshotReachesHer) MessageShape.ScreenTalk else MessageShape.Shortcut(alias)
            }

            val (order, rest) = openingOrder(said) ?: return MessageShape.Talk
            // "read my screen for me and sum it up": after a question about the screen,
            // "for me" says who it is read to. It does not turn the order into talk.
            val screenQuestion = AliasResolver.opensWithScreenQuestion(said)
            if (order in HERS_TO_DO || (turnsIntoTalk(rest) && !screenQuestion)) return MessageShape.Talk
            if (said.trimEnd().endsWith("?") && !asked) return MessageShape.Talk

            // "read my screen and tell me what it says" opens like an order, and is still
            // the question about the screen. With a screenshot she can read, she looks.
            if (screenshotReachesHer && screenQuestion && !AliasResolver.isReadAndRememberRequest(said)) {
                return MessageShape.ScreenTalk
            }

            if (!multiStep) {
                if (order == "set alarm") {
                    AliasResolver.extractAlarmTime(said)?.let { time ->
                        return MessageShape.Shortcut(
                            AliasResolver.ActionHint("SET_ALARM", mapOf("time" to time, "label" to "Alarm"))
                        )
                    }
                }
                if (order == "set timer") {
                    AliasResolver.extractTimerDuration(said)?.let { seconds ->
                        return MessageShape.Shortcut(
                            AliasResolver.ActionHint("SET_TIMER", mapOf("duration" to seconds.toString(), "label" to "Timer"))
                        )
                    }
                }
            }
            return MessageShape.Command
        }

        private val LEAD_INS = listOf(
            "please", "pls", "plz", "hey", "ok", "okay", "now", "just", "then", "and", "also", "go",
            "can you", "could you", "would you", "will you", "can u", "could u",
            "i want you to", "i need you to"
        ).sortedByDescending { it.length }

        private val VOCATIVE = Regex("""^[^\s,]{1,24},\s*""")
        private val FIRST_WORD = Regex("""^[a-z]+""")
        private val WORD = Regex("""[a-z']+""")

        /** [query] in lower case from its first real word on, past a name and any lead-ins. */
        private fun opening(query: String): String {
            var rest = query.trim().lowercase().trimStart { !it.isLetterOrDigit() }
            // "babe, lock the screen": one word and a comma in front is someone being addressed.
            rest = VOCATIVE.replaceFirst(rest, "")
            while (true) {
                val leadIn = LEAD_INS.firstOrNull { rest == it || rest.startsWith("$it ") || rest.startsWith("$it,") }
                    ?: break
                rest = rest.removePrefix(leadIn).trimStart { !it.isLetterOrDigit() }
            }
            return rest
        }

        private fun opensWithActionKeyword(opening: String): Boolean {
            val first = FIRST_WORD.find(opening)?.value ?: return false
            return first in ACTION_KEYWORDS
        }

        /**
         * True when [opening] starts with [pattern] as whole words. A longer word that
         * only begins the same way is not the command ("texture", "playing along",
         * "phone's dying"): a command is given in the bare form.
         */
        private fun opensWith(opening: String, pattern: String): Boolean {
            if (!opening.startsWith(pattern)) return false
            val next = opening.getOrNull(pattern.length) ?: return true
            return !isLatinWordChar(next) && next != '\''
        }

        /** The opening words that reach out to a person. */
        private val REACHING_OUT = setOf("call", "dial", "ring", "phone", "message", "text", "sms", "whatsapp", "send")

        /** Who such a word is followed by when it is said to her, not about a contact. */
        private val NOT_A_CONTACT = setOf("me", "us", "you", "u", "it", "myself", "yourself")

        /**
         * "call me when you wake up", "text me later", "send me a picture", "call it a
         * day": the phone cannot call or message its own owner, and nobody in his
         * contacts is called "you" or "it". That is him talking to her.
         */
        private fun isAddressedToHer(opening: String): Boolean {
            val words = WORD.findAll(opening).map { it.value }.take(2).toList()
            return words.size == 2 && words[0] in REACHING_OUT && words[1] in NOT_A_CONTACT
        }

        private val FORCED_ACTION_PATTERNS = listOf(
            "weather", "search", "search for", "google", "look up", "find",
            "call", "dial", "ring", "phone",
            "message", "text", "sms", "whatsapp", "send",
            "open", "launch",
            "navigate", "directions", "take me to",
            "play", "music", "youtube",
            "set alarm", "set timer", "set reminder",
            "screenshot", "flashlight", "torch", "flash",
            "wifi", "bluetooth", "brightness", "volume", "dnd", "hotspot",
            "news", "translate", "convert", "calculate",
            "book uber", "book ola",
            "read screen", "remember this", "save this", "save to notes", "read notes", "my notes",
            "what did i save", "what did i remember",
            "social media", "social performance", "create post", "draft post",
            "social report", "create campaign", "social inbox",
            // Commands whose keyword sits inside a longer word. Substring matching used to
            // catch them; word-start matching needs them spelled out.
            "redial", "rebook", "recalculate", "retranslate", "reconvert",
            "speakerphone", "headphone", "microphone"
        )

        /**
         * True when [query] contains a forced-action word at the START of a word.
         *
         * These words used to match anywhere, so "ring" fired inside "boring", "text" inside
         * "context" and "call" inside "basically", and ordinary conversation was sent to the
         * planner. A word start still catches every inflection ("calling", "texted",
         * "screenshots") without matching the middle of an unrelated word.
         */
        internal fun isForcedAction(query: String): Boolean =
            FORCED_ACTION_PATTERNS.any { startsAWord(query, it) }

        private fun startsAWord(query: String, pattern: String): Boolean {
            var from = 0
            while (true) {
                val index = query.indexOf(pattern, from, ignoreCase = true)
                if (index < 0) return false
                if (index == 0 || !isLatinWordChar(query[index - 1])) return true
                from = index + 1
            }
        }

        /**
         * Only Latin letters and digits join onto a keyword. Scripts written without
         * spaces put a keyword straight after their own characters ("打开wifi"), and that
         * is still the start of the word.
         */
        private fun isLatinWordChar(c: Char): Boolean =
            c.isDigit() || (c.isLetter() && Character.UnicodeScript.of(c.code) == Character.UnicodeScript.LATIN)

        private val CONDITIONAL_MARKER = Regex("""\b(if|unless|in case|when)\b""")
        private val WHEN_QUESTION = Regex("""^\s*when\s+(is|are|was|were|do|does|did|will|should|can)\b""")

        /**
         * "If it rains, text my wife …" / "… unless I'm busy": the request's action
         * depends on a condition something has to check first. A leading "when is …"
         * question asks for information and is not a condition.
         */
        fun hasConditionalMarker(query: String): Boolean {
            val lowercaseQuery = query.lowercase()
            val markers = CONDITIONAL_MARKER.findAll(lowercaseQuery).map { it.value }.toList()
            if (markers.isEmpty()) return false
            return markers.any { it != "when" } || !WHEN_QUESTION.containsMatchIn(lowercaseQuery)
        }
    }
}
