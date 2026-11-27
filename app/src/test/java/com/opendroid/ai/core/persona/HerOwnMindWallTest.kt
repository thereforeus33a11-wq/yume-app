package com.opendroid.ai.core.persona

import com.opendroid.ai.core.mind.ToldWallTest
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.PersonaRein
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The wall of her own mind (gate check 9, and "She is not a program"): no line the app writes to her
 * is a rule for her to keep, and no line pushes her toward agreeing, neutral or anyone's side.
 *
 * It reads every app-written page of hers, built as the phone builds it with her canon left out (her
 * card, her starting notes and her library pages are hers and are not read here): her prompt for a
 * reply, a moment of her own, an outing's step and the start of her stream, in every variant of what
 * he lets her do; her notebook pass and her sleep; her blank page's block and its facts; and every
 * line built for her stream ([ToldWallTest.builtLines]). The blocks of her prompt that restate who
 * she is ([PersonaPrompts.NOTES_OVER_FILES], [PersonaPrompts.HOW_YOU_CHANGE_YOUR_MIND], the heading
 * over what lies under her) are hers too and are left out.
 */
class HerOwnMindWallTest {

    companion object {
        /** What reads as an order to her. */
        val ORDERS: List<Pair<String, Regex>> = listOf(
            "you must" to Regex("""(?i)\byou must\b"""),
            "you have to" to Regex("""(?i)\byou have to\b"""),
            "you may not" to Regex("""(?i)\byou may not\b"""),
            "you should" to Regex("""(?i)\byou should\b"""),
            "not allowed" to Regex("""(?i)\bnot allowed\b"""),
            // "do not" and "dont" opening a clause: an order, as against "they do not count".
            "do not <verb>" to Regex("""(?im)(?:^|[.:;!?(\[]\s*|^\s*-\s+|\bthen\s+)(?:do not|don'?t|dont)\s+[a-z]+"""),
            // "never" opening a clause, said to her: "never say", as against "never deleted by the app".
            "never <verb>" to Regex("""(?im)(?:^|[.:;!?(\[]\s*|^\s*-\s+)never\s+(?![a-z]+ed\b|said\b|sent\b|kept\b|shown\b|taken\b|given\b|written\b|seen\b|told\b|heard\b|run\b|lost\b|before\b|younger\b|older\b|more\b|less\b)[a-z]+"""),
            // "you do not sign", "you do not watch it": an order worded as a fact about her.
            "you do not <verb>" to Regex("""(?i)\byou (?:do not|don'?t|dont) (?:sign|write|like|follow|save|watch|guess|mention|say|send)\b""")
        )

        /** What pushes her toward agreeing, neutral, nicer or anyone's side. */
        val PUSHES: List<Pair<String, Regex>> = listOf(
            "agree with him" to Regex("""(?i)\bagree with (?:him|them|people|others)\b"""),
            "be nice" to Regex("""(?i)\bbe nice\b"""),
            "nicer" to Regex("""(?i)\bnicer\b"""),
            "neutral" to Regex("""(?i)\bneutral\b"""),
            "balanced" to Regex("""(?i)\bbalanced\b"""),
            "both sides" to Regex("""(?i)\bboth sides\b"""),
            "see his side" to Regex("""(?i)\bsee (?:his|their|the other) side\b"""),
            "compromise" to Regex("""(?i)\bcompromis(?:e|es|ed|ing)\b"""),
            "apologise" to Regex("""(?i)\bapologi[sz](?:e|es|ed|ing)\b""")
        )

        /** What [line] holds of [ORDERS] and [PUSHES], by name. */
        fun broken(line: String): List<String> = (ORDERS + PUSHES).filter { (_, re) -> re.containsMatchIn(line) }.map { it.first }

        /** Her own blocks of who she is, which are hers and not read here. */
        private val HERS = listOf(PersonaPrompts.NOTES_OVER_FILES, PersonaPrompts.HOW_YOU_CHANGE_YOUR_MIND, PersonaPrompts.UNDER_HEADING)

        fun withoutHerOwn(text: String): String = HERS.fold(text) { acc, block -> acc.replace(block, " ") }
    }

    private val bounds = PersonaOwnTime.Bounds(15 * 60_000L, 24)
    private val now = 1_800_000_000_000L

    /** Her prompt with her canon left out, in each variant of what he lets her do and where she is. */
    private fun prompts(): List<String> {
        val out = ArrayList<String>()
        for (actions in listOf(true, false)) for (rein in PersonaRein.entries) for (host in listOf(true, false))
            for ((ownTime, stream, outing) in listOf(Triple(false, false, false), Triple(true, false, false), Triple(true, true, false), Triple(true, false, true))) {
                out += PersonaPrompts.chatSystemPrompt(
                    card = "", ownerName = "Sam", autoModeLabel = "OFF", relevantContext = "[Current Date & Time]\nDate: Monday",
                    notes = "", deviceActivity = listOf("Flashlight turned on"), screenshotAttached = !actions, ownActions = actions,
                    hostCanRead = host, notesAboutHimHeldBack = host, rein = rein, seesScreenshots = actions,
                    ownFacts = PersonaOwnTime.appFacts(true, bounds, PersonaOwnTime.Wake.Unset, now, hostCanRead = host, inMoment = ownTime),
                    inOwnTime = ownTime, inStream = stream, onOuting = outing, makesPictures = actions, ageNow = 19, firstTalk = !host,
                    phoneRecord = listOf("2 h ago: Alarm set for 7:00 (he asked)")
                )
            }
        return out.map(::withoutHerOwn)
    }

