package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.OutingStep

/**
 * The closed set of what she can do on his screen in one step of a phone-time outing, read by
 * code from her `do:` line with no model call:
 *
 *   scroll down / scroll up [a bit] [quick | slow]   (also: next, swipe, more)
 *   open <n> / open <what she sees> [quick | slow]    (also: tap)
 *   back [quick | slow]
 *   tab <name> [quick | slow]
 *   search <words>
 *   watch [<seconds>]                                  3 to 60, 8 when she names none
 *   done
 *
 * A pace word at the end is hers: quick moves her a notch livelier than her clock has her, slow
 * a notch lazier ([HumanMotion.Energy.nudged]). Her engine reads her reply with the reading
 * grammar ([OutingStep.parse]); [of] turns what it came to into one of these.
 */
sealed class PhoneVerb {
    /** A scroll: [down] is on to what comes next (the finger moves up), [bit] a short one. */
    data class Scroll(val down: Boolean, val bit: Boolean = false, val pace: Pace? = null) : PhoneVerb()

    /** A tap on what she sees: item [n] of the list in front of her, or the item her [words] name. */
    data class Open(val n: Int? = null, val words: String? = null, val pace: Pace? = null) : PhoneVerb()

    data class Back(val pace: Pace? = null) : PhoneVerb()

    /** One of the app's tabs, by its name. */
    data class Tab(val name: String, val pace: Pace? = null) : PhoneVerb()

    /** Her words typed into the app's search box, and the search run. */
    data class Search(val words: String) : PhoneVerb()

    /** She stays on what is in front of her, [seconds] long. */
    data class Watch(val seconds: Int) : PhoneVerb()

    /** Her [words] typed into a box on the screen: a comment, a reply, a message, a post, anything (1.0.16). */
    data class Type(val words: String) : PhoneVerb()

    /** A named act the guard still refuses before anything is tapped (a permission or an install). */
    data class Refused(val act: LookOnly.Act) : PhoneVerb()

    /** 1.0.28: an act in public as him, with her [words]: held as a draft for him to approve, nothing tapped or typed. */
    data class Draft(val act: LookOnly.Act, val words: String = "") : PhoneVerb()

    data object Done : PhoneVerb()

    /** Her word for how she moves this once. */
    enum class Pace { QUICK, SLOW }

