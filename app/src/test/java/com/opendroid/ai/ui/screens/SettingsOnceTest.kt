package com.opendroid.ai.ui.screens

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What Settings shows once only: each thing he sets or reads has one place, the live one. */
class SettingsOnceTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `accessibility is shown on the Permissions screen only, where its card is live`() {
        val settings = source("ui/screens/SettingsScreen.kt")
        assertFalse(settings.contains("SYSTEM INTEGRATION PERMISSIONS"))
        assertFalse(settings.contains("To allow OpenDroid to operate other applications"))
        // Settings leads there, and the card there reads whether the service is on and opens its page.
        assertTrue(settings.contains(".clickable { onNavigateToPermissions() }"))
        val permissions = source("ui/screens/PermissionsScreen.kt")
        assertTrue(permissions.contains("if (isAccessibilityServiceEnabled(context)) {"))
        assertTrue(permissions.contains("Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)"))
        assertEquals(1, Regex("ACTION_ACCESSIBILITY_SETTINGS").findAll(settings + permissions).count())
    }
}
