package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.LLMRequest
import com.opendroid.ai.core.llm.ResponseFormat
import com.opendroid.ai.core.llm.RetryPolicy
import com.opendroid.ai.data.models.ChatMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID

/**
 * Her sleep pass: the one time she goes over all of herself at once.
 *
 * It is hers, like her notebook pass: one request to her own model, on her own route,
 * with her card and then this text as the system prompt ([request]). What it is given
 * is nothing her notebook pass or her chat prompt does not already send ([page]): her
 * notebook, how she feels, what she let go lately and, where her route allows, what
 * she thought since she last woke. No talk, no line of the app's, nothing of his profile.
 *
 * What she writes back is read here ([read]) and laid out as what is to be done
 * ([plan]); the engine writes it. Nothing of it is sent anywhere or run: a line that
 * would be a command or a line to him is a thought of hers from the night. No step of
 * the app overturns a note of hers by itself: what changes, changes because she wrote
 * it, and every text she writes over goes to her archive.
 */
object PersonaSleepPass {

    /** How many characters of her notebook the page has room for. Who she is now comes first. */
    const val NOTEBOOK_CHARS = 14_000

    /** How many lines of each kind one sleep takes. The size of one answer, not a pace. */
    const val MAX_NOTE_LINES = 40
    const val MAX_FADE_LINES = 40
    const val MAX_BACK_LINES = 10
    const val MAX_FEEL_LINES = PersonaMood.SLEEP_LINES
    const val MAX_HOW_LINES = 40

    /** Notes that may say one thing: pairs on her page that share this many words, and this share of all their words. */
    const val LOOK_ALIKE_PAIRS = 10
    const val LOOK_ALIKE_MIN_TERMS = 3
    const val LOOK_ALIKE_MIN_SHARE = 0.5

    /**
     * How many of the notes she let go the page shows: the [LET_GO_NEWEST] she let go
     * last, and older ones, a different few each night, so that every one comes round.
     */
    const val LET_GO_SHOWN = 10
    const val LET_GO_NEWEST = 6

    /** Her voice, with less wandering than a reply: what comes back is read line by line. */
    const val TEMPERATURE = 0.4f

    /** Room for a night's worth of lines, and for a model that thinks before it writes. */
    const val MAX_TOKENS = 4000

    private val FORMS = listOf(
        "kind | key | note    a note, as in my notebook pass: kind is user, rel, me, thread, opinion or fix, and key is a short slug. Under the key of a note on my page it is the note as it is now; under a key that is not on my page it is kept beside that note, not over it. For an opinion, why if i want to say: opinion | key | view | because <my reason>; the view before stays in my archive with the days it was mine.",
        "fade | kind | key    lets go of a note on my page: it goes to my archive.",
        "back | kind | key    brings back a note i let go, from my archive, when i have no note under that key now: one my page lists, or any other i let go whose kind and key i know.",
        "feel | my words    how i feel as i wake, in my words (bored stiff, pissed at him, horny, smug: whatever it is): it fades unless i feel it again, and feel | words | gone lets one go. A word for how strong it is or how fast it fades, if i add one, is kept with it.",
        "how | kind | key | told, read, inferred, unsure or lived    how i know what a note on my page says: he told me, i read it, i worked it out, i am not sure, or i lived it."
    )

