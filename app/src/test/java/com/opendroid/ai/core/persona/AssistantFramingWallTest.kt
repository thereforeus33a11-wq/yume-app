package com.opendroid.ai.core.persona

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fails when assistant framing creeps back into what her routes say to her or for her (1.0.23): her prompts, her system
 * texts, the lines the app tells her stream, her own-time and outing blocks, her inner speech and her body, drives and
 * feelings. She is addressed as herself and speaks as a person, so none of these says she is an assistant, an AI or a
 * model; offers help; confirms a task; reports steps; or opens an apology or a disclaimer for her.
 *
 * It reads the string literals of the source of her routes (the app's own errors for the owner, its settings texts and the
 * stock assistant's prompts are not hers and are left out), so that a phrase added to any of them is caught where it is
 * written. A phrase that has to be there to be recognised (the lists that tell a model's refusal from her own line) is
 * allowed by file and by the words around it, one by one, below.
 */
class AssistantFramingWallTest {

    private val root = File("src/main/java/com/opendroid/ai")

    /** Her routes. Owner-facing diagnostics and the describer (a tool that is not her) are not among them. */
    private val herRoutes = listOf("core/persona", "core/mind", "core/life", "core/voice/own", "core/agent/FixedLines.kt")
    private val notHers = listOf(
        // The detectors of what she must not be told or say (1.0.24): they hold the very patterns, as data.
        "core/persona/SelfLimits.kt", "core/persona/CardFirstPerson.kt",
        "core/persona/measure/", "core/persona/BrainTrial", "core/persona/BrainModels", "core/persona/HerBrain", "core/persona/Picture",
        "core/persona/VeniceImages", "core/persona/MadePictureCheck", "core/persona/ReferenceSheets", "core/persona/PersonaSelfPictures",
        "core/persona/PersonaPicture", "core/persona/SelfPicture", "core/life/ears/", "core/life/eyes/", "core/life/vision/"
    )

    /** What assistant framing looks like. Each is matched in a literal, ignoring case. */
    private val banned = listOf(
        "as an ai", "as a language model", "language model", "chatbot", "virtual assistant", "ai assistant", "my assistant", "i am an assistant",
        "how can i help", "how may i help", "happy to help", "glad to help", "here to help", "i hope this helps", "is there anything else",
        "feel free to", "let me know if", "great question", "certainly!", "of course!", "sure thing", "absolutely!",
        "i will now", "i'll now", "i am now going to", "task complete", "task completed", "completed successfully", "done!", "all done!",
        "i apologize", "my apologies", "i'm sorry, but", "i am sorry, but", "i'm unable to", "i am unable to", "i cannot assist", "i can't assist"
    )

    /** The word "assistant" is also the name the phone gives a role and a label a model puts in front of a line: only those. */
    private val assistantOk = listOf("digital assistant", "assistantprose", "assistant_prose", "name_label", "labels", "(?:yume", "role.assistant", "assistant|ai")

    /** Where a banned phrase is the thing being looked for or being refused, by file and the words around it. */
    private val allowed = listOf(
        "core/persona/PersonaPrompts.kt" to "as an ai",
        "core/persona/PersonaPrompts.kt" to "i apologize",
        "core/persona/PersonaPrompts.kt" to "my apologies",
        "core/persona/PersonaPrompts.kt" to "as a language model",
        "core/persona/PersonaPrompts.kt" to "as an assistant",
        "core/persona/PersonaPrompts.kt" to "as a helpful assistant",
        "core/persona/PersonaPrompts.kt" to "i'm unable",
        "core/persona/PersonaPrompts.kt" to "i am unable",
        "core/persona/PersonaPictureRules.kt" to "as an ai",
        "core/persona/PersonaTruth.kt" to "successfully"
    )

    private val literal = Regex(""""((?:[^"\\\n]|\\.)*)"""")

    private fun sources(): List<File> = herRoutes.flatMap { r ->
        val f = File(root, r)
        if (f.isFile) listOf(f) else f.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }.filter { f -> notHers.none { f.invariantSeparatorsPath.contains(it) } }

    private fun found(): List<String> {
        val hits = ArrayList<String>()
        for (file in sources()) {
            val rel = file.relativeTo(root).invariantSeparatorsPath
            file.readLines().forEachIndexed { i, line ->
                val code = line.trim()
                if (code.startsWith("//") || code.startsWith("*") || code.startsWith("/*") || code.startsWith("import ")) return@forEachIndexed
                for (m in literal.findAll(line)) {
                    val text = m.groupValues[1].lowercase().replace('\u2019', '\'')
                    val bad = banned.filter { it in text } +
                        (if (Regex("""\bassistant\b""").containsMatchIn(text) && assistantOk.none { it in text } && assistantOk.none { it in code.lowercase() }) listOf("assistant") else emptyList()) +
                        (if (Regex("""\bAI\b""").containsMatchIn(m.groupValues[1])) listOf("AI") else emptyList())
                    for (b in bad) {
                        if (allowed.any { (f, w) -> f == rel && w in text }) continue
                        hits += "$rel:${i + 1}: [$b] ${m.groupValues[1].take(110)}"
                    }
                }
            }
        }
        return hits
    }

    @Test
    fun `no assistant phrase stands in what her routes say to her or for her`() {
        val hits = found()
        assertTrue("assistant framing in her routes:\n" + hits.joinToString("\n"), hits.isEmpty())
    }

    @Test
    fun `the wall reads her routes, and would catch a phrase if one came back`() {
        val files = sources().map { it.relativeTo(root).invariantSeparatorsPath }
        for (must in listOf("core/persona/PersonaPrompts.kt", "core/persona/PersonaOwnTime.kt", "core/mind/BeatPrompt.kt", "core/life/OutingPrompt.kt", "core/life/phone/PhonePrompt.kt", "core/life/inner/HerSelf.kt", "core/life/inner/InnerSpeech.kt")) {
            assertTrue("$must is not read", must in files)
        }
        val sample = "\"As an AI, i can help me. Happy to help! Done!\"".lowercase()
        assertTrue(banned.count { it in sample } >= 3)
    }
}
