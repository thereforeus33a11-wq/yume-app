package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.OutingKind

/**
 * What she is trying to do on his phone, and whether she is getting anywhere (1.0.19). A person on a phone is after
 * something: to find a thing, to read what came in, to see what a friend posted, to watch something, to look
 * around a shop, to find out what an app can do. They scroll to look for it, and when scrolling brings nothing they
 * stop and do something else: search, change tab, open something, go back. This keeps that judgement.
 *
 * Progress is a change of place or a result: a screen opened, a tab entered, a search run, words typed, something
 * watched, a way back that changed the screen, or the words of her goal showing up on a screen for the first time.
 * A scroll that brings none of that is not progress. After [MAX_AIMLESS] of them in a row a further scroll is not
 * carried out: she is told, and she chooses again (a loop of scrolls with nothing coming of it is not a plan).
 *
 * Pure; one per outing.
 */
class PhoneGoal(words: String, private val kind: OutingKind.Kind) {

    private val wanted: Set<String> = tokens(words)

    /** Scrolls in a row that brought nothing. */
    var aimless = 0
        private set

    /** The most of her goal's words seen on one screen. */
    private var best = 0

    /** What was last gained, in plain words, or null. */
    var lastGain: String? = null
        private set

    /** How many times something was gained, and how many scrolls this outing refused her for being aimless. */
    var gains = 0
        private set

    /** How many scrolls this outing refused her for being aimless. */
    var refusals = 0
        private set

    /** Scrolls in a row with nothing coming of them after which a scroll is not made: in an outing whose point is to scroll a feed, more. */
    private val limit: Int = if (kind == OutingKind.Kind.SCROLL) MAX_AIMLESS_FEED else MAX_AIMLESS

    /** Words of her goal on [screen] now. */
    fun hits(screen: Screen?): Int {
        if (wanted.isEmpty() || screen == null) return 0
        val said = screen.nodes.joinToString(" ") { it.label.lowercase() }
        return wanted.count { it in said }
    }

    /** Whether the next [verb] is a scroll she may not make yet: [MAX_AIMLESS] in a row brought nothing. */
    fun blocks(verb: PhoneVerb): Boolean = verb is PhoneVerb.Scroll && aimless >= limit

    /** What she is told when a scroll is not carried out. */
    fun told(): String {
        refusals++
        return "you have scrolled $aimless times in a row and nothing came of it, so this scroll was not made: another one is not a plan. " +
            "decide what you came for, then do something toward it: open one of the items, search for it, go to a tab, go back, or be done."
    }

    /** Takes in what [did] came to, with [screen] as it is now. */
    fun after(did: PhoneSpace.Did, screen: Screen?) {
        val found = hits(screen)
        val gain = when {
            did.opened != null && did.moved != false -> "you opened something"
            did.tab != null && did.moved != false -> "you went to another tab"
            did.searched != null -> "you searched"
            did.typed != null -> "you typed something"
            did.watchedMillis > 0 -> "you stayed on something"
            did.back && did.moved != false -> "you went back"
            did.scrolled && found > best -> "words of what you came for are on the screen"
            else -> null
        }
        if (found > best) best = found
        when {
            gain != null -> {
                aimless = 0
                gains++
                lastGain = gain
            }
            did.scrolled -> aimless++
        }
    }

    /** The goal and the progress, for her step: facts only. */
    fun lines(): String = buildString {
        if (aimless >= 2) {
            append("you have scrolled $aimless times in a row and nothing has come of it")
            append(if (aimless >= limit) ": another scroll will not be made. " else ": ${limit - aimless} more like that and scrolling is closed to you for now. ")
            append("what are you after here? ")
        }
        lastGain?.let { append("last thing that got you somewhere: $it. ") }
        if (kind != OutingKind.Kind.WATCH && aimless == 0 && lastGain == null) append("nothing has come of this outing yet. ")
        if (isNotEmpty()) append('\n')
    }

    companion object {
        /** Scrolls in a row with nothing coming of them after which she must choose something else. */
        const val MAX_AIMLESS = 4

        /** The same in an outing she went on to scroll a feed: scrolling is what she came for, and the screen moves under each one. */
        const val MAX_AIMLESS_FEED = 10

        /** The words of a goal worth looking for on a screen: three letters or more. */
        fun tokens(words: String): Set<String> =
            words.lowercase().split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 3 }.toSet()

        /**
         * How phones work, as a person who lives on one knows it, said to her once per step in a few lines: what the
         * parts of an app are for, and how people get what they came for. App structure only.
         */
        const val HOW_APPS_WORK =
            "how phones work, as you know them: an app's bottom bar (its tabs) is its rooms: home, search or explore, something new, messages or inbox, you. " +
                "search is the fastest way to something you know the name of; scrolling a feed is for finding out what is there, and you stop when you have seen enough or found it. " +
                "a list of items opens into a page for one item: its details, its comments or replies, the profile of whoever made it; back returns you to the list where you were. " +
                "a profile shows who someone is and what they put up; a messages or inbox tab holds what people sent you, and you read a thread by opening it and reply in its box; " +
                "a shop has a search, categories, an item page with details and reviews, and a cart; a settings page lists what the app can do, which you read by opening its rows.\n"

        /** The reasons a person picks up a phone, as one line she can pick from or ignore. */
        const val WHAT_PEOPLE_DO =
            "people pick a phone up to look something up, check what came in, read and answer messages, see what the people they follow are up to, " +
                "watch something, look around a shop, or find out what an app can do. you came for something: say which, then go and do it.\n"
    }
}