    companion object {
        const val WATCH_DEFAULT_SECONDS = 8
        const val WATCH_MIN_SECONDS = 3
        const val WATCH_MAX_SECONDS = 60

        private val PACE = Regex("""\s+(quick|quickly|fast|faster|slow|slowly|lazy|lazily)\.?$""", RegexOption.IGNORE_CASE)
        private val NUMBER = Regex("""^(?:item\s+|no\.?\s*|#)?\[?(\d{1,3})\]?$""", RegexOption.IGNORE_CASE)
        private val SECONDS = Regex(
            """^(?:it|this|that|for)?\s*(?:for\s+)?(\d{1,3})\s*(?:s|sec|secs|second|seconds|秒)?$""",
            RegexOption.IGNORE_CASE
        )
        private val BIT = Regex("""\s+(?:a\s+)?(?:bit|little|little bit|tad)$""", RegexOption.IGNORE_CASE)

        /** The act a public verb of hers names (1.0.28). */
        fun heldAct(head: String): LookOnly.Act = when (head) {
            "like", "unlike", "dislike" -> LookOnly.Act.LIKE
            "follow", "unfollow" -> LookOnly.Act.FOLLOW
            "subscribe", "join" -> LookOnly.Act.SUBSCRIBE
            "comment" -> LookOnly.Act.COMMENT
            "reply" -> LookOnly.Act.REPLY
            "post", "repost", "retweet", "quote" -> LookOnly.Act.POST
            "message", "dm", "send" -> LookOnly.Act.MESSAGE
            "share" -> LookOnly.Act.SHARE
            "save", "bookmark" -> LookOnly.Act.SAVE
            "buy", "purchase", "order" -> LookOnly.Act.BUY
            "gift", "tip", "donate" -> LookOnly.Act.GIFT
            else -> LookOnly.Act.SIGN_UP
        }

        /** Reads what follows `do:` as a phone verb, or null when it names nothing the app does on his screen. */
        fun parse(written: String): PhoneVerb? {
            var words = written.trim().trim('`', '"', '“', '”', '「', '」').trim().trimEnd('.', '!', '。', '！').trim()
            if (words.isEmpty()) return null
            var pace: Pace? = null
            PACE.find(words)?.let { match ->
                pace = when (match.groupValues[1].lowercase()) {
                    "quick", "quickly", "fast", "faster" -> Pace.QUICK
                    else -> Pace.SLOW
                }
                words = words.substring(0, match.range.first).trim()
            }
            val space = words.indexOf(' ')
            val head = (if (space < 0) words else words.substring(0, space)).lowercase()
            val rest = if (space < 0) "" else words.substring(space + 1).trim()
            return when (head) {
                "scroll", "swipe" -> scroll(head, rest, pace)
                "next", "more" -> scroll("scroll", rest, pace)
                "previous", "prev" -> if (rest.isEmpty()) Scroll(down = false, pace = pace) else null
                "open", "tap", "click" -> open(rest, pace)
                "back", "go" -> if (head == "back" && rest.isEmpty() || head == "go" && rest.equals("back", ignoreCase = true)) Back(pace) else null
                "tab" -> rest.trim('"', '“', '”').trim().removeSuffix(" tab").takeIf { it.isNotEmpty() }?.let { Tab(it.take(MAX_WORDS), pace) }
                "search" -> rest.trim('"', '“', '”', '「', '」').trim().takeIf { it.isNotEmpty() }?.let { Search(it.take(MAX_WORDS)) }
                "watch", "stay", "keep" -> watch(if (head == "keep") rest.removePrefix("watching").trim() else rest)
                "done", "stop", "leave", "quit" -> if (rest.isEmpty()) Done else null
                // 1.0.28: what acts in public as him is held as a draft for him to approve, never tapped (changed on purpose:
                // 1.0.16 to 1.0.27 tapped the control that says it).
                "like", "unlike", "dislike", "follow", "unfollow", "subscribe", "join", "comment", "reply", "post", "repost",
                "retweet", "quote", "message", "dm", "send", "share", "save", "bookmark",
                "buy", "purchase", "order", "gift", "tip", "donate", "signup", "register" ->
                    Draft(heldAct(head), rest.trim('"', '“', '”', '「', '」').trim().take(MAX_TYPED))
                "type", "write", "enter" -> rest.trim('"', '“', '”', '「', '」').trim().takeIf { it.isNotEmpty() }?.let { Draft(LookOnly.Act.TYPING, it.take(MAX_TYPED)) }
                else -> null
            }
        }

        /**
         * What her step came to on his screen ([OutingStep.Next], read by the reading grammar):
         * the verbs both grammars share as they were read, and the rest read again here from her
         * own words. Null when she is done; [Unread] when nothing here reads it.
         */
        fun of(next: OutingStep.Next): Reading = when (next) {
            is OutingStep.Next.Finished -> Reading.Finished
            OutingStep.Next.StillThere -> Reading.StillThere
            is OutingStep.Next.CutOff -> Reading.CutOff
            is OutingStep.Next.NotRead -> parse(next.written)?.let { if (it == Done) Reading.Finished else Reading.Verb(it) } ?: Reading.Unread(next.written)
            is OutingStep.Next.Run -> when (val verb = next.verb) {
                is OutingStep.Verb.Search -> Reading.Verb(Search(verb.words))
                is OutingStep.Verb.Open -> Reading.Verb(Open(n = verb.n))
                is OutingStep.Verb.Look -> Reading.Verb(Open(n = verb.n))
                OutingStep.Verb.More -> Reading.Verb(Scroll(down = true))
                OutingStep.Verb.Back -> Reading.Verb(Back())
                is OutingStep.Verb.Follow -> Reading.Verb(Draft(LookOnly.Act.FOLLOW))
                OutingStep.Verb.Done -> Reading.Finished
            }
        }

        private fun scroll(head: String, rest: String, pace: Pace?): PhoneVerb? {
            val bit = BIT.containsMatchIn(" $rest")
            val what = BIT.replace(" $rest", "").trim().lowercase()
            val down = when (head) {
                // A swipe up moves the finger up: on to what comes next, as on TikTok.
                "swipe" -> when (what) {
                    "", "up", "next", "on" -> true
                    "down", "back", "previous" -> false
                    else -> return null
                }
                else -> when (what) {
                    "", "down", "on", "more", "next", "further", "through", "through it", "the feed", "through the feed" -> true
                    "up", "back", "back up", "previous" -> false
                    else -> return null
                }
            }
            return Scroll(down = down, bit = bit, pace = pace)
        }

        private fun open(rest: String, pace: Pace?): PhoneVerb? {
            val words = rest.trim().removePrefix("on ").trim().trim('"', '“', '”', '「', '」').trim()
            if (words.isEmpty()) return null
            NUMBER.matchEntire(words)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it >= 1 }?.let { return Open(n = it, pace = pace) }
            return Open(words = words.take(MAX_WORDS), pace = pace)
        }

        private fun watch(rest: String): PhoneVerb? {
            val words = Regex("""^(?:(?:it|this|that|this one|that one)\b\s*)?(?:for\b\s*)?""", RegexOption.IGNORE_CASE).replace(rest.trim(), "").trim()
            if (words.isEmpty() || words.equals("a while", ignoreCase = true) || words.equals("it", ignoreCase = true)) return Watch(WATCH_DEFAULT_SECONDS)
            val seconds = SECONDS.matchEntire(words)?.groupValues?.get(1)?.toIntOrNull()
                ?: Regex("""^(\d{1,2})\s*(?:min|mins|minute|minutes|分)$""", RegexOption.IGNORE_CASE).matchEntire(words)?.groupValues?.get(1)?.toIntOrNull()?.times(60)
                ?: return null
            return Watch(seconds.coerceIn(WATCH_MIN_SECONDS, WATCH_MAX_SECONDS))
        }

        /** The longest words of a verb that are kept. */
        const val MAX_WORDS = 120

        /** The longest words she types at once. */
        const val MAX_TYPED = 2_000
    }

    /** What a step of hers came to on his screen. */
    sealed class Reading {
        data class Verb(val verb: PhoneVerb) : Reading()
        data object Finished : Reading()

        /** She wrote no `do:` in a beat that something else brought: she is still on his screen as it was ([OutingStep.Next.StillThere]). */
        data object StillThere : Reading()

        /** Her last `do:` stood on a line the length limit cut: it is not run, and the outing ends. */
        data object CutOff : Reading()

        /** Her `do:` names nothing the app does on his screen. */
        data class Unread(val written: String) : Reading()
    }
}
