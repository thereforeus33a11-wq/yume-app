package com.opendroid.ai.core.mind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The copy of her mind's counts that her log and his status card read ([MindCounts]): each number
 * under its own name, nothing in it that her mind can change afterwards, and a log line that is
 * numbers under fixed labels (I8).
 */
class MindCountsTest {

    /** Every count set to a number of its own, so that two that were swapped would show. */
    private fun counted() = HerMind.Counts().apply {
        sinceMillis.set(1_000)
        beats.set(412)
        listening.set(96)
        failed.set(8)
        compactions.set(9)
        smallCompactions.set(10)
        readySaid.set(14)
        readyNotSaid.set(5)
        cutsSaid.set(11)
        cutsNotSaid.set(12)
        trailOffs.set(3)
        linesAloud.set(13)
        linesToChat.set(15)
        wokenByHim.set(16)
        sleepLooks.set(17)
        maxGapWhileHeTalksMillis.set(2_140)
    }

    @Test
    fun `a copy of her counts holds each number under its own name, and what her mind counts later is not in it`() {
        val counts = counted()
        val copy = counts.snapshot()
        assertEquals(
            MindCounts(
                sinceMillis = 1_000, beats = 412, listening = 96, failed = 8, compactions = 9, smallCompactions = 10,
                readySaid = 14, readyNotSaid = 5, cutsSaid = 11, cutsNotSaid = 12, trailOffs = 3, linesAloud = 13, linesToChat = 15,
                wokenByHim = 16, sleepLooks = 17, maxGapWhileHeTalksMillis = 2_140
            ),
            copy
        )
        // Every count her mind keeps is in the copy: one field for each, and nothing but numbers.
        fun own(of: Class<*>) = of.declaredFields.filterNot { it.isSynthetic || java.lang.reflect.Modifier.isStatic(it.modifiers) }
        val kept = own(HerMind.Counts::class.java).map { it.name }.toSet()
        val copied = own(MindCounts::class.java)
        assertEquals(kept, copied.map { it.name }.toSet())
        assertTrue(copied.all { it.type == Int::class.javaPrimitiveType || it.type == Long::class.javaPrimitiveType })

        counts.beats.incrementAndGet()
        counts.maxGapWhileHeTalksMillis.set(9_999)
        assertEquals(412, copy.beats)
        assertEquals(2_140L, copy.maxGapWhileHeTalksMillis)
        assertEquals(413, counts.snapshot().beats)
    }

    @Test
    fun `the line of her log says how long her mind has run and each count under a fixed label`() {
        val copy = counted().snapshot()
        assertEquals(
            "Her mind's counts, running 754 s: beats 412, listening 96, longest gap while he talks 2140 ms, failed 8, " +
                "compactions 9, small compactions 10, ready said 14, ready not said 5, cuts said 11, cuts not said 12, trail-offs 3, " +
                "lines aloud 13, lines to chat 15, woken by him 16, sleep looks 17",
            copy.logLine(nowMillis = 755_999, stopped = false)
        )
        assertTrue(copy.logLine(nowMillis = 755_999, stopped = true).startsWith("Her mind's counts, stopped after 754 s: beats 412, "))
        // A clock that went back never makes a time before her mind began.
        assertTrue(copy.logLine(nowMillis = 0, stopped = false).startsWith("Her mind's counts, running 0 s: "))
        // The line is made of the numbers alone: nothing else is handed to it.
        val source = java.io.File("src/main/java/com/opendroid/ai/core/mind/MindCounts.kt").readText()
        val made = source.substringAfter("fun logLine(nowMillis: Long, stopped: Boolean): String {").substringBefore("\n    }")
        val put = Regex("""\$\{([^}]*)}|\$([A-Za-z_][A-Za-z0-9_]*)""").findAll(made).map { it.groupValues[1].ifEmpty { it.groupValues[2] } }.toSet()
        assertEquals(
            setOf(
                "if (stopped) \"stopped after\" else \"running\"", "seconds", "beats", "listening", "maxGapWhileHeTalksMillis", "failed",
                "compactions", "smallCompactions", "readySaid", "readyNotSaid", "cutsSaid", "cutsNotSaid", "trailOffs", "linesAloud",
                "linesToChat", "wokenByHim", "sleepLooks"
            ),
            put
        )
        // And her mind hands her log that line and nothing else, under her mind's own tag.
        val mind = java.io.File("src/main/java/com/opendroid/ai/core/mind/HerMind.kt").readText()
        assertTrue(mind.contains("private val countsLog: (String) -> Unit = { Log.i(TAG, it) }"))
        assertTrue(mind.contains("private const val TAG = \"HerMind\""))
        assertEquals(listOf("countsLog(counts.snapshot().logLine(t, stopped))"), Regex("""countsLog\(.*\)""").findAll(mind).map { it.value }.toList())
        assertEquals(1, Regex("""Log\.[vdi]\(""").findAll(mind).count())
    }
}
