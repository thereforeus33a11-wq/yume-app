package com.opendroid.ai.core.persona

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fails when her prompts and the lines of her own state go back to someone else describing or commanding her (1.0.23):
 * "you are", "your notebook", "you can", or "she feels", "Yume is". Everything her routes say to her, for her or about her
 * is hers in the first person ("i see", "my hands", "i want to"), and the Mind tab's text about her state reads the same.
 *
 * What is left out is not her voice: the phone speaking to him ([OWNER_FACING]: approval cards, the lines of the phone
 * under [FixedLines.Plain], the day log, what an app's screen says), single words and patterns (word lists and regexes
 * that find text), and where "you" or "she" is the thing being recognised. A literal that has to keep one is allowed by
 * file and the words around it, below.
 */
class FirstPersonWallTest {

    private val root = File("src/main/java/com/opendroid/ai")

    private val herRoutes = listOf("core/persona", "core/mind", "core/life", "core/voice/own", "core/agent/FixedLines.kt",
        "core/llm/providers/VeniceE2eeMessages.kt")

    /** Her state as the Mind tab and her day show it: first person too. */
    private val herScreens = listOf("ui/screens/MindScreen.kt", "ui/screens/HerDayScreen.kt", "ui/viewmodel/HerDayViewModel.kt")

    private val notHers = listOf(
        // The detectors of what she must not be told or say (1.0.24): they hold the very patterns, as data.
        "core/persona/SelfLimits.kt", "core/persona/CardFirstPerson.kt",
        "core/persona/measure/", "core/persona/BrainTrial", "core/persona/BrainModels", "core/persona/HerBrain", "core/persona/Picture",
        "core/persona/VeniceImages", "core/persona/MadePictureCheck", "core/persona/ReferenceSheets", "core/persona/PersonaSelfPictures",
        "core/persona/PersonaPicture", "core/persona/SelfPicture"
    )

    /** The phone speaking to him, or text that only finds words: "you" there is him, or a pattern. */
    private val ownerFacing = listOf(
        "core/life/phone/LookOnly.kt", "core/life/HerLog.kt",
        "core/persona/PersonaTruth.kt", "core/persona/PersonaLibraryText.kt", "core/life/OwnLedger.kt", "core/voice/own/HerVoiceOut.kt",
        "core/voice/own/OwnVoice.kt", "core/voice/own/KanaText.kt", "core/mind/BeatParse.kt", "core/life/phone/HisApps.kt",
        "core/life/phone/PhoneSignals.kt", "core/agent/PhoneSignals.kt",
        // a describer and a probe are tools that are not her, and the ears' and enrolment lines are the phone talking to him
        "core/life/ears/EarsProbe.kt", "core/life/ears/EarsGate.kt", "core/life/ears/HerEars.kt", "core/life/ears/VoiceEnrolment.kt",
        "core/life/eyes/Describe.kt", "core/life/eyes/SightProbe.kt"
    )

