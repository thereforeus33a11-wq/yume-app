package com.opendroid.ai.data.models

import kotlinx.serialization.json.Json
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.0.19: her own time and her own life are on for a saved setting that never wrote them, and an explicit off stays off. */
class OwnTimeDefaultTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `a saved setting that never wrote her own time reads as on`() {
        val old = json.decodeFromString(LLMConfig.serializer(), """{"activeProvider":"venice"}""")
        assertTrue(old.personaCheckInsEnabled)
        assertTrue(old.personaOwnLife)
        assertTrue(old.personaLendScreen)
    }

    @Test
    fun `a switch he turns off is written down and stays off`() {
        val off = LLMConfig(personaCheckInsEnabled = false, personaOwnLife = false, personaLendScreen = false)
        val saved = Json { ignoreUnknownKeys = true; encodeDefaults = false }.encodeToString(LLMConfig.serializer(), off)
        val back = json.decodeFromString(LLMConfig.serializer(), saved)
        assertFalse(back.personaCheckInsEnabled)
        assertFalse(back.personaOwnLife)
        assertFalse(back.personaLendScreen)
    }
}