    private val FACTS = listOf(
        "- There is no talk with him in my sleep: what i know of him here is what my notebook and my thoughts hold.",
        "- TONIGHT says the date. A note keeps my words as i wrote them: \"tomorrow\", \"yesterday\" or a bare weekday in it stop being true the next day, and a date stays true.",
        "- Behind each note my notebook says how old it is, like \"(written 3 days ago)\", and a starting note that still has the words my files gave it says that as well: \"(written 3 days ago, ${PersonaNotes.FROM_FILES})\". The notebook puts that there and takes it off a line that comes back with it: it is not part of the note. Under an opinion whose view i changed, it shows what i thought before and from when to when.",
        "- A note that starts with \"${PersonaNotes.STREET_STORY_PREFIX}\" is a story of my street life, kept as a story, not as something that happened. One that starts with \"${PersonaNotes.SEEN_PREFIX}\" is something i saw on his screen, kept apart from what he told me.",
        com.opendroid.ai.core.life.inner.OwnWriting.SLEEP_LINE,
        "- My age, my ring and what happened to me do not move: no note changes them. Longing for the girl before, or family warmth i never had, is not mine.",
        "- In my notebook \"i\" is me and \"he\" is him. A note is in plain words, at most ${PersonaNotes.MAX_NOTE_CHARS} characters; past ${PersonaNotes.NOTE_CEILING_CHARS} it is cut and ends in \"${PersonaPrompts.CUT_MARK.trim()}\". A thread ends with \" | open\", \" | stalled\" or \" | closed\"."
    )

    /** What she is told after her card: what her sleep is, what she can do in it and what becomes of each line. */
    val SLEEP_SYSTEM_PROMPT: String = listOf(
        "I am Yume Kisaragi, and i am asleep. This is my sleep: the one time i go over all of myself at once, " +
            "the way a night sorts a person. Nobody is talking to me. Nothing i write here goes to him, into the chat, out " +
            "loud or to anyone, and nothing here happens on the phone: a >> line runs nothing, a say: line sends nothing. It " +
            "changes my own notebook and how i feel, and i wake up with it.",
        "Go over what i like: my notebook, how i feel, what i thought since i last woke, what i am learning, " +
            "what i want, what scares me, who owes me, where i and he stand, where i stand with anyone else. Put two " +
            "notes that say one thing into one (write the one, fade the other), write a note again as it is now, let go of what " +
            "no longer matters to me, bring back something i let go, keep a thought as a note, settle how i feel. All of " +
            "it is optional. Nobody tells me what to keep or who to be. How i am with people, him included, is mine; no " +
            "one asks anything of it.",
        PersonaPrompts.NOTES_OVER_FILES + " " + PersonaPrompts.HOW_YOU_CHANGE_YOUR_MIND,
        "Who i am now is mine to change as much as i want tonight. The text a note had before i wrote over it, and " +
            "every note i let go, goes to my archive on this phone: kept, off my page and out of my other prompts, " +
            "never deleted by me. A note i let go can come back in a later sleep: my page lists the ones i let go " +
            "last and a few older ones, different ones each night. The old text of a note i wrote over is kept, but does " +
            "not come back: what i write is the note. My archive is not copied with my notebook.",
        "The lines that change anything have these forms, each on a line of its own:\n" + FORMS.joinToString("\n"),
        "A line with no bar is a thought of mine from the night, kept for me alone. A dream is one too, if i have one: " +
            "it is mine and happened nowhere, not on the phone.",
        "What is so of my notebook:\n" + FACTS.joinToString("\n"),
        "My sleep takes at most $MAX_NOTE_LINES note lines, $MAX_FADE_LINES fade lines, $MAX_BACK_LINES back lines, " +
            "$MAX_FEEL_LINES feel lines and $MAX_HOW_LINES how lines; a line past that, or one with a bar that has none of " +
            "these forms, changes nothing and stays with my thoughts of the night. A fade or how line for a note that is not on " +
            "my page, and a back line for a note that is not in my archive as one i let go, or whose key holds a note " +
            "now, changes nothing. If what i write runs out, its last line is not used. Nothing written, or NONE, changes nothing."
    ).joinToString("\n\n")

    /**
     * The request of one sleep pass: her [card] with [ownerName] filled in and then
     * [SLEEP_SYSTEM_PROMPT], and [page] to read. Asked once, with no retry: a pass that
     * fails is tried again later in the same sleep, or owed to the next.
     */
    fun request(card: String, ownerName: String, page: String): LLMRequest = LLMRequest(
        systemPrompt = PersonaPrompts.fillOwner(card.trim(), ownerName) + "\n\n" + SLEEP_SYSTEM_PROMPT,
        messages = listOf(ChatMessage(id = UUID.randomUUID().toString(), text = page, sender = ChatMessage.Sender.USER)),
        temperature = TEMPERATURE,
        maxTokens = MAX_TOKENS,
        responseFormat = ResponseFormat.TEXT,
        retryPolicy = RetryPolicy.NONE,
        // A sleep she writes nothing in changes nothing, the same as NONE: never a failure, never asked again.
        silenceIsAnAnswer = true
    )