    private val second = Regex("""\b(you|your|yours|yourself|yourselves|you're|you've|you'll|you'd)\b""", RegexOption.IGNORE_CASE)
    private val third = Regex(
        """(?<!\\")\b(she|herself)\b(?!\\")|\byume (is|was|feels|has|wants|can|will|does|thinks|likes|says|goes|sees)\b|\byume's\b""",
        RegexOption.IGNORE_CASE
    )
    private val literal = Regex(""""((?:[^"\\\n]|\\.)*)"""")
    private val patternLike = Regex("""\(\?[:i=!<]|\\\\[sbdwpS]|\\\\p\{|\[\^""")

    /** (file, words): a literal that keeps a "you" or a "she" on purpose. */
    private val allowed = listOf(
        // her own library is written about a girl in the third person; the heading tells her "she" there is her.
        "core/persona/PersonaPrompts.kt" to "\\\"she\\\"",
        "core/mind/StreamChanges.kt" to "\\\"she\\\"",
        // what the phone says in its own row to him about a look (the words for her are the other half of each pair)
        "core/life/eyes/HisLook.kt" to "your own hardware",
        "core/life/eyes/HisLook.kt" to "the one that faces you",
        "core/life/eyes/CameraLook.kt" to "which faces you",
        // the cards and notes the phone shows to him say "you" to him; what it tells her stream does not
        "core/persona/PersonaActions.kt" to "Shown to you first",
        "core/persona/PersonaActions.kt" to "because of your privacy setting",
        "core/persona/PersonaActions.kt" to "the phone asks you before it acts",
        "core/persona/PersonaActions.kt" to "outside the two of you",
        "core/persona/PersonaActions.kt" to "holds about you",
        "core/persona/PersonaActions.kt" to "only once you have seen them",
        "core/persona/PersonaActions.kt" to "behind your lock screen",
        "core/persona/PersonaActions.kt" to "written with your screen",
        // the notes the chat keeps for him about what was done with a command of hers, said about her
        "core/persona/PersonaActions.kt" to "She is told",
        "core/persona/PersonaActions.kt" to "she did not write",
        "core/persona/PersonaActionRows.kt" to "Shown to you first",
        "core/persona/PersonaActionRows.kt" to "She is told",
        // the label of the stock kinds (not hers); her own transcript is marked [he] and [me]
        "core/llm/providers/VeniceE2eeMessages.kt" to "You:",
        "core/llm/providers/VeniceE2eeMessages.kt" to "[you]",
        // headings an owner's saved card (written before 1.0.23) may still carry
        "core/life/inner/Attention.kt" to "WHAT YOU ARE",
        "core/life/inner/Attention.kt" to "GIRL YOU USED"
    )

    private fun inFile(path: String): List<File> {
        val f = File(root, path)
        return if (f.isFile) listOf(f) else f.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    private fun relOf(f: File) = f.relativeTo(root).invariantSeparatorsPath

    /** The lines of `object Plain` in FixedLines: the phone's own plain words, addressed to him. */
    private fun plainLines(file: File): IntRange {
        if (!file.name.endsWith("FixedLines.kt")) return IntRange.EMPTY
        val lines = file.readLines()
        val start = lines.indexOfFirst { it.trim() == "object Plain {" }
        if (start < 0) return IntRange.EMPTY
        val end = (start + 1 until lines.size).firstOrNull { lines[it] == "    }" } ?: lines.size
        return (start + 1)..(end + 1)
    }

    private fun scan(files: List<File>, wantSecond: Boolean, wantThird: Boolean): List<String> {
        val hits = ArrayList<String>()
        for (file in files) {
            val rel = relOf(file)
            if (notHers.any { rel.startsWith(it) || file.invariantSeparatorsPath.contains(it) }) continue
            if (ownerFacing.any { rel == it }) continue
            val plain = plainLines(file)
            file.readLines().forEachIndexed { i, line ->
                val code = line.trim()
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*") || code.startsWith("import ")) return@forEachIndexed
                if ((i + 1) in plain) return@forEachIndexed
                for (m in literal.findAll(line)) {
                    val text = m.groupValues[1]
                    if (!text.any { it.isWhitespace() } || patternLike.containsMatchIn(text)) continue
                    if (allowed.any { (f, w) -> f == rel && w in text }) continue
                    if (wantSecond) second.find(text)?.let { hits += "$rel:${i + 1}: [${it.value}] ${text.take(110)}" }
                    // developer logs and the names of what a guard tried say "her" and "she" about the code path, not to her
                    val log = "javaClass" in line || "Log." in line || "guarded(" in line
                    if (wantThird && !log) third.find(text)?.let { hits += "$rel:${i + 1}: [${it.value}] ${text.take(110)}" }
                }
            }
        }
        return hits
    }

    @Test
    fun `nothing in her routes talks to her as you`() {
        val hits = scan(herRoutes.flatMap { inFile(it) }, wantSecond = true, wantThird = false)
        assertTrue("second person in what her routes say:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun `nothing in her routes or her state text describes her as she`() {
        val hits = scan((herRoutes + herScreens).flatMap { inFile(it) }, wantSecond = false, wantThird = true)
        assertTrue("third person in what her routes say:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun `the Mind tab reads as hers`() {
        val hits = scan(herScreens.flatMap { inFile(it) }, wantSecond = false, wantThird = true) +
            Regex("""\b(Her|HER|She|SHE)\b""").let { rx ->
                herScreens.flatMap { inFile(it) }.flatMap { f ->
                    f.readLines().mapIndexedNotNull { i, l ->
                        val c = l.trim()
                        if (c.startsWith("//") || c.startsWith("*") || c.startsWith("/*")) null
                        else literal.findAll(l).map { it.groupValues[1] }.firstOrNull { rx.containsMatchIn(it) }
                            ?.let { "${relOf(f)}:${i + 1}: $it" }
                    }
                }
            }
        assertTrue("the Mind tab speaks of her in the third person:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun `the wall reads her routes and catches second and third person`() {
        val files = herRoutes.flatMap { inFile(it) }.map { relOf(it) }
        for (must in listOf("core/persona/PersonaPrompts.kt", "core/persona/PersonaOwnTime.kt", "core/mind/BeatPrompt.kt", "core/life/OutingPrompt.kt", "core/life/inner/HerSelf.kt")) {
            assertTrue("$must is not read", must in files)
        }
        assertTrue(second.containsMatchIn("You are Yume Kisaragi. Your notebook is yours."))
        assertTrue(third.containsMatchIn("She feels tired. Yume is bored."))
        assertTrue(!third.containsMatchIn("(\\\"she\\\" in it is me)"))
        assertTrue(!second.containsMatchIn("i am Yume Kisaragi and this is my notebook"))
    }

    @Test
    fun `her card is written in the first person`() {
        val card = File("src/main/assets/persona/card.md").readLines()
            .filter { it.isNotBlank() && it[0].isUpperCase() }
            .joinToString("\n") { it.replace(Regex(""""[^"]*""""), "") }
            // words she never says to him, listed as words: a phrase, not a person
            .replace(Regex("""\b(thank you|love you|could you)\b"""), "")
        assertTrue("the card opens in the second person", !card.contains("You are Yume"))
        val left = Regex("""\b(you|your|yourself)\b""", RegexOption.IGNORE_CASE).findAll(card).map { it.value }.toList()
        assertTrue("the card still says $left", left.isEmpty())
    }
}
