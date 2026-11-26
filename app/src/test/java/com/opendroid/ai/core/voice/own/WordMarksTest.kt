package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Her lines made clause by clause, the sentence still read whole; and where each word of
 * hers ends: exact at a clause's edges, and inside one placed by how much there is to say,
 * at the quietest moment close by.
 */
class WordMarksTest {

    private fun cps(s: String): IntArray = s.codePoints().toArray()

    @Test
    fun `a sentence is cut after each pause mark, each clause keeping its mark`() {
        // Her Japanese as her voice reads it: two clauses and the end of the sentence.
        val sentence = cps("sorewa#ne↓,ekino#mae↑de,mataasita.")
        val clauses = PiperClauses.split(listOf(sentence), min = 4)
        assertEquals(listOf("sorewa#ne↓,", "ekino#mae↑de,", "mataasita."), clauses.map { String(it.codepoints, 0, it.codepoints.size) })
        assertTrue(clauses[0].opensSentence && !clauses[1].opensSentence)
        assertTrue(clauses.last().closesSentence)
        // Put back together, the clauses are the sentence: no phoneme or mark is changed.
        assertArrayEquals(sentence, clauses.flatMap { it.codepoints.toList() }.toIntArray())
    }

    @Test
    fun `a clause too short to stand alone joins the next, and her English loses only the space after a comma`() {
        val sentence = cps("ʌn, aɪ wʌz θɪŋkɪŋ əbaʊt ðə steɪʃən, ænd ðɛn ðə trɛɪn.")
        val clauses = PiperClauses.split(listOf(sentence))
        // "ʌn," alone is too short: it goes with the clause after it.
        assertEquals(2, clauses.size)
        assertTrue(String(clauses[0].codepoints, 0, clauses[0].codepoints.size).startsWith("ʌn, aɪ"))
        assertEquals("ænd ðɛn ðə trɛɪn.", String(clauses[1].codepoints, 0, clauses[1].codepoints.size))
        assertEquals(0 to 2, clauses[0].rawFrom to clauses[0].rawUntil)
        assertEquals(2 to 3, clauses[1].rawFrom to clauses[1].rawUntil)
        // A short last clause joins the one before it.
        val tail = PiperClauses.split(listOf(cps("aɪ wʌz θɪŋkɪŋ əbaʊt ɪt, jɛs.")))
        assertEquals(1, tail.size)
    }

    @Test
    fun `a sentence with no pause is one clause, exactly as before`() {
        val s = cps("mataasita.")
        val clauses = PiperClauses.split(listOf(s, cps("hai.")))
        assertEquals(2, clauses.size)
        assertArrayEquals(s, clauses[0].codepoints)
        assertTrue(clauses.all { it.opensSentence && it.closesSentence })
        assertEquals(listOf(0, 1), clauses.map { it.sentence })
    }

    @Test
    fun `words are counted in her own text, Japanese two characters to a word`() {
        val text = "so I went, to 駅の前. 23.5 times!"
        val words = WordMarks.words(text)
        assertEquals(listOf("so", "I", "went", "to", "駅の", "前", "23.5", "times"), words.map { text.substring(it.start, it.end) })
        // A kanji weighs two, a digit three.
        assertEquals(3, words[4].weight)
        assertEquals(9, words[6].weight)
        val pieces = WordMarks.pieces(text)
        assertEquals(2, pieces.size)
        assertEquals(listOf(3, 3), pieces[0].map { it.words.size })
    }

    @Test
    fun `when her text and her voice's clauses agree, each clause gets its own words`() {
        val text = "Un, I was thinking about the station, and then the train."
        val sentence = cps("ʌn, aɪ wʌz θɪŋkɪŋ əbaʊt ðə steɪʃən, ænd ðɛn ðə trɛɪn.")
        val clauses = PiperClauses.split(listOf(sentence))
        val plan = WordMarks.plan(text, clauses, listOf(sentence))
        val ends = plan.map { marks -> marks.map { text.substring(0, it.charEnd).substringAfterLast(' ').trimEnd(',') } }
        assertEquals(listOf("Un", "I", "was", "thinking", "about", "the", "station"), ends[0])
        assertEquals(listOf("and", "then", "the", "train"), ends[1])
        // Each clause's last word ends where its voice ends.
        assertTrue(plan.all { it.last().share == 1f })
        // Inside a clause, in order.
        assertTrue(plan[0].zipWithNext().all { (a, b) -> a.share < b.share })
    }

    @Test
    fun `when they do not agree, the words are spread over the sentence by the same weights`() {
        // The speech pass took a clause mark away: her text has two pieces, her voice one.
        val text = "well, okay then"
        val sentence = cps("wɛl oʊkeɪ ðɛn.")
        val clauses = PiperClauses.split(listOf(sentence))
        val plan = WordMarks.plan(text, clauses, listOf(sentence))
        assertEquals(1, plan.size)
        assertEquals(listOf(4, 10, 15), plan[0].map { it.charEnd })
        assertEquals(1f, plan[0].last().share)
        // And when even the sentences differ, over the whole line.
        val two = WordMarks.plan("Mr. Sato came.", PiperClauses.split(listOf(cps("misutaa satoo keim."))), listOf(cps("misutaa satoo keim.")))
        assertEquals(listOf(2, 8, 13), two[0].map { it.charEnd })
    }

    @Test
    fun `a word is placed across the voiced part of its clause, and moved to the dip between words`() {
        val rate = 22_050
        // 100 ms of silence, two 300 ms words with a 40 ms dip between them, 150 ms of pause.
        val word = { n: Int -> FloatArray(n) { (0.3 * sin(2 * PI * 180 * it / rate)).toFloat() } }
        val clause = FloatArray(rate / 10) + word(rate * 3 / 10) + FloatArray(rate * 4 / 100) + word(rate * 3 / 10) + FloatArray(rate * 15 / 100)
        // The first word is a little lighter than the second: the estimate falls short of the dip.
        val marks = listOf(WordMarks.Mark(0.46f, 5), WordMarks.Mark(1f, 11))
        val placed = WordMarks.place(marks, clause, rate)
        val dipStart = rate / 10 + rate * 3 / 10
        val dipEnd = dipStart + rate * 4 / 100
        assertTrue("the first word ends in the dip: ${placed[0].sample} not in $dipStart..$dipEnd", placed[0].sample in dipStart..dipEnd)
        // The last ends where the voice ends, before the pause, within a frame.
        val voiceEnd = dipEnd + rate * 3 / 10
        assertTrue("${placed[1].sample} against $voiceEnd", abs(placed[1].sample - voiceEnd) <= rate / 200)
        assertEquals(listOf(5, 11), placed.map { it.charEnd })
    }

    @Test
    fun `an estimate with no dip near it stays where it is, and marks never go back`() {
        val rate = 22_050
        val steady = FloatArray(rate) { (0.3 * sin(2 * PI * 200 * it / rate)).toFloat() }
        val placed = WordMarks.place(listOf(WordMarks.Mark(0.5f, 3), WordMarks.Mark(0.5f, 6), WordMarks.Mark(1f, 9)), steady, rate)
        assertTrue(abs(placed[0].sample - rate / 2) <= rate / 100)
        assertTrue(placed.zipWithNext().all { (a, b) -> a.sample <= b.sample })
        assertEquals(rate, placed.last().sample)
    }
}