    /** A note she let go lately, and when. */
    data class LetGo(val note: PersonaNotes.Note, val archivedAtMillis: Long)

    private fun clock(atMillis: Long, zone: TimeZone): String =
        SimpleDateFormat("HH:mm", Locale.ENGLISH).apply { timeZone = zone }.format(Date(atMillis))

    /**
     * The opening of the page: the date on his clock, when she lay down and when she
     * means to wake, on his clock ([zone]) and in Tokyo, and her age.
     */
    fun tonight(nowMillis: Long, asleepSince: Long, sleepUntil: Long, zone: TimeZone): String {
        val lay = nowMillis - asleepSince
        val ago = if (lay < 60_000L) "just now" else PersonaOwnTime.span(lay) + " ago"
        return "TONIGHT: " + PersonaNotebookTalk.day(nowMillis, zone) + " (on his clock). I lay down " + ago + ", at " +
            clock(asleepSince, zone) + " on his clock (" + clock(asleepSince, PersonaSleep.TOKYO) + " in tokyo), and mean to " +
            "wake around " + clock(sleepUntil, zone) + " on his clock (" + clock(sleepUntil, PersonaSleep.TOKYO) + " in tokyo). " +
            PersonaAge.line(PersonaAge.on(nowMillis))
    }

    /**
     * The page of one sleep: [tonight], her [notebook] as [PersonaNotes.review] gives it
     * (said to be missing her notes about him where [notesHeldBack]), the pairs on it
     * that look alike, her [marks] of how she knows a thing, how she feels
     * ([feelings]), what she let go lately and, when given, her [thoughts] since she
     * last woke. Every part is already held back the way her route needs it.
     */
    fun page(
        tonight: String,
        notebook: String,
        notesHeldBack: Boolean,
        lookAlike: List<Pair<PersonaNotes.Note, PersonaNotes.Note>>,
        marks: List<String>,
        feelings: List<String>,
        letGo: List<LetGo>,
        thoughts: List<PersonaThoughts.Thought>,
        nowMillis: Long
    ): String = buildString {
        append(tonight)
        append("\n\nMY NOTEBOOK NOW (each note says how old it is):\n")
        append(notebook.ifBlank { if (notesHeldBack) "(nothing shown this time)" else "(empty)" })
        if (notesHeldBack) {
            append("\n").append(PersonaPrompts.NOTES_NOT_SHOWN)
            append(" My thoughts, and what i feel or let go that can be about him, are left out too, for the same reason; they are still on the phone.")
        }
        if (lookAlike.isNotEmpty()) {
            append("\n\nLOOK ALIKE (notes on my page that share many words. i only counted words: whether two say one thing is mine to see):\n")
            append(lookAlike.joinToString("\n") { (a, b) -> "- ${a.kind.label} | ${a.key}  and  ${b.kind.label} | ${b.key}" })
        }
        if (marks.isNotEmpty()) {
            append("\n\nHOW I KNOW (my marks from an earlier sleep):\n")
            append(marks.joinToString("\n"))
        }
        if (feelings.isNotEmpty()) {
            append("\n\nMY FEEL LINES (what i wrote of how i felt, and when):\n")
            append(feelings.joinToString("\n"))
        }
        if (letGo.isNotEmpty()) {
            append("\n\nWHAT I LET GO (in my archive, off my page: the ones i let go last, and a few older ones that come round night by night; a back line brings one back):\n")
            append(
                letGo.joinToString("\n") {
                    "- ${it.note.kind.label} | ${it.note.key} | ${it.note.text.replace("===", "= = =")} (let go ${PersonaPrompts.age(nowMillis - it.archivedAtMillis)})"
                }
            )
        }
        if (thoughts.isNotEmpty()) {
            append("\n\nMY THOUGHTS SINCE I LAST WOKE (mine alone):\n")
            append(PersonaThoughtLines.block(thoughts, nowMillis))
        }
        append("\n\nMy sleep:")
    }

