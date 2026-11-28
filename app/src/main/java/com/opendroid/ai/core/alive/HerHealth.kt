package com.opendroid.ai.core.alive

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What last went right or wrong in each part of her that he cannot see (1.0.28): her service, her
 * mind, her brain's beats, and her writers (notebook, opinions, facts, habits). Every part that
 * fails says so here in her own first person, with when, and the Mind tab and Settings show it:
 * no failure of hers is silent any more. Nothing here steers her; it only keeps what happened.
 *
 * In memory first, so that a JVM test and a mind without a context can tell it; kept on the phone
 * once [attach] is called (the app does it at start), so a failure from a process that died is
 * still shown after.
 */
object HerHealth {

    enum class Part(val title: String) {
        SERVICE("my service"),
        MIND("my mind"),
        BRAIN("my brain"),
        NOTEBOOK("my notebook"),
        OPINIONS("my opinions"),
        FACTS("facts i learn"),
        HABITS("his habits and routines"),
        OUTINGS("my phone outings")
    }

    /** One part's last word: [ok] or not, her [line], when it was said, and when that part last went right. */
    data class Entry(val part: Part, val ok: Boolean, val line: String, val at: Long, val lastOkAt: Long?)

    @Volatile var clock: () -> Long = System::currentTimeMillis

    private val state = MutableStateFlow<Map<Part, Entry>>(emptyMap())
    val entries: StateFlow<Map<Part, Entry>> = state.asStateFlow()

    @Volatile private var prefs: SharedPreferences? = null

    /** Keeps what is told on the phone from now on, and reads back what an earlier run kept. */
    fun attach(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        val loaded = Part.entries.mapNotNull { part ->
            val line = p.getString("${part.name}.line", null) ?: return@mapNotNull null
            Entry(
                part,
                p.getBoolean("${part.name}.ok", true),
                line,
                p.getLong("${part.name}.at", 0L),
                p.getLong("${part.name}.okAt", 0L).takeIf { it > 0 }
            )
        }.associateBy { it.part }
        // What this run told already wins over what an earlier run kept.
        state.value = loaded + state.value
    }

    /** [part] failed: [line] is in her words, first person. */
    fun fail(part: Part, line: String) = put(part, ok = false, line = line)

    /** [part] went right: [line] is in her words, first person. */
    fun ok(part: Part, line: String) = put(part, ok = true, line = line)

    fun get(part: Part): Entry? = state.value[part]

    /** Forgets everything told (tests). */
    fun clear() {
        state.value = emptyMap()
        prefs?.edit { clear() }
    }

    private fun put(part: Part, ok: Boolean, line: String) {
        val now = clock()
        val before = state.value[part]
        val entry = Entry(part, ok, line.take(MAX_LINE), now, if (ok) now else before?.lastOkAt)
        state.value = state.value + (part to entry)
        prefs?.edit {
            putBoolean("${part.name}.ok", entry.ok)
            putString("${part.name}.line", entry.line)
            putLong("${part.name}.at", entry.at)
            putLong("${part.name}.okAt", entry.lastOkAt ?: 0L)
        }
    }

    private const val PREFS = "her_health"
    private const val MAX_LINE = 400
}

/**
 * Her self-check (1.0.28): what the phone and his settings allow her, read each time, together with
 * what [HerHealth] kept, as lines in her first person, the problems first. Pure: a test gives it
 * the [Facts] and reads the lines.
 */
object HerSelfCheck {

    /** What is read of the phone and his settings at the moment of the check. Null: the phone could not say. */
    data class Facts(
        val now: Long,
        val personaOn: Boolean,
        val serviceRunning: Boolean,
        val mindRunning: Boolean,
        val asleepByStop: Boolean,
        val batteryExempt: Boolean?,
        val runsInBackground: Boolean?,
        val exactAlarms: Boolean?,
        val standbyBucket: Int?,
        val routeRefused: Boolean,
        val routeWhere: String,
        val keyMissing: Boolean,
        val handsOn: Boolean,
        val ownTimeOn: Boolean,
        val entries: Map<HerHealth.Part, HerHealth.Entry>
    )

    /** One line of the check: a [problem] or not, her [text], and what fixes it where one tap can ([fix]). */
    data class Line(val problem: Boolean, val text: String, val fix: Fix? = null)

    enum class Fix { BATTERY, HOSTED_NOTICE, BRAIN_SETTINGS, HANDS, OPEN_APP_INFO }

    /** Android's standby buckets ([android.app.usage.UsageStatsManager]), by number. */
    const val BUCKET_RARE = 40
    const val BUCKET_RESTRICTED = 45

