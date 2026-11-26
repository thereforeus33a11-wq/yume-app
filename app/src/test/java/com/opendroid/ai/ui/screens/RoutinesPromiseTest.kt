package com.opendroid.ai.ui.screens

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Routines screen offers only what it does: routines found in how he uses the phone,
 * saved on his tap and run when he taps Run or asks. No template that makes nothing.
 */
class RoutinesPromiseTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `no sample template is offered that creates nothing`() {
        val routines = source("ui/screens/RoutinesScreen.kt")
        assertFalse(routines.contains("SAMPLE ROUTINE TEMPLATES"))
        assertFalse(routines.contains("RoutineTemplateCard"))
        assertFalse(routines.contains("template activated"))
        // The scan of his habits stays, once, in the top bar.
        assertTrue(routines.contains("contentDescription = \"Scan Habits\""))
    }

    @Test
    fun `the Settings card does not promise automation`() {
        val card = source("ui/screens/SettingsScreen.kt")
            .substringAfter("text = \"HABITS & ROUTINES\",")
            .substringBefore("KeyboardArrowRight")
        assertFalse(card.contains("automate"))
        assertTrue(card.contains("saves it as a routine you run with a tap or by asking"))
    }
}
