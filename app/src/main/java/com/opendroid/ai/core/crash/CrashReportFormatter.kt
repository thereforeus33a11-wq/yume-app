package com.opendroid.ai.core.crash

import java.util.Collections
import java.util.IdentityHashMap

/**
 * Turns a [Throwable] into the plain strings that get stored in the crash log, holding nothing
 * that can hold words (I8): the class names of the exception and of each cause and suppressed
 * one, and for each frame its class, method and line number. No exception message is ever read,
 * no file name, nothing she said or he said, nothing a provider echoed back.
 *
 * Deliberately free of Android APIs so it stays unit testable, and free of any
 * allocation-heavy work beyond the trace itself - this runs on a thread that is already on its
 * way down.
 */
object CrashReportFormatter {

    /**
     * Stack traces are stored in SQLite and rendered in a Compose list, so an
     * unbounded trace (deep recursion produces megabytes) is a real hazard.
     */
    const val MAX_STACK_TRACE_CHARS = 16_000

    /**
     * Internal rather than private so tests can assert on the marker itself.
     * Matching a bare word like "truncated" gives false positives: a stack
     * trace captured inside a backtick-named test contains that test's own
     * name as a frame.
     */
    internal const val TRUNCATION_MARKER = "\n... [stack trace truncated]"

    /**
     * The trace: one line for the exception's class, a line per frame ("\tat class.method:line"),
     * then each suppressed exception ("Suppressed: class") and cause ("Caused by: class") the same
     * way. Names and numbers only.
     */
    fun stackTraceOf(throwable: Throwable, maxChars: Int = MAX_STACK_TRACE_CHARS): String {
        val out = StringBuilder()
        val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
        write(throwable, "", out, seen, maxChars)
        // Class and method names carry no secret, but the shared redaction runs on what is stored all the same.
        return truncate(CrashLogRedactor.redact(out.toString().trimEnd()), maxChars)
    }

    private fun write(t: Throwable, heading: String, out: StringBuilder, seen: MutableSet<Throwable>, maxChars: Int) {
        if (out.length > maxChars || !seen.add(t)) return
        out.append(heading).append(exceptionClassOf(t)).append('\n')
        for (frame in t.stackTrace) {
            if (out.length > maxChars) return
            out.append("\tat ").append(frameOf(frame)).append('\n')
        }
        for (suppressed in t.suppressed) write(suppressed, "Suppressed: ", out, seen, maxChars)
        t.cause?.let { write(it, "Caused by: ", out, seen, maxChars) }
    }

    /** "com.example.Foo.bar:12": the class, the method and the line; "native" or "?" where the line is not a number. */
    fun frameOf(frame: StackTraceElement): String {
        val line = when {
            frame.isNativeMethod -> "native"
            frame.lineNumber >= 0 -> frame.lineNumber.toString()
            else -> "?"
        }
        return "${frame.className}.${frame.methodName}:$line"
    }

    /**
     * Keeps the *head* of [text]. The top frames name the code that actually
     * failed; the tail is framework plumbing that is the same for every crash.
     */
    fun truncate(text: String, maxChars: Int): String {
        require(maxChars > 0) { "maxChars must be positive, was $maxChars" }
        if (text.length <= maxChars) return text
        return text.take(maxChars) + TRUNCATION_MARKER
    }

    fun exceptionClassOf(throwable: Throwable): String = throwable.javaClass.name

    /**
     * A thread's name as far as it is a plain name ("main", "DefaultDispatcher-worker-3"): a name
     * that goes on into anything else (a network library names its threads after the address it
     * calls) is cut there, so that no address or word comes with it.
     */
    fun threadNameOf(name: String): String =
        name.takeWhile { it.isLetterOrDigit() || it == '-' || it == '_' || it == '#' }.take(MAX_THREAD_NAME).ifEmpty { "thread" }

    private const val MAX_THREAD_NAME = 48

    /**
     * A record written before this rule ([trace] as `printStackTrace` wrote it): only the class
     * names Java put after each "Caused by:" and "Suppressed:", and each frame's class, method and
     * line, are kept; every other line, which could hold the words of a message, goes. The class
     * of the exception itself comes from its own column ([firstClass]).
     */
    fun scrubOld(trace: String, firstClass: String): String {
        val out = StringBuilder(firstClass).append('\n')
        for (raw in trace.lines()) {
            val line = raw.trim()
            val old = OLD_FRAME.matchEntire(line)
            if (old != null) {
                val number = old.groupValues[4].ifEmpty { if (old.groupValues[3] == "Native Method") "native" else "?" }
                out.append("\tat ").append(old.groupValues[1]).append('.').append(old.groupValues[2]).append(':').append(number).append('\n')
                continue
            }
            if (NEW_FRAME.matches(line)) {
                out.append('\t').append(line).append('\n')
                continue
            }
            val cause = CAUSE.matchEntire(line) ?: continue
            if (CLASS.matches(cause.groupValues[2])) out.append(cause.groupValues[1]).append(": ").append(cause.groupValues[2]).append('\n')
        }
        return out.toString().trimEnd()
    }

    /** A frame as `printStackTrace` writes it, "at a.b.C.m(C.kt:12)", and as [stackTraceOf] does, "at a.b.C.m:12". */
    private val OLD_FRAME = Regex("""at ([\w$.<>\-]+)\.([\w$<>\-]+)\(([^():]*)(?::(\d+))?\)""")
    private val NEW_FRAME = Regex("""at [\w$.<>\-]+\.[\w$<>\-]+:(\d+|native|\?)""")
    private val CAUSE = Regex("""(Caused by|Suppressed): ([^:\s]+)(?::.*)?""")
    private val CLASS = Regex("""[A-Za-z_$][\w$]*(\.[A-Za-z_$][\w$]*)+""")
}