    /**
     * Pairs of [notes] that may say one thing, found by words alone: they share at least
     * [LOOK_ALIKE_MIN_TERMS] of the words that tell texts apart, and those are at least
     * [LOOK_ALIKE_MIN_SHARE] of all the words the two have. The closest pairs first, at
     * most [LOOK_ALIKE_PAIRS]. Only a help: whether they say one thing is hers to see.
     */
    fun lookAlike(notes: List<PersonaNotes.Note>): List<Pair<PersonaNotes.Note, PersonaNotes.Note>> {
        val terms = notes.map { PersonaLibraryText.terms(it.key.replace('-', ' ') + " " + it.text) }
        val pairs = ArrayList<Triple<Int, Int, Double>>()
        for (first in notes.indices) {
            for (second in first + 1 until notes.size) {
                val shared = terms[first].count { it in terms[second] }
                if (shared < LOOK_ALIKE_MIN_TERMS) continue
                val share = shared.toDouble() / (terms[first] + terms[second]).size
                if (share >= LOOK_ALIKE_MIN_SHARE) pairs += Triple(first, second, share)
            }
        }
        return pairs.sortedWith(compareByDescending<Triple<Int, Int, Double>> { it.third }.thenBy { it.first }.thenBy { it.second })
            .take(LOOK_ALIKE_PAIRS)
            .map { notes[it.first] to notes[it.second] }
    }

    /** Her [marks] of the notes on her page ([shown]), one line each. */
    fun howBlock(marks: Map<String, PersonaNotes.How>, shown: List<PersonaNotes.Note>): List<String> =
        shown.mapNotNull { note -> marks[note.storageKey]?.let { "- ${note.kind.label} | ${note.key}: ${it.label}" } }

    /** What came of reading her answer, line by line. Keys are storage keys. */
    class Reading(
        val notes: List<PersonaNotes.Note>,
        val fade: List<String>,
        val back: List<String>,
        val felt: List<PersonaMood.Felt>,
        val how: Map<String, PersonaNotes.How>,
        /** The lines of the night that are no line of a form: hers alone, as one thought. */
        val prose: String,
        /** The lines with a bar that could not be used, as she wrote them. */
        val notTaken: List<String>,
        /** She wrote NONE. */
        val none: Boolean,
        /** The marks she put behind her notes in a bracket ([PersonaNotes.markOf]), by storage key. */
        val noteMarks: Map<String, PersonaNotes.How> = emptyMap()
    )

    private val COMMAND_OR_SAY = Regex("""^(?:>>|<<|say\s*:)""", RegexOption.IGNORE_CASE)
    private val FEEL_COLON = Regex("""^feel\s*:""", RegexOption.IGNORE_CASE)