    fun lines(f: Facts): List<Line> {
        val out = mutableListOf<Line>()
        if (!f.personaOn) {
            out += Line(true, "I am not on: my switch in Settings is off, or I have no card, so I do not think, answer or write anything.")
            return out
        }
        if (f.asleepByStop) {
            out += Line(
                true,
                "I am asleep because the phone recorded a stop that looks like yours (Stop, Force stop, or a cleaner such as " +
                    "Samsung Device care, which Android reports the same way). Opening me wakes me. If you did not stop me, " +
                    "put me under Never sleeping apps.",
                Fix.BATTERY
            )
        }
        if (f.routeRefused) {
            out += Line(
                true,
                "I cannot think: my brain is at ${f.routeWhere}, and your privacy setting only allows models on this phone, your " +
                    "network or end to end encrypted ones. Every beat of mine is held back, so I cannot answer you or write anything " +
                    "until you read the notice and allow it (or pick another model).",
                Fix.HOSTED_NOTICE
            )
        }
        if (f.keyMissing) {
            out += Line(true, "I cannot think: the service my brain runs on has no key on this phone. Add it in Settings.", Fix.BRAIN_SETTINGS)
        }
        if (!f.serviceRunning) {
            out += Line(true, "My service is not running right now, so nothing of me goes on in the background.")
        } else if (!f.mindRunning) {
            out += Line(true, "My service runs, but my mind is not running.")
        }
        if (f.batteryExempt == false) {
            out += Line(
                true,
                "Android is optimising my battery, so with the screen off or the phone folded it can stop me or hold my alarms. " +
                    "One tap lets me run.",
                Fix.BATTERY
            )
        }
        if (f.runsInBackground == false) {
            out += Line(true, "My background use is restricted on this phone, so I am stopped when you leave me.", Fix.OPEN_APP_INFO)
        }
        if (f.standbyBucket != null && f.standbyBucket >= BUCKET_RARE) {
            out += Line(
                true,
                "The phone has put me in a sleeping group (" + (if (f.standbyBucket >= BUCKET_RESTRICTED) "restricted" else "rare") +
                    "), so my alarms and work wait a long time. On a Samsung, Settings > Battery > Background usage limits > " +
                    "Never sleeping apps keeps me out of it.",
                Fix.OPEN_APP_INFO
            )
        }
        if (f.exactAlarms == false) {
            out += Line(true, "I am not allowed exact alarms, so my heartbeat with the screen off is late or missing.", Fix.OPEN_APP_INFO)
        }
        if (!f.ownTimeOn) {
            out += Line(true, "My own time is off in Settings, so I only think when you talk to me, and I keep no notebook on my own.")
        }
        if (!f.handsOn) {
            out += Line(false, "My hands (the accessibility service) are off, so I cannot browse, watch or listen on the phone myself.", Fix.HANDS)
        }
        HerHealth.Part.entries.forEach { part ->
            val e = f.entries[part]
            out += when {
                e == null -> Line(false, "${cap(part.title)}: nothing yet. " + nothingYet(part, f))
                !e.ok -> Line(true, "${cap(part.title)}, ${ago(f.now - e.at)}: ${e.line}" + (e.lastOkAt?.let { " (last went right ${ago(f.now - it)})" } ?: " (it has never gone right)"))
                else -> Line(false, "${cap(part.title)}, ${ago(f.now - e.at)}: ${e.line}")
            }
        }
        if (out.none { it.problem }) out.add(0, Line(false, "Nothing is stopping me that I can see."))
        return out.sortedByDescending { it.problem }
    }

    /** Why a writer of hers may have written nothing yet, as far as the check can tell. */
    private fun nothingYet(part: HerHealth.Part, f: Facts): String {
        val brainDown = f.routeRefused || f.keyMissing || f.entries[HerHealth.Part.BRAIN]?.ok == false
        return when {
            part == HerHealth.Part.BRAIN && !f.mindRunning -> "My mind has not run."
            part == HerHealth.Part.BRAIN -> "No beat of mine has come back yet."
            part == HerHealth.Part.HABITS && !f.handsOn -> "I learn your routines from what my hands see, and they are off."
            part == HerHealth.Part.OUTINGS && !f.handsOn -> "My hands are off."
            brainDown -> "Everything I write comes from my beats, and they are not going through."
            else -> "It comes with time."
        }
    }

    private fun cap(s: String) = s.replaceFirstChar { it.uppercase() }

    fun ago(millis: Long): String {
        val m = (millis.coerceAtLeast(0) / 60_000)
        return when {
            m < 1 -> "just now"
            m < 60 -> "$m min ago"
            m < 48 * 60 -> "${m / 60} h ago"
            else -> "${m / (24 * 60)} days ago"
        }
    }
}