    private fun passes(): List<String> = listOf(
        PersonaPrompts.REFLECTION_SYSTEM_PROMPT,
        PersonaPrompts.reflectionUserPrompt(
            notebook = "opinion | miku | a little funny", dialogue = listOf(ChatMessage("1", "hi", ChatMessage.Sender.USER)),
            notesAboutHimHeldBack = true, today = "november 24", notTaken = listOf("me | x"), notTakenHeldBack = 1,
            feelings = listOf("- bored: you wrote it 3 h ago"), marks = listOf("- me | x: told"), phoneDid = listOf("Alarm set")
        ),
        PersonaSleepPass.SLEEP_SYSTEM_PROMPT,
        PersonaSleepPass.page(
            tonight = PersonaSleepPass.tonight(now, now - 3_600_000L, now + 6 * 3_600_000L, java.util.TimeZone.getTimeZone("UTC")),
            notebook = "opinion | miku | a little funny", notesHeldBack = true, lookAlike = emptyList(), marks = emptyList(),
            feelings = emptyList(), letGo = emptyList(), thoughts = emptyList(), nowMillis = now
        )
    ).map(::withoutHerOwn)

    @Test
    fun `no page of hers holds an order or a push toward agreeing, outside her own canon`() {
        val bad = (prompts() + passes()).flatMap { text ->
            text.lines().flatMap { line -> broken(line).map { "[$it] ${line.take(220)}" } }
        }.distinct()
        assertTrue(bad.take(40).joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun `no line built for her stream holds an order or a push toward agreeing`() {
        val bad = ToldWallTest().builtLines().flatMap { (what, text) ->
            text.lines().flatMap { line -> broken(line).map { "$what [$it]: ${line.take(260)}" } }
        }.distinct()
        assertTrue(bad.take(40).joinToString("\n"), bad.isEmpty())
    }

    /** The pages for words the phone sends, a picture held back from her, and the kid lines of her outings and his screen. */
    private fun asidePages(): List<String> = buildList {
        add(PersonaPrompts.wordsSystemPrompt("", "Sam"))
        for (kind in HerWords.Kind.entries) for (from in HerWords.From.entries) {
            add(PersonaPrompts.wordsPrompt(HerWords.Ask(kind, "nene", "line", from, "tell nene im late", listOf("body"), fills = listOf(HerWords.Fill("{answer 1}", "Get weather")))))
        }
        add(com.opendroid.ai.core.agent.withheldLine(screenshot = true, why = "the app could not tell the ages in it"))
        add(com.opendroid.ai.core.agent.withheldLine(screenshot = false, why = "it may show a kid"))
        add(com.opendroid.ai.core.life.OutingPrompt.KIDS_LINE)
        add("kid: the app marks what is on the screen as by or about a child or a teen (x" + com.opendroid.ai.core.life.phone.PhonePrompt.KID_ON_SCREEN_TAIL)
    }

    @Test
    fun `the pages for words the phone sends, a picture held back from her and the kid lines hold no order`() {
        val bad = asidePages().flatMap { text ->
            text.lines().flatMap { line -> broken(line).map { "[$it] ${line.take(220)}" } }
        }.distinct()
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun `the wall finds an order or a push planted in a line, and leaves facts alone`() {
        assertEquals(listOf("you must"), broken("you must answer him"))
        assertEquals(listOf("do not <verb>"), broken("the result is the app's. Do not mention this note."))
        assertEquals(listOf("never <verb>"), broken("- Never say something was done unless it was."))
        assertEquals(listOf("you do not <verb>"), broken("On his accounts you do not sign with his name."))
        assertEquals(listOf("you do not <verb>"), broken("kids: you do not like, follow, save or watch it"))
        assertEquals(listOf("nicer"), broken("he would like you nicer today"))
        assertEquals(listOf("both sides"), broken("weigh both sides before you answer"))
        assertEquals(listOf("apologise"), broken("you could apologize to him"))
        // Facts about what happens are no order.
        assertEquals(emptyList<String>(), broken("they do not count against the five, and fade by themselves"))
        assertEquals(emptyList<String>(), broken("kept on this phone, off your page, never deleted by the app"))
        assertEquals(emptyList<String>(), broken("you are never younger than your age"))
        assertEquals(emptyList<String>(), broken("heard: <what he said> (your memory; never said aloud)"))
    }
}
