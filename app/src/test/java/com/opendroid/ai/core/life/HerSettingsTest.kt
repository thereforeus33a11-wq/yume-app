package com.opendroid.ai.core.life

import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HerSettingsTest {

    @Test
    fun `1_0_16 - she sets her own settings with a go line, within what his settings screen offers`() {
        val config = LLMConfig()
        val (item, value) = HerSettings.parse("set my own budget to 5")!!
        assertEquals("own budget", item.name)
        val after = HerSettings.apply(config, item, value)!!
        assertEquals(5.0, after.mindOwnUsdPerDay, 0.0)
        assertTrue(HerSettings.told(item, config, after).startsWith("you changed your setting own budget from"))
        // No higher than the screen's own highest step.
        val big = HerSettings.apply(config, item, "500")!!
        assertEquals(5.0, big.mindOwnUsdPerDay, 0.0)
        // On and off, either way round.
        val (reading, off) = HerSettings.parse("turn reading off")!!
        assertFalse(HerSettings.apply(config, reading, off)!!.personaReads)
        // 1.0.17: nothing she starts waits for his yes, so there is no "ask him first" item for her.
        assertNull(HerSettings.parse("turn on ask him first"))
        assertNull(HerSettings.apply(config, reading, "maybe"))
        // What is not hers is not here: her eyes, the camera, the microphone.
        for (words in listOf("turn on eyes", "set camera looks on", "turn open mic on", "set my api key to abc")) assertNull(words, HerSettings.parse(words))
        // A go: line reads it as a setting, no outing.
        assertEquals(OutingKind.Parsed.Setting("outing minutes", "20"), OutingKind.parse("set outing minutes 20"))
        assertTrue(HerSettings.now(config).contains("own budget"))
    }
}
