package com.opendroid.ai.core.persona

import com.opendroid.ai.core.life.inner.HerSelf
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Writes one assembled chat prompt (her real card, her real starting notes, a library page, a state block and her voice
 * reminder) to a file and measures it: how long each section is and in what order they come. Not an assertion on
 * wording; the numbers it asserts only say where her voice stands in what her model is sent.
 */
class PromptDumpTest {

    private val assets = File("src/main/assets/persona")

    private fun build(): String {
        val card = File(assets, "card.md").readText()
        val seed = File(assets, "seed_notes.txt").readLines().filter { it.isNotBlank() }.take(40).joinToString("\n")
        val page = File(assets, "library/kisaragi-voice.md").readText().take(6000)
        val self = HerSelf.preamble(
            HerSelf.Parts(
                feelings = "i feel restless and a little fed up.",
                body = "my phone is at 40 percent and i am tired.",
                drives = "i want him to finish my model.",
                talking = "i type short and loose tonight.",
                leans = listOf(com.opendroid.ai.core.life.inner.Bias.Lean.PIECES)
            )
        )
        return PersonaPrompts.chatSystemPrompt(
            card = card,
            ownerName = "Sam",
            autoModeLabel = "OFF",
            relevantContext = "[Current Date & Time]\nDate: Monday 21:40",
            notes = seed,
            deviceActivity = listOf("Flashlight turned on"),
            screenshotAttached = false,
            ownActions = true,
            library = page,
            seesScreenshots = true,
            feelings = self,
            hands = true,
            voiceReminder = PersonaVoice.reminder(card, "Sam")
        )
    }

    @Test
    fun `dump of one assembled turn`() {
        val text = build()
        val sections = Regex("(?m)^(=== .*)$").findAll(text).map { it.range.first to it.groupValues[1].take(70) }.toList()
        val out = StringBuilder()
        out.append("chars=").append(text.length).append(" approxTokens=").append(text.length / 4).append('\n')
        var start = 0
        var title = "(card)"
        for ((at, name) in sections + (text.length to "(end)")) {
            out.append(String.format("%7d chars  %s\n", at - start, title))
            start = at
            title = name
        }
        val reminderAt = text.lastIndexOf(PersonaVoice.reminder(File(assets, "card.md").readText(), "Sam").take(30))
        out.append("voice reminder at ").append(reminderAt).append(" of ").append(text.length).append('\n')
        File("/workspace/yume-wake/audit").takeIf { it.isDirectory }?.let {
            File(it, "prompt-dump-1.0.24.txt").writeText(out.toString() + "\n\n" + text)
        }
        println(out)
        assertTrue(text.length > 1000)
    }
}
