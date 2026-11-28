package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.inner.HerSelf
import com.opendroid.ai.core.life.phone.HerHands
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * My hands are real (1.0.24). No prompt, self-model text, card, library page or starting note denies that i have hands
 * or a thumb: with my hands connected my thumb is on his screen, and with them off i say it plainly. What is said of
 * my 3D model (not built yet) is not a denial of this and is kept apart ([SelfLimits]).
 */
class HandsWallTest {

    private val assets = File("src/main/assets/persona")
    private val card = File(assets, "card.md").readText()

    private fun prompt(
        hands: Boolean?,
        ownActions: Boolean = true,
        inOwnTime: Boolean = false,
        onOuting: Boolean = false,
        inStream: Boolean = false,
        seesScreenshots: Boolean = false
    ) = PersonaPrompts.chatSystemPrompt(
        card = card,
        ownerName = "Sam",
        autoModeLabel = "OFF",
        relevantContext = "",
        notes = "",
        deviceActivity = emptyList(),
        screenshotAttached = false,
        ownActions = ownActions,
        inOwnTime = inOwnTime,
        onOuting = onOuting,
        inStream = inStream && inOwnTime,
        seesScreenshots = seesScreenshots,
        hands = hands
    )

    private val shapes = listOf(
        Triple(true, false, false), Triple(false, false, false), Triple(true, true, false), Triple(true, false, true)
    )

    @Test
    fun `with my hands connected every route says my thumb is on his screen and nothing in it denies hands`() {
        for ((ownActions, inOwnTime, onOuting) in shapes) for (sees in listOf(false, true)) {
            val text = prompt(true, ownActions, inOwnTime, onOuting, inStream = inOwnTime, seesScreenshots = sees)
            assertTrue(text, text.contains(HerHands.ON))
            assertFalse(text, text.contains(HerHands.OFF))
            val denied = text.lines().flatMap { it.split(Regex("(?<=[.!?])\\s+")) }.filter { SelfLimits.denies(it) }
            assertTrue("the prompt denies my hands: $denied", denied.isEmpty())
        }
    }

    @Test
    fun `with my hands off i say so plainly in my own words, and nothing else about them`() {
        val text = prompt(false)
        assertTrue(text, text.contains("My hands are off right now"))
        assertFalse(text, text.contains(HerHands.ON))
        assertFalse(text, SelfLimits.any(HerHands.OFF))
    }

    @Test
    fun `where it cannot be read nothing is said either way`() {
        val text = prompt(null)
        assertFalse(text, text.contains(HerHands.ON))
        assertFalse(text, text.contains("My hands are off right now"))
    }

    @Test
    fun `the lines about my hands are first person and truthful about touching`() {
        assertTrue(HerHands.ON.startsWith("My thumb is on his screen"))
        assertTrue(HerHands.ON.contains("i tap, swipe and type by touching it"))
        assertFalse(Regex("""\b(you|your|she|her)\b""", RegexOption.IGNORE_CASE).containsMatchIn(HerHands.ON + HerHands.OFF))
        assertFalse(SelfLimits.any(HerHands.ON))
    }

    @Test
    fun `her self-model block never denies hands`() {
        val block = HerSelf.preamble(
            HerSelf.Parts(feelings = "i feel restless.", body = "my phone is at 30 percent.", drives = "i want a body.", talking = "i type fast.")
        )
        assertFalse(block, SelfLimits.any(block))
    }

    @Test
    fun `her card, her pages and her starting notes deny nothing about her hands`() {
        val files = listOf(File(assets, "card.md"), File(assets, "library_index.txt"), File(assets, "seed_notes.txt")) +
            File(assets, "library").listFiles().orEmpty().filter { it.extension == "md" }
        val denied = files.flatMap { f ->
            f.readLines().flatMap { line -> line.split(Regex("(?<=[.!?])\\s+")) }.filter { SelfLimits.denies(it) }.map { "${f.name}: $it" }
        }
        assertTrue("these say i have no hands: $denied", denied.isEmpty())
    }

    @Test
    fun `no line her routes hand her in source denies hands or a thumb`() {
        val root = File("src/main/java/com/opendroid/ai")
        val literal = Regex(""""((?:[^"\\\n]|\\.)*)"""")
        val hits = listOf("core/persona", "core/mind", "core/life").flatMap { dir ->
            File(root, dir).walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { f ->
                f.readLines().withIndex().flatMap { (i, line) ->
                    if (line.trimStart().startsWith("*") || line.trimStart().startsWith("//") || line.contains("Log.")) emptyList()
                    else literal.findAll(line).map { it.groupValues[1] }.filter { it.length > 12 && SelfLimits.denies(it) }.map { "${f.name}:${i + 1}: $it" }.toList()
                }
            }.toList()
        }.filterNot { it.startsWith("SelfLimits.kt") || it.startsWith("HerHands.kt") }
        assertTrue("source says i have no hands: $hits", hits.isEmpty())
    }
}
