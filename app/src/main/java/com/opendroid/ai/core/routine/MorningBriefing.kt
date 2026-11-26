package com.opendroid.ai.core.routine

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.opendroid.ai.data.db.entities.NotificationEntity
import java.text.DateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** One event of his calendar, as the briefing tells it. */
data class BriefingEvent(val title: String, val begin: Long, val end: Long, val allDay: Boolean)

/**
 * What GET_MORNING_BRIEFING answers. It holds only what the phone read: his calendar's events
 * for the day and the latest notifications. A step's result is repeated word for word, so
 * there is no greeting and no advice in it, and where the calendar could not be read it says
 * so instead of telling him to look himself.
 */
object MorningBriefing {

    /** The parts a briefing can hold, from the step's `section` parameter. */
    enum class Section { FULL, SCHEDULE, NOTIFICATIONS, EVENING }

    const val MAX_EVENTS = 10
    const val MAX_NOTIFICATIONS = 3

    fun section(param: String?): Section = when (param?.trim()?.lowercase()) {
        "schedule", "calendar", "meetings" -> Section.SCHEDULE
        "notifications", "notification" -> Section.NOTIFICATIONS
        "evening", "tomorrow" -> Section.EVENING
        else -> Section.FULL
    }

    /** True when the briefing for [section] reads the calendar. */
    fun readsCalendar(section: Section): Boolean = section != Section.NOTIFICATIONS

    /** True when the briefing for [section] reads the notifications. */
    fun readsNotifications(section: Section): Boolean = section != Section.SCHEDULE

    /** The evening briefing tells tomorrow; every other one tells today. */
    fun tellsTomorrow(section: Section): Boolean = section == Section.EVENING

    /** Start and end, in millis, of the day the briefing for [section] tells, around [now]. */
    fun dayRange(section: Section, now: Long, zone: TimeZone = TimeZone.getDefault()): LongRange {
        val start = Calendar.getInstance(zone).apply {
            timeInMillis = now
            if (tellsTomorrow(section)) add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val end = (start.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
        return start.timeInMillis until end.timeInMillis
    }

    /**
     * The briefing's text. [events] are the day's calendar events, or null when the calendar
     * could not be read (no permission, or no calendar provider); [notifications] are the
     * latest notifications, newest first.
     */
    fun compose(
        section: Section,
        events: List<BriefingEvent>?,
        notifications: List<NotificationEntity>,
        locale: Locale = Locale.getDefault(),
        zone: TimeZone = TimeZone.getDefault()
    ): String {
        val parts = mutableListOf<String>()
        if (readsCalendar(section)) parts += calendarPart(section, events, locale, zone)
        if (readsNotifications(section)) parts += notificationsPart(notifications)
        return parts.joinToString("\n\n")
    }

    private fun calendarPart(section: Section, events: List<BriefingEvent>?, locale: Locale, zone: TimeZone): String {
        val day = if (tellsTomorrow(section)) "tomorrow" else "today"
        if (events == null) {
            return "Calendar: I can't read your calendar. Allow Calendar access for the app in Android settings to have $day's events here."
        }
        if (events.isEmpty()) return "Calendar: nothing on it $day."
        val time = DateFormat.getTimeInstance(DateFormat.SHORT, locale).apply { timeZone = zone }
        val shown = events.sortedWith(compareBy<BriefingEvent>({ !it.allDay }, { it.begin })).take(MAX_EVENTS)
        return buildString {
            append("Calendar $day (${events.size} event${if (events.size == 1) "" else "s"}):")
            for (event in shown) {
                val title = event.title.ifBlank { "(no title)" }
                val at = if (event.allDay) "all day" else "${time.format(Date(event.begin))}–${time.format(Date(event.end))}"
                append("\n• $at $title")
            }
            if (events.size > shown.size) append("\n• and ${events.size - shown.size} more")
        }
    }

    private fun notificationsPart(notifications: List<NotificationEntity>): String {
        if (notifications.isEmpty()) return "Notifications: none saved."
        val shown = notifications.take(MAX_NOTIFICATIONS)
        return buildString {
            append("Latest notifications (${shown.size}):")
            for (n in shown) append("\n• ${n.appName}: ${n.title} - ${n.text.take(60)}")
        }
    }
}

/** Reads the events of his calendar for a range of time, where the app may. */
object TodayCalendar {

    private const val TAG = "TodayCalendar"

    /**
     * The visible events that overlap [range], or null when the app may not read the
     * calendar or the read failed. Repeating events come as their single occurrences.
     */
    fun read(context: Context, range: LongRange): List<BriefingEvent>? {
        return try {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                return null
            }
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
                ContentUris.appendId(it, range.first)
                ContentUris.appendId(it, range.last + 1)
            }.build()
            val projection = arrayOf(
                CalendarContract.Instances.TITLE,
                CalendarContract.Instances.BEGIN,
                CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY
            )
            context.contentResolver.query(
                uri,
                projection,
                "${CalendarContract.Instances.VISIBLE} = 1",
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                val events = ArrayList<BriefingEvent>()
                while (cursor.moveToNext()) {
                    events += BriefingEvent(
                        title = cursor.getString(0).orEmpty(),
                        begin = cursor.getLong(1),
                        end = cursor.getLong(2),
                        allDay = cursor.getInt(3) == 1
                    )
                }
                events
            }
        } catch (e: Exception) {
            // The message can name the calendar's account, so only the kind is logged.
            Log.w(TAG, "Calendar read failed: ${e.javaClass.simpleName}")
            null
        }
    }
}
