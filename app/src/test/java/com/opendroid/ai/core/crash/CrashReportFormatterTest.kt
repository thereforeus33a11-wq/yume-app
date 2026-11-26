package com.opendroid.ai.core.crash

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportFormatterTest {

    @Test
    fun `stack trace contains the exception type and never its message`() {
        val trace = CrashReportFormatter.stackTraceOf(IllegalStateException("boom"))

        assertTrue(trace, trace.startsWith("java.lang.IllegalStateException\n"))
        assertFalse(trace, trace.contains("boom"))
    }

    @Test
    fun `stack trace contains the frame the exception was thrown from`() {
        val trace = CrashReportFormatter.stackTraceOf(RuntimeException("nope"))

        assertTrue(trace, trace.contains("CrashReportFormatterTest"))
    }

    @Test
    fun `stack trace includes the whole cause chain`() {
        val root = IllegalArgumentException("root cause")
        val middle = IllegalStateException("middle", root)
        val top = RuntimeException("top", middle)

        val trace = CrashReportFormatter.stackTraceOf(top)

        assertTrue(trace, trace.contains("Caused by: java.lang.IllegalStateException\n"))
        assertTrue(trace, trace.contains("Caused by: java.lang.IllegalArgumentException\n"))
        // Their messages are never written (I8).
        for (word in listOf("top", "middle", "root cause")) assertFalse(word, trace.contains(word))
    }

    @Test
    fun `short stack traces are not truncated`() {
        val trace = CrashReportFormatter.stackTraceOf(RuntimeException("small"))

        // Assert on the marker, not on the word "truncated": this method's own
        // name is a frame in the trace it just captured.
        assertTrue(trace, !trace.contains(CrashReportFormatter.TRUNCATION_MARKER))
    }

    @Test
    fun `oversized stack traces are truncated and marked`() {
        val trace = CrashReportFormatter.stackTraceOf(RuntimeException("x"), maxChars = 40)

        assertTrue(trace, trace.endsWith(CrashReportFormatter.TRUNCATION_MARKER))
        // The head is kept - the top frames are where the crash happened.
        assertTrue(trace, trace.startsWith("java.lang.RuntimeException\n"))
    }

    @Test
    fun `truncation keeps the head and appends the marker`() {
        val truncated = CrashReportFormatter.truncate("abcdefghij", maxChars = 4)

        assertTrue(truncated, truncated.startsWith("abcd"))
        assertTrue(truncated, truncated.endsWith(CrashReportFormatter.TRUNCATION_MARKER))
    }

    @Test
    fun `text at exactly the limit is left alone`() {
        assertEquals("abcd", CrashReportFormatter.truncate("abcd", maxChars = 4))
    }

    @Test
    fun `exception class is the fully qualified name`() {
        assertEquals(
            "java.lang.IllegalStateException",
            CrashReportFormatter.exceptionClassOf(IllegalStateException("boom"))
        )
    }

    @Test
    fun `a crash whose messages hold words writes no word of them, only class names, frames and line numbers`() {
        val words = listOf("yume", "love", "555-1234", "sk-proj-Ab1Cd2Ef3Gh4Ij5", "Kawaguchi", "miss")
        val root = IllegalArgumentException("yume said she will miss him, at 555-1234 from Kawaguchi")
        val top = RuntimeException("i love you, key sk-proj-Ab1Cd2Ef3Gh4Ij5", root)
        top.addSuppressed(IllegalStateException("love, yume"))
        val trace = CrashReportFormatter.stackTraceOf(top)
        for (word in words) assertFalse(word, trace.contains(word, ignoreCase = true))
        // Every line is a class name or a frame: class, method and line, no file name.
        // (A test's own method name holds spaces, as Kotlin allows on the JVM: a frame of the app's code never does.)
        val frame = Regex("""\tat [\w$.<>\-]+\.[\w$<>\-, ]+:(\d+|native|\?)""")
        val heading = Regex("""((Caused by|Suppressed): )?[\w$.]+""")
        for (line in trace.lines()) assertTrue(line, frame.matches(line) || heading.matches(line))
        assertTrue(trace, trace.contains("\tat com.opendroid.ai.core.crash.CrashReportFormatterTest."))
        assertFalse(trace, trace.contains(".kt"))
        assertTrue(trace.contains("Suppressed: java.lang.IllegalStateException"))
    }

    @Test
    fun `a record from before the rule keeps only class names, frames and line numbers`() {
        val old = "java.lang.IllegalStateException: i love you yume\n" +
            "\tat com.example.Foo.bar(Foo.kt:12)\n" +
            "\tat android.os.Looper.loop(Native Method)\n" +
            "she said: call me later\n" +
            "Caused by: java.io.IOException: Venice failed: sk-proj-Ab1Cd2Ef3Gh4Ij5\n" +
            "\tat okhttp3.Call.execute(Unknown Source)\n" +
            "\t... 4 more"
        val scrubbed = CrashReportFormatter.scrubOld(old, "java.lang.IllegalStateException")
        assertEquals(
            "java.lang.IllegalStateException\n\tat com.example.Foo.bar:12\n\tat android.os.Looper.loop:native\n" +
                "Caused by: java.io.IOException\n\tat okhttp3.Call.execute:?",
            scrubbed
        )
        // Scrubbed once, it stays as it is; a trace written now is already in that form.
        assertEquals(scrubbed, CrashReportFormatter.scrubOld(scrubbed, "java.lang.IllegalStateException"))
        val thrown = IllegalStateException("x").apply {
            stackTrace = arrayOf(StackTraceElement("com.opendroid.ai.Foo", "bar", "Foo.kt", 7), StackTraceElement("android.os.Looper", "loop", null, -2))
        }
        val now = CrashReportFormatter.stackTraceOf(thrown)
        assertEquals("java.lang.IllegalStateException\n\tat com.opendroid.ai.Foo.bar:7\n\tat android.os.Looper.loop:native", now)
        assertEquals(now, CrashReportFormatter.scrubOld(now, "java.lang.IllegalStateException"))
    }

    @Test
    fun `a thread's name keeps its plain part only`() {
        assertEquals("main", CrashReportFormatter.threadNameOf("main"))
        assertEquals("DefaultDispatcher-worker-3", CrashReportFormatter.threadNameOf("DefaultDispatcher-worker-3"))
        assertEquals("OkHttp", CrashReportFormatter.threadNameOf("OkHttp https://api.venice.ai/api/v1?key=abc"))
        assertEquals("thread", CrashReportFormatter.threadNameOf(" "))
    }

}