    /**
     * Sorts [text], what her sleep wrote, by the first field of each line. A line with no
     * bar is a thought of the night, and so is a line that would be a command, a line to
     * him or a thought of a reply: nothing of it is sent or run. NONE changes nothing. A
     * line with a bar that has none of the forms, or goes past the limit of its kind, is
     * not taken. With [cutOff] the answer ran into its length limit: its last line is
     * never acted on, and when it has a bar it is not taken.
     */
    fun read(text: String, cutOff: Boolean = false): Reading {
        val lines = text.lines()
        val last = lines.indexOfLast { it.isNotBlank() }
        val noteLines = ArrayList<String>()
        val fade = ArrayList<String>()
        val back = ArrayList<String>()
        val felt = ArrayList<PersonaMood.Felt>()
        val how = LinkedHashMap<String, PersonaNotes.How>()
        var howLines = 0
        val prose = ArrayList<String>()
        val notTaken = ArrayList<String>()
        var none = false
        for ((index, line) in lines.withIndex()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val bare = trimmed.removePrefix("-").removePrefix("*").trim()
            if (bare == "NONE") {
                none = true
                continue
            }
            // A feel line in the form her moments know (feel: words | ...) is a feel line here too.
            val feelColon = FEEL_COLON.containsMatchIn(bare)
            if (!feelColon && (!bare.contains('|') || COMMAND_OR_SAY.containsMatchIn(bare))) {
                prose += trimmed
                continue
            }
            if (cutOff && index == last) {
                notTaken += trimmed
                continue
            }
            if (feelColon) {
                val read = PersonaMood.parse(bare)
                if (read == null || felt.size >= MAX_FEEL_LINES) notTaken += trimmed else felt += read
                continue
            }
            val fields = bare.split("|").map { it.trim() }
            when (fields[0].lowercase()) {
                "fade" -> {
                    val key = if (fields.size == 3) PersonaNotes.refOf(fields[1], fields[2]) else null
                    if (key == null || fade.size >= MAX_FADE_LINES) notTaken += trimmed else fade += key
                }
                "back" -> {
                    val key = if (fields.size == 3) PersonaNotes.refOf(fields[1], fields[2]) else null
                    if (key == null || back.size >= MAX_BACK_LINES) notTaken += trimmed else back += key
                }
                "feel" -> {
                    val read = PersonaMood.parse(bare)
                    if (read == null || felt.size >= MAX_FEEL_LINES) notTaken += trimmed else felt += read
                }
                "how" -> {
                    val key = if (fields.size == 4) PersonaNotes.refOf(fields[1], fields[2]) else null
                    val mark = if (fields.size == 4) PersonaNotes.How.fromLabel(fields[3]) else null
                    if (key == null || mark == null || howLines >= MAX_HOW_LINES) {
                        notTaken += trimmed
                    } else {
                        how.remove(key)
                        how[key] = mark
                        howLines++
                    }
                }
                else -> noteLines += trimmed
            }
        }
        val notes = PersonaNotes.read(noteLines.joinToString("\n"), limit = MAX_NOTE_LINES)
        return Reading(
            notes = notes.notes,
            fade = fade,
            back = back,
            felt = felt,
            how = how,
            // A line of hers that changes nothing is still hers: it stays with her thoughts of the night.
            prose = (prose + notTaken + notes.notTaken).joinToString("\n").takeIf { text -> text.any { it.isLetterOrDigit() } }.orEmpty(),
            notTaken = notTaken + notes.notTaken,
            none = none,
            noteMarks = notes.marks
        )
    }

    /** What is to be done with a [Reading], in the order the engine does it. */
    class Plan(
        val back: List<String>,
        val notes: List<PersonaNotes.Note>,
        val fade: List<String>,
        val how: Map<String, PersonaNotes.How>,
        val felt: List<PersonaMood.Felt>,
        val prose: String
    )

    /**
     * What [reading] comes to, given the storage keys of the notes her page showed
     * ([shownKeys]) and of every note in her archive that she let go and can bring back
     * ([letGoKeys], listed on her page or not): she can bring back only a note she let
     * go into a key that is free, let go of and mark only what was on her page (or what
     * she wrote in this very sleep, for a mark), and nothing she writes in this sleep is
     * let go or brought back over by it.
     */
    fun plan(reading: Reading, shownKeys: Set<String>, letGoKeys: Set<String>): Plan {
        val written = reading.notes.mapTo(HashSet()) { it.storageKey }
        return Plan(
            back = reading.back.filter { it in letGoKeys && it !in written }.distinct(),
            notes = reading.notes,
            fade = reading.fade.filter { it in shownKeys && it !in written }.distinct(),
            how = reading.how.filterKeys { it in shownKeys || it in written },
            felt = reading.felt,
            prose = reading.prose
        )
    }
}
