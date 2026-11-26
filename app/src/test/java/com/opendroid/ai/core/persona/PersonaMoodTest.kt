package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaMood.Feeling
import com.opendroid.ai.core.persona.PersonaMood.Felt
import com.opendroid.ai.core.persona.PersonaMood.Speed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How she feels, carried over: the feel lines she writes, how each feeling fades at the
 * pace she gave it, and how her prompt says it, in words and never as a number.
 */
class PersonaMoodTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val now = 1_800_000_000_000L

    @Test
    fun `a feel line is her words, how strong and how fast it fades, with some and days when left out`() {
        assertEquals(Felt("pissed at him", PersonaMood.STRONG, Speed.HOURS), PersonaMood.parse("feel | pissed at him | strong | hours"))
        // What she left out is some, and days, and is known as left out: the app does not write it for her.
        assertEquals(Felt("restless", strengthWritten = false, speedWritten = false), PersonaMood.parse("feel: restless"))
        assertEquals(Felt("restless", PersonaMood.SOME, Speed.DAYS, strengthWritten = false, speedWritten = false), PersonaMood.parse("feel: restless"))
        // Either order, singular or plural, any case, behind a list dash.
        assertEquals(Felt("bored stiff", PersonaMood.FAINT, Speed.WEEKS), PersonaMood.parse("- Feel | Bored  Stiff | week | faint."))
        assertEquals(Felt("smug", PersonaMood.STRONG, Speed.DAYS, speedWritten = false), PersonaMood.parse("feel: smug | strong"))
        assertEquals(Felt("fond of the rain", PersonaMood.SOME, Speed.WEEKS, strengthWritten = false), PersonaMood.parse("feel | fond of the rain | weeks"))
        assertEquals(Felt("pissed at him", gone = true), PersonaMood.parse("feel | pissed at him | gone"))
        assertEquals(Felt("x".repeat(40), strengthWritten = false, speedWritten = false), PersonaMood.parse("feel: " + "x".repeat(40)))
    }

    @Test
    fun `a line without that form is no feeling`() {
        for (line in listOf(
            "feel |  | strong", "feel | x | very", "feel | x | strong | strong", "feel | x | hours | days",
            "feel | " + "x".repeat(41), "feel | x === y | strong", "feel | x | gone | days", "feeling | x",
            "me | feel | x", "feel | x | strong | hours | more", "feel: ...", "i feel | restless", "feel"
        )) {
            assertNull(line, PersonaMood.parse(line))
        }
    }

    @Test
    fun `feel lines are taken off before notes are read, and what is not taken stays where the notebook tells her of it`() {
        val text = "me | rain | i like rain\nfeel | restless\nfeel: smug | strong\nfeel | bored | some\nfeel | sad | gone\nfeel | odd | very\nNONE"
        val read = PersonaMood.read(text, limit = 3)
        assertEquals(
            listOf(Felt("restless", strengthWritten = false, speedWritten = false), Felt("smug", PersonaMood.STRONG, speedWritten = false), Felt("bored", speedWritten = false)),
            read.felt
        )
        assertEquals("me | rain | i like rain\nfeel | sad | gone\nfeel | odd | very\nNONE", read.rest)
        assertEquals(read.rest, PersonaMood.withoutFeelings(text))
        // The notebook does not take what is left as a note, and says so.
        val notes = PersonaNotes.read(read.rest, limit = PersonaNotes.LINES_PER_PASS)
        assertEquals(listOf("rain"), notes.notes.map { it.key })
        assertEquals(listOf("feel | sad | gone", "feel | odd | very"), notes.notTaken)
        // A last line the length limit broke off is not acted on.
        val cut = PersonaMood.read("feel | restless\nfeel | pissed at him | str", limit = 3, cutOff = true)
        assertEquals(listOf(Felt("restless", strengthWritten = false, speedWritten = false)), cut.felt)
        assertEquals("feel | pissed at him | str", cut.rest)
    }

    private fun word(strength: Int, speed: Speed, age: Long): String? =
        PersonaMood.word(PersonaMood.level(Feeling("x", strength, now - age, speed), now))

    @Test
    fun `when a feeling will have faded away is the moment its level reaches faint's edge, at the pace she gave it`() {
        val hour = 60 * 60_000L
        for (speed in Speed.entries) {
            for (strength in listOf(PersonaMood.FAINT, PersonaMood.SOME, PersonaMood.STRONG)) {
                val feeling = Feeling("bored", strength, 1_000_000L, speed)
                val gone = PersonaMood.goneAt(feeling)
                // Still felt a moment before, gone from then on: the same clock her prompt goes by.
                assertEquals("faint", PersonaMood.word(PersonaMood.level(feeling, gone - 1_000)))
                assertNull(PersonaMood.word(PersonaMood.level(feeling, gone)))
                assertNull(PersonaMood.word(PersonaMood.level(feeling, gone + hour)))
            }
        }
        // Strong over hours: gone after about ten hours (persona/BIO_EMOTIONS).
        val strong = PersonaMood.goneAt(Feeling("bored", PersonaMood.STRONG, 0L, Speed.HOURS))
        assertTrue(strong in 10 * hour..11 * hour)
    }

    @Test
    fun `a fast feeling is strong for an hour or so and gone after a night, a slow one lasts weeks`() {
        // Hours: anger she feels fast and drops fast.
        assertEquals("strong", word(PersonaMood.STRONG, Speed.HOURS, 0))
        assertEquals("strong", word(PersonaMood.STRONG, Speed.HOURS, hour))
        assertEquals("some", word(PersonaMood.STRONG, Speed.HOURS, 3 * hour))
        assertEquals("faint", word(PersonaMood.STRONG, Speed.HOURS, 8 * hour))
        assertNull(word(PersonaMood.STRONG, Speed.HOURS, 11 * hour))
        // Days.
        assertEquals("some", word(PersonaMood.STRONG, Speed.DAYS, day))
        assertEquals("faint", word(PersonaMood.SOME, Speed.DAYS, 3 * day))
        assertNull(word(PersonaMood.SOME, Speed.DAYS, 5 * day))
        // Weeks: fondness is still some after two weeks and gone after about five.
        assertEquals("some", word(PersonaMood.STRONG, Speed.WEEKS, 14 * day))
        assertEquals("faint", word(PersonaMood.STRONG, Speed.WEEKS, 30 * day))
        assertNull(word(PersonaMood.STRONG, Speed.WEEKS, 40 * day))
        assertEquals(4 * hour, Speed.HOURS.halfLifeMillis)
        assertEquals(2 * day, Speed.DAYS.halfLifeMillis)
        assertEquals(14 * day, Speed.WEEKS.halfLifeMillis)
        // A time in the future (a clock that was set back) is no older than now.
        assertEquals("strong", word(PersonaMood.STRONG, Speed.HOURS, -hour))
    }

    @Test
    fun `the same words replace a feeling with a new time, gone lets it go, and no quiet feeling is pushed out by loud ones`() {
        val old = listOf(
            Feeling("pissed at him", PersonaMood.STRONG, now - 9 * hour, Speed.HOURS),
            Feeling("restless", PersonaMood.SOME, now - hour, Speed.DAYS),
            Feeling("over it", PersonaMood.FAINT, now - 10 * day, Speed.DAYS)
        )
        val merged = PersonaMood.merge(old, listOf(Felt("pissed at him", PersonaMood.SOME, Speed.HOURS), Felt("restless", gone = true)), now)
        assertEquals(listOf(Feeling("pissed at him", PersonaMood.SOME, now, Speed.HOURS)), merged)
        // Faded below faint at her own pace: let go at the next write.
        assertTrue(PersonaMood.merge(old.takeLast(1), emptyList(), now).isEmpty())

        // A slow, faint feeling and ten loud short ones: every one is kept, and her page shows the strongest eight.
        val quiet = Felt("soft on nene", PersonaMood.FAINT, Speed.WEEKS)
        val loud = (1..10).map { Felt("mad $it", PersonaMood.STRONG, Speed.HOURS) }
        val kept = PersonaMood.merge(PersonaMood.merge(emptyList(), listOf(quiet), now - hour), loud, now)
        assertEquals(11, kept.size)
        assertEquals(8, PersonaMood.MAX_SHOWN)
        val shown = PersonaMood.block(kept, now).lines()
        assertEquals(8, shown.count { it.startsWith("- ") })
        assertFalse(shown.any { it.startsWith("- soft on nene") })
        // A day later the loud ones have burnt off: the quiet one is in front of her again, as she wrote it.
        val later = PersonaMood.merge(kept, emptyList(), now + day)
        assertEquals(listOf("soft on nene"), later.map { it.words })
        assertTrue(PersonaMood.block(later, now + day).lines().any { it.startsWith("- soft on nene: you wrote it yesterday, faint, fades over weeks") })
    }

    @Test
    fun `her prompt shows each feeling as her own record - her words, when, and what she wrote with them, never how strong it is now`() {
        val feelings = listOf(
            Feeling("pissed at him", PersonaMood.STRONG, now - 5 * hour, Speed.HOURS),
            Feeling("fond of the rain", PersonaMood.STRONG, now - day, Speed.WEEKS),
            Feeling("restless", PersonaMood.SOME, now, Speed.DAYS, strengthWritten = false, speedWritten = false)
        )
        val block = PersonaMood.block(feelings, now)
        assertEquals(
            listOf(
                PersonaMood.HEADING,
                "- fond of the rain: you wrote it yesterday, strong, fades over weeks",
                "- restless: you wrote it just now",
                "- pissed at him: you wrote it 5 h ago, strong, fades within hours",
                PersonaMood.WHERE_SET
            ),
            block.lines()
        )
        assertTrue(PersonaMood.HEADING.startsWith("=== YOUR FEEL LINES (what you wrote of how you felt, and when."))
        assertTrue(PersonaMood.HEADING.endsWith("what you feel now is yours, and how it shows, if it shows) ==="))
        assertEquals("you set them with a feel line in a moment of your own, your notebook pass or your sleep.", PersonaMood.WHERE_SET)
        // At the start of her stream her own time is beats: one word for one thing in one prompt.
        val inStream = PersonaMood.block(feelings, now, inStream = true).lines()
        assertEquals("you set them with a feel line in a beat, your notebook pass or your sleep.", inStream.last())
        assertEquals(block.lines().dropLast(1), inStream.dropLast(1))
        assertFalse(inStream.any { it.contains("moment") })
        // No gauge: nothing says how strong a feeling is now, and no scale, meter or number.
        for (never in listOf(" now (", "faint now", "some now", "strong now", "/10", "level", "score", "%")) assertFalse(never, block.contains(never))
        // A flash she gives the fastest pace is gone within the hour.
        val flash = Feeling("pissed", PersonaMood.STRONG, now, Speed.MINUTES)
        assertEquals("", PersonaMood.block(listOf(flash), now + hour))
        assertEquals(Speed.MINUTES, PersonaMood.fields("pissed | minutes")!!.speed)
        // What she left out is not written for her.
        val bare = PersonaMood.fields("bored stiff")!!
        assertFalse(bare.strengthWritten)
        assertFalse(bare.speedWritten)
        // Nothing kept, nothing said.
        assertEquals("", PersonaMood.block(emptyList(), now))
        assertEquals("", PersonaMood.block(listOf(Feeling("gone by now", PersonaMood.FAINT, now - 30 * day, Speed.HOURS)), now))
    }

    @Test
    fun `where a host could read the prompt a feeling that can be about him stays on the phone, and she is told how many`() {
        val feelings = listOf(
            Feeling("pissed at him", PersonaMood.STRONG, now, Speed.HOURS),
            Feeling("missing us", PersonaMood.SOME, now, Speed.WEEKS),
            Feeling("sam is a pain", PersonaMood.SOME, now, Speed.DAYS),
            Feeling("restless", PersonaMood.SOME, now, Speed.DAYS)
        )
        val block = PersonaMood.block(feelings, now, leaveOut = PersonaMood.aboutHim("Sam"))
        assertTrue(block, block.contains("- restless: you wrote it just now"))
        for (held in listOf("pissed", "missing", "pain")) assertFalse(held, block.contains(held))
        assertTrue(block, block.contains("(3 more are not shown: they can be about him, and this goes through a hosted service that can read what it is sent. they are still on the phone.)"))
        val page = PersonaMood.pageLines(feelings.take(1), now, leaveOut = PersonaMood.aboutHim("Sam"))
        assertEquals(listOf(PersonaMood.heldBackLine(1)), page)
        assertTrue(PersonaMood.heldBackLine(1)!!.startsWith("(1 more is not shown: it can be about him"))
    }

    @Test
    fun `what is stored comes back as it was, and what cannot be read is no feeling`() {
        val feelings = listOf(
            Feeling("pissed at him", PersonaMood.STRONG, now, Speed.HOURS),
            Feeling("fond of the rain", PersonaMood.FAINT, now - day, Speed.WEEKS)
        )
        assertEquals(feelings, PersonaMood.decode(PersonaMood.encode(feelings)))
        for (broken in listOf(null, "", "{", "[{\"w\":1}]", "not json")) assertTrue("$broken", PersonaMood.decode(broken).isEmpty())
        // An entry this build cannot read is left out; the others stay.
        val mixed = """[{"w":"restless","s":2,"a":$now,"v":"DAYS"},{"w":"odd","s":2,"a":$now,"v":"MONTHS"},{"w":"x === y","s":2,"a":$now,"v":"DAYS"},{"w":"loud","s":9,"a":$now,"v":"HOURS"}]"""
        assertEquals(
            listOf(Feeling("restless", 2, now, Speed.DAYS), Feeling("loud", PersonaMood.STRONG, now, Speed.HOURS)),
            PersonaMood.decode(mixed)
        )
    }
}
