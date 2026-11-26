package com.opendroid.ai.core.routine

import com.opendroid.ai.data.db.entities.NotificationEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

class MorningBriefingTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun at(hour: Int, minute: Int = 0): Long = Calendar.getInstance(utc).apply {
        clear()
        set(2026, Calendar.NOVEMBER, 20, hour, minute)
    }.timeInMillis

    private val notification = NotificationEntity(
        packageName = "com.Slack",
        appName = "Slack",
        title = "Design Sync",
        text = "Meeting in 15 minutes"
    )

    private fun compose(section: String, events: List<BriefingEvent>?, notifications: List<NotificationEntity> = listOf(notification)) =
        MorningBriefing.compose(MorningBriefing.section(section), events, notifications, Locale.UK, utc)

    @Test
    fun `the full briefing tells the day's events and the latest notifications, and nothing else`() {
        val text = compose(
            "full",
            listOf(
                BriefingEvent("Dentist", at(15), at(16), allDay = false),
                BriefingEvent("Standup", at(9, 30), at(9, 45), allDay = false),
                BriefingEvent("Mika's birthday", at(0), at(23, 59), allDay = true)
            )
        )

        assertEquals(
            "Calendar today (3 events):\n" +
                "• all day Mika's birthday\n" +
                "• 09:30–09:45 Standup\n" +
                "• 15:00–16:00 Dentist\n\n" +
                "Latest notifications (1):\n" +
                "• Slack: Design Sync - Meeting in 15 minutes",
            text
        )
    }

    @Test
    fun `a calendar the app may not read is said to be unreadable, not to be checked by him`() {
        val text = compose("full", events = null)

        assertTrue(text.startsWith("Calendar: I can't read your calendar."))
        assertFalse(text.contains("Check calendar"))
        assertFalse(text.contains("productive"))
        assertFalse(text.contains("Good morning"))
    }

    @Test
    fun `the section decides what is read`() {
        assertEquals("Calendar: nothing on it today.", compose("schedule", emptyList()))
        assertEquals("Latest notifications (1):\n• Slack: Design Sync - Meeting in 15 minutes", compose("notifications", null))
        assertTrue(compose("evening", emptyList()).startsWith("Calendar: nothing on it tomorrow."))
        assertEquals(MorningBriefing.Section.FULL, MorningBriefing.section(null))
        assertEquals(MorningBriefing.Section.FULL, MorningBriefing.section("whatever"))
        assertEquals("Notifications: none saved.", compose("notifications", null, emptyList()))
    }

    @Test
    fun `the evening briefing reads tomorrow and the others read today`() {
        val now = at(20)
        val today = MorningBriefing.dayRange(MorningBriefing.Section.FULL, now, utc)
        val tomorrow = MorningBriefing.dayRange(MorningBriefing.Section.EVENING, now, utc)

        assertEquals(at(0), today.first)
        assertEquals(at(0) + 86_400_000L - 1, today.last)
        assertEquals(at(0) + 86_400_000L, tomorrow.first)
    }

    @Test
    fun `a long day is cut with a count of what is left out`() {
        val events = (0 until 12).map { BriefingEvent("Event $it", at(8, it), at(8, it + 1), allDay = false) }
        val text = compose("schedule", events)

        assertTrue(text.startsWith("Calendar today (12 events):"))
        assertTrue(text.endsWith("• and 2 more"))
        assertFalse(text.contains("Event 10"))
    }
}
