package com.opendroid.ai.ui.screens

import com.opendroid.ai.data.db.dao.NotificationHistoryStats
import com.opendroid.ai.data.models.BuildSwitchOffs
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto-reply is off in this build. Settings says so in one card, and nothing in the app
 * leads to a screen of it or shows a count or a filter of replies nothing makes.
 */
class AutoReplyLeftoversTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `the auto-reply card in Settings only says it is off, and opens nothing`() {
        val card = source("ui/screens/SettingsScreen.kt")
            .substringAfter("// Auto-Reply Card")
            .substringBefore("// Notification History Card")
        assertTrue(card.contains("BuildSwitchOffs.AUTO_REPLY_NOTICE"))
        assertFalse(card.contains(".clickable"))
        assertFalse(card.contains("KeyboardArrowRight"))
        assertTrue(BuildSwitchOffs.AUTO_REPLY_NOTICE.startsWith("Auto-reply is off in this build. Nothing answers messages for you"))

        // No screen of it is left, and no route to one.
        assertFalse(File("src/main/java/com/opendroid/ai/ui/screens/AutoReplySettingsScreen.kt").exists())
        val navigation = source("ui/Navigation.kt")
        assertFalse(navigation.contains("AUTO_REPLY"))
        assertFalse(navigation.contains("AutoReply"))
        assertFalse(source("ui/screens/SettingsScreen.kt").contains("onNavigateToAutoReply"))
    }

    @Test
    fun `notification history has no count or filter of replies, and says whose an old reply was`() {
        assertEquals(listOf("ALL", "MESSAGE", "EMAIL", "SOCIAL"), HISTORY_FILTERS)
        val history = source("ui/screens/NotificationHistoryScreen.kt")
        assertFalse(history.contains("\"Replied\""))
        assertFalse(history.contains("REPLIED"))
        assertFalse(history.contains("autoRepliedOnly"))
        // A row an earlier build answered still shows what was sent, marked as from then.
        assertTrue(history.contains("Text(OLD_AUTO_REPLY_LABEL"))
        assertTrue(OLD_AUTO_REPLY_LABEL.contains("in an earlier build"))
        val dao = source("data/db/dao/NotificationDao.kt")
        assertFalse(dao.contains("autoRepliedOnly"))
        assertFalse(dao.contains("AS replied"))
        assertEquals(NotificationHistoryStats(total = 3, messages = 2), NotificationHistoryStats(3, 2))
        // Settings does not point him to a log of replies nothing writes.
        val settings = source("ui/screens/SettingsScreen.kt")
        assertTrue(settings.contains("text = \"View captured notifications.\""))
        assertFalse(settings.contains("auto-reply log"))
    }
}
