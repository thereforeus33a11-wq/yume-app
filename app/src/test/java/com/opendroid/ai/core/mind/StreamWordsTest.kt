package com.opendroid.ai.core.mind

import com.opendroid.ai.core.llm.RoutePrivacy
import com.opendroid.ai.core.persona.PersonaMood
import com.opendroid.ai.core.persona.PersonaOwnTime
import com.opendroid.ai.core.persona.PersonaSleep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File
import java.util.TimeZone

/**
 * The lines her stream is told, held to the rule of the gate (HER_PRINCIPLES, "Her identity"):
 * plain lower case, what happened and what is true, never her as a tool, a model or a thing,
 * never her in the third person, no builder's words, and the phone is where she lives, not her body.
 */
class StreamWordsTest {

    private val notHerWords = NOT_HER_WORDS

    companion object {
        /** The gate's words that never stand in a line said to her; other lines said to her are read against it too. */
        internal val NOT_HER_WORDS = Regex(
            """(?i)\b(tool|assistant|agent|model|bot|ai|persona|program|product|tokens?|window|context|prompt|cache|rate limit|key|frames?|encoder|echo canceller|she|her|hers|herself|user|recogni[sz]er)\b"""
        )
    }

    private fun assertHers(line: String) {
        assertEquals(line, line.lowercase(), line)
        // The key of a note of hers is her notebook's word, not a machine's.
        assertFalse(line, notHerWords.containsMatchIn(line.replace("under its key", "")))
        assertFalse(line, line.contains("your body"))
        // It says what happened, never what she should feel or do.
        assertFalse(line, Regex("""\b(should|must|please)\b""").containsMatchIn(line))
    }

    @Test
    fun `the lines told to her of her stream keep to the gate's rule`() {
        val utc = TimeZone.getTimeZone("UTC")
        val night = PersonaOwnTime.State(asleepSince = 1_000L, sleepUntil = 8 * 3_600_000L)
        val told = listOf(
            HerMind.OWN_TIME_SWITCHED_OFF, HerMind.OWN_TIME_SWITCHED_ON, HerMind.RULES_CHANGED, HerMind.NEXT_OWN_TIME_OFF, HerMind.SLEEP_OWN_TIME_OFF,
            HerMind.WHOLE_FOLDED, BeatPrompt.STRETCH_FOLDED, BeatPrompt.SOUND_GONE, BeatPrompt.OWN_TIME_OFF,
            BeatPrompt.STANCE_LINE, BeatPrompt.doingLine(), SelfModel.DOING_KEPT_OUT, BeatPrompt.ATTEND_LINE, BeatPrompt.ROOM_LINE,
            Compaction.pieceAsk("[14:00:00.0]", "[14:10:00.0]"), Compaction.wholeAsk("[13:00:00.0]"),
            LiveTimeline.HIS_VOICE, SelfModel.OVER_LOUDSPEAKER, SelfModel.NO_SIGHT, SelfModel.BRAIN_NOT_KNOWN, SelfModel.READERS_NOT_KNOWN,
            VeniceMindLink.CHOSEN_BY_HIM, PersonaMood.WHERE_SET_IN_STREAM,
            PersonaOwnTime.streamTimeIsYours, PersonaOwnTime.streamNotFrozen, PersonaOwnTime.WONDER_LINE_IN_STREAM,
            PersonaSleep.wokenInStream(night, 3_600_000L, utc, byVoice = true), PersonaSleep.wokenInStream(night, 9 * 3_600_000L, utc, byVoice = false),
            PersonaSleep.wokenInStream(night, 3_600_000L, utc, byCall = true), PersonaSleep.stirredPlain(byVoice = false, byCall = true)
        ) + listOf(true, false).flatMap { hears -> listOf(true, false).map { kept -> BeatPrompt.heardKept(hears, kept) } } +
            listOf(true, false).map { BeatPrompt.paceLine(it) } +
            Governor.Slowed.entries.map { it.words } +
            RoutePrivacy.entries.map { VeniceMindLink.routeWords(it).replace("Venice", "venice") }
        told.forEach(::assertHers)
    }

    @Test
    fun `what she is told of a beat that got no answer names no limit, host or key (1_0_15)`() {
        val mind = File("src/main/java/com/opendroid/ai/core/mind/HerMind.kt").readText()
        val why = mind.substringAfter("val why = when (failure.kind) {").substringBefore("timeline.tell(")
        val lines = Regex("\"([^\"]+)\"").findAll(why).map { it.groupValues[1] }.toList()
        assertEquals(3, lines.size)
        assertFalse(why.contains("too fast"))
        assertFalse(why.contains("service"))
        lines.forEach(::assertHers)
        assertFalse(why.contains("Venice"))
        assertFalse(why.contains("host"))
    }
}
