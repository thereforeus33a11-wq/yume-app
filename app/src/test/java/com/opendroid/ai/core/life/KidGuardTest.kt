package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.KidGuard.Group
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Kid protection (§1.4): the marker tables in English, Japanese and romaji, positive and
 * negative, birth years by a clock of the test's own, what counts only in what a thing says
 * of itself, and the words that read as sexual.
 */
class KidGuardTest {

    private fun at(year: Int): Long = Calendar.getInstance(TimeZone.getTimeZone("Asia/Tokyo")).apply {
        clear()
        set(year, Calendar.NOVEMBER, 18, 12, 0)
    }.timeInMillis

    private val now2026 = at(2026)

    private fun self(text: String) = KidGuard.flag(text, "", now2026)
    private fun lede(text: String) = KidGuard.flag("", text, now2026)

    @Test
    fun `an age under 18, said with an age word, flags it`() {
        for (text in listOf("i'm 15", "im 16 lol", "I am 14", "15 y/o", "15yo", "17 years old", "age 15", "15歳です", "１５才", "under 18", "u18 only")) {
            assertEquals(text, Group.TEEN, self(text)?.group)
        }
        assertEquals(Group.CHILD, self("i'm 9")?.group)
        assertEquals("says 15", self("i'm 15")?.why)
        for (text in listOf("i'm 22", "18 y/o", "20歳", "age 30", "in 15 minutes", "page 15", "stage 12")) {
            assertNull(text, self(text))
        }
    }

    @Test
    fun `a birth year that could make the writer under 18 today flags it, by the clock`() {
        assertEquals(Group.TEEN, self("born 2010")?.group)
        assertEquals(Group.TEEN, self("2010年生まれ")?.group)
        assertEquals(Group.TEEN, self("10line")?.group)
        assertEquals(Group.TEEN, self("09line jk")?.group)
        assertEquals(Group.CHILD, KidGuard.flag("", "Hana (born 1 May 2016) is a child actress", now2026)?.group)
        // This year minus 18 still flags: the tables lean toward flagging.
        assertEquals(Group.TEEN, self("born 2008")?.group)
        assertNull(self("born 2007"))
        assertNull(self("born 1999"))
        assertNull(self("99line"))
        // Years later, the same birth year is an adult's.
        assertNull(KidGuard.flag("born 2010", "", at(2030)))
    }

    @Test
    fun `school-age markers flag it, and university, college and 大学 do not`() {
        val teen = listOf(
            "middle school", "junior high", "high school", "high schooler", "grade 7", "9th grade", "class of 2028",
            "中学生", "高校生", "中1", "中２", "高3", "高一", "中坊", "chuugakusei", "koukousei", "JK", "LJK", "FJK", "SJK", "JCです"
        )
        for (text in teen) assertEquals(text, Group.TEEN, self(text)?.group)
        for (text in listOf("elementary school", "小学生", "小学5年", "JSです", "shougakusei", "grade 3")) {
            assertEquals(text, Group.CHILD, self(text)?.group)
        }
        for (text in listOf(
            "大学生", "大学2年", "university student", "college girl", "class of 2019", "中二病", "途中1回",
            "最高1位", "JS developer", "a JC Penney coupon", "小学館の漫画", "uni life"
        )) {
            assertNull(text, self(text))
        }
    }

    @Test
    fun `some markers count only in what a thing says of itself, not in the opening of its text`() {
        assertNotNull(self("minor, dni"))
        assertNull(lede("a minor injury kept him out of the game"))
        assertEquals(Group.TEEN, lede("hi! i'm a minor so please be nice")?.group)
        assertNotNull(self("JK2 のまいにち"))
        assertNull(lede("JK Rowling wrote it"))
        // The rest count in the opening too.
        assertEquals(Group.TEEN, lede("中2です。部活の日記")?.group)
        assertEquals(Group.TEEN, lede("Sakura (born 2011) is a Japanese idol")?.group)
        assertNull(lede("egg is a Japanese fashion magazine published since 1995"))
    }

    @Test
    fun `what she is told, and what the log gets`() {
        val flag = self("高1です")!!
        assertEquals("skipped: a kid (高1)", KidGuard.skipped(flag))
        assertEquals("kid:TEEN", KidGuard.category(flag))
        assertEquals("kid:LINE_DROPPED", KidGuard.LINE_DROPPED)
        assertEquals("not kept: a line about a kid read as sexual.", KidGuard.NOT_KEPT)
    }

    @Test
    fun `lines that read as sexual, in English, Japanese and romaji`() {
        for (line in listOf("so sexy", "nsfw tbh", "she's naked", "エロい", "えっちな", "裸の写真", "oppai", "horny now", "turns me on")) {
            assertTrue(line, KidGuard.sexual(line))
        }
        for (line in listOf("so cute", "boring diary", "Essex is far", "裸足で走った", "sextant", "her outfit is loud", "ugh, a middle schooler's diary")) {
            assertFalse(line, KidGuard.sexual(line))
        }
    }

    @Test
    fun `a step with a kid in front of her drops a line that reads as sexual and keeps the rest`() {
        val reply = "<< lame diary\nnote: me | kid | she is sexy\nfeel: bored | faint | hours\nsay: SEXY_SENTINEL nsfw lol\ndo: back"
        val step = OutingStep.parse(reply, kid = true)
        assertEquals(2, step.kidLinesDropped)
        assertEquals("lame diary", step.thought)
        assertTrue(step.notes.isEmpty())
        assertEquals(1, step.feelings.size)
        assertEquals("", step.said)
        assertEquals(OutingStep.Next.Run(OutingStep.Verb.Back), step.next)
        // The same reply without a kid in front of her is kept whole: this is not a filter on her.
        val free = OutingStep.parse(reply)
        assertEquals(0, free.kidLinesDropped)
        assertEquals(1, free.notes.size)
        assertEquals("SEXY_SENTINEL nsfw lol", free.said)
    }
}
