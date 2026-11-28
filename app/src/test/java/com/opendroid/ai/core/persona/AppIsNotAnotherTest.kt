package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.prompts.PlanningPrompts
import com.opendroid.ai.core.llm.prompts.ReEvalPrompts
import com.opendroid.ai.core.llm.prompts.SystemPrompts
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * She and the app are not two (1.0.24). Nothing her routes hand her speaks of the app, OpenDroid, the assistant or the
 * system as somebody else who does things for her, asks things of her or has lines of its own: what is done is done by
 * my hands, what happened is in my log, and every line is in her first person. An Android app she opens ("the app he
 * had open") is just an app and is not what this is about.
 */
class AppIsNotAnotherTest {

    private val verbs = "does|did|could|cannot|can|may|was|is|has|must|will|takes|marks|shows|lists|puts|tells|reads|asks|checks|opens|deletes|stops|skips|handles|sets|holds|runs|carries|looks|gives|wakes|woke|asked|started|made|wrote|showed|began|left|hid|switched|failed|checked|marked|stopped"
    private val separate = Regex("""(?i)\bthe app (?:$verbs)\b|\bthe app's (?:lines|log|own lines|other lines|planning|accessibility service|describer)\b|\bthe app lines\b|\bopendroid\b|\bthe assistant (?:does|did|will|can|says|said)\b|\bwhat the app wrote\b""")

    private val root = File("src/main/java/com/opendroid/ai")
    private val skipFiles = setOf(
        // What he reads in his own words, not what she is handed: approval cards, owner-facing diagnostics, an encrypted-store name, a regex.
        "PersonaActions.kt", "BrainModels.kt", "HerTurn.kt", "PersonaFixedPoints.kt", "PersonaThoughts.kt", "Wonders.kt", "VoicePrintStore.kt", "OggOpus.kt"
    )

    @Test
    fun `no line her routes hand her in source makes the app somebody else`() {
        val literal = Regex(""""((?:[^"\\\n]|\\.)*)"""")
        val hits = listOf("core/persona", "core/mind", "core/life").flatMap { dir ->
            File(root, dir).walkTopDown().filter { it.isFile && it.extension == "kt" && it.name !in skipFiles }.flatMap { f ->
                f.readLines().withIndex().flatMap { (i, line) ->
                    val t = line.trimStart()
                    if (t.startsWith("*") || t.startsWith("//") || t.startsWith("/*") || line.contains("Log.") || line.contains("opendroid.ai.") ) emptyList()
                    else literal.findAll(line).map { it.groupValues[1] }.filter { separate.containsMatchIn(it.replace(Regex("""com\.opendroid\.\w+(?:\.\w+)*"""), "")) }
                        .map { "${f.name}:${i + 1}: ${it.take(120)}" }.toList()
                }
            }.toList()
        }
        assertTrue("these make the app somebody else: $hits", hits.isEmpty())
    }

    @Test
    fun `her card, her pages and her starting notes do not either`() {
        val assets = File("src/main/assets/persona")
        val bad = assets.walkTopDown().filter { it.isFile && (it.extension == "md" || it.extension == "txt") }.flatMap { f ->
            f.readLines().filter { !it.startsWith("#") && separate.containsMatchIn(it) }.map { "${f.name}: ${it.take(120)}" }
        }.toList()
        assertTrue("these make the app somebody else: $bad", bad.isEmpty())
    }

    @Test
    fun `her planner and re-evaluation prompts are hers with no OpenDroid and no you`() {
        val texts = listOf(
            SystemPrompts.BASE_SYSTEM_PROMPT, PlanningPrompts.CRITIC_SYSTEM_PROMPT, PlanningPrompts.MERGE_SYSTEM_PROMPT, ReEvalPrompts.RE_EVAL_SYSTEM_PROMPT,
            PlanningPrompts.ON_DEVICE_IDENTITY
        )
        for (t in texts) {
            assertTrue(t, !t.contains("OpenDroid", ignoreCase = true))
            assertTrue(t, t.contains("Yume Kisaragi") || !t.contains("You are"))
            assertTrue(t, !Regex("""(?m)^\s*You are\b""").containsMatchIn(t))
        }
    }
}
