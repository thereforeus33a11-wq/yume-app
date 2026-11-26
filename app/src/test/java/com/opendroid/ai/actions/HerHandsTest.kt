package com.opendroid.ai.actions

import com.opendroid.ai.core.agent.ActionSchema
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Her hands' new paths (OS2, J): his apps' shortcuts, and his notifications' reply button and
 * clearing. Hers to use as she chooses or as he asks: no wall of the builders stands in front of
 * them, and nothing of a label or a notification's words reaches a log.
 */
class HerHandsTest {

    @Test
    fun `a shortcut and an app are found by what she names them`() {
        val apps = listOf("com.google.android.keep" to "Keep Notes", "com.samsung.android.app.notes" to "Samsung Notes", "com.spotify.music" to "Spotify")
        assertEquals("com.google.android.keep", ShortcutPick.app(apps, "keep notes"))
        assertEquals("com.google.android.keep", ShortcutPick.app(apps, "Keep"))
        assertEquals("com.samsung.android.app.notes", ShortcutPick.app(apps, "samsung"))
        assertEquals("com.spotify.music", ShortcutPick.app(apps, "com.spotify.music"))
        assertNull(ShortcutPick.app(apps, "  "))
        val shortcuts = listOf("1" to "New list", "2" to "New note", "3" to "New audio note")
        assertEquals("2", ShortcutPick.shortcut(shortcuts, "new note"))
        assertEquals("3", ShortcutPick.shortcut(shortcuts, "audio"))
        assertNull(ShortcutPick.shortcut(shortcuts, "photo"))
    }

    @Test
    fun `the planner knows her new hands, and each has its handler`() {
        val names = ActionSchema.ALL_ACTIONS.map { it.name }.toSet()
        for (name in listOf("LIST_SHORTCUTS", "OPEN_SHORTCUT", "REPLY_NOTIFICATION", "CLEAR_NOTIFICATION")) assertTrue(name, name in names)
        val handlers = (AdvancedControlActions().getActions().map { it.name } + listOf(ReplyNotificationAction().name, ClearNotificationAction().name)).toSet()
        for (name in listOf("LIST_SHORTCUTS", "OPEN_SHORTCUT", "REPLY_NOTIFICATION", "CLEAR_NOTIFICATION")) assertTrue(name, name in handlers)
        assertTrue(File("src/main/java/com/opendroid/ai/actions/NotificationActions.kt").readText().contains("ReplyNotificationAction(),\n        ClearNotificationAction()"))
    }

    @Test
    fun `no label of a shortcut and no word of a notification reaches a log, and no wall of the builders stands in front of her hands`() {
        for (path in listOf("actions/ShortcutActions.kt", "core/service/HisNotifications.kt")) {
            val code = File("src/main/java/com/opendroid/ai/$path").readText()
            for (line in code.lines().filter { it.contains("Log.") }) assertTrue("$path: $line", line.contains("\${e.javaClass.simpleName}\")"))
            assertFalse(path, code.contains("BuilderWall"))
        }
    }
}

/** His approval before her commands is a switch of his, off until he turns it on (his word of 24 Nov). */
class HerReinTest {
    @Test
    fun `her rein is free unless he chooses to be asked`() {
        assertEquals(com.opendroid.ai.data.models.PersonaRein.EVERYTHING, com.opendroid.ai.data.models.LLMConfig().personaRein)
        assertTrue(com.opendroid.ai.ui.screens.REIN_LABEL.contains("free unless you choose to be asked"))
    }
}
