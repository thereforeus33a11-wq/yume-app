package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonaNotesTest {

    @Test
    fun `a well formed line becomes a note`() {
        val note = PersonaNotes.parseLine("user | hive | he keeps 9 hives and talks about it too much")
        assertEquals(Note(Kind.USER, "hive", "he keeps 9 hives and talks about it too much"), note)
        assertEquals("yume.user.hive", note!!.storageKey)
    }

    @Test
    fun `keys are normalised and bullets tolerated`() {
        val note = PersonaNotes.parseLine("- Opinion | Bad Jokes | his jokes are bad and he knows")
        assertEquals(Note(Kind.OPINION, "bad-jokes", "his jokes are bad and he knows"), note)
    }

    @Test
    fun `lines that do not fit the form are dropped`() {
        for (line in listOf(
            "", "NONE", "# comment", "user | hive", "mood | x1 | something", "user | !! | text",
            "user | a | too short key", "user | ok-key | hi", "just a sentence about him"
        )) {
            assertNull(line, PersonaNotes.parseLine(line))
        }
    }

    @Test
    fun `long text is cut and control characters removed`() {
        val note = PersonaNotes.parseLine("rel | stage | " + "x".repeat(500) + "\u0007")!!
        assertEquals(PersonaNotes.NOTE_CEILING_CHARS, note.text.length)
        assertFalse(note.text.contains('\u0007'))
        // The cut is said in the note itself, so what is left is not taken for the whole.
        assertTrue(note.text.endsWith(PersonaPrompts.CUT_MARK))
    }

    @Test
    fun `a reading says which notes it shortened, and a note that only carries the mark of an earlier cut is not one`() {
        val long = "rel | stage | " + "x".repeat(500)
        val cutBefore = PersonaNotes.parseLine(long)!!
        // The note as it was stored after that cut, and as "Copy her notebook" writes it: under 400 characters, mark and all.
        val copied = cutBefore.toLine()
        assertTrue(copied.contains(PersonaPrompts.CUT_MARK))

        val reading = PersonaNotes.read("me | soda | melon soda is mine\n$copied\n" + long.replace("stage", "stage-2"))

        assertEquals(listOf("soda", "stage", "stage-2"), reading.notes.map { it.key })
        assertEquals(listOf("stage-2"), reading.shortened.map { it.key })
        assertEquals(cutBefore, reading.notes[1])
        // A thread that was cut keeps its status behind the mark, and counts all the same.
        val thread = PersonaNotes.read("thread | tab | " + "y".repeat(500) + " | closed")
        assertEquals(thread.notes, thread.shortened)
        assertTrue(thread.notes.single().text.endsWith(PersonaPrompts.CUT_MARK + " | closed"))
        // The last line under a key is the note: a short one written over a long one was not shortened.
        assertTrue(PersonaNotes.read("$long\nrel | stage | past the polite part").shortened.isEmpty())
        assertEquals(listOf("stage"), PersonaNotes.read("rel | stage | past the polite part\n$long").shortened.map { it.key })
        // A line the length limit broke off is taken out of both.
        val broken = PersonaNotes.withoutBrokenLine(PersonaNotes.read("me | soda | melon soda is mine\n$long"), "me | soda | melon soda is mine\n$long")
        assertEquals(listOf("soda"), broken.notes.map { it.key })
        assertTrue(broken.shortened.isEmpty())
    }

    @Test
    fun `a note that runs over what she is told is kept whole, up to twice that length`() {
        assertEquals(200, PersonaNotes.MAX_NOTE_CHARS)
        assertEquals(400, PersonaNotes.NOTE_CEILING_CHARS)
        // A model cannot count characters. This thread is some 230 long, and she closed it.
        val text = "he promised the voice model before the rig, then spent two weeks on boots and called it progress. " +
            "i told him twice. he says after payday. i do not believe him and i stopped asking, which he will " +
            "notice in about a month | closed"
        assertTrue(text.length in 201..399)
        val note = PersonaNotes.parseLine("thread | rig-voice | $text")!!
        assertEquals(text, note.text)
        assertTrue(note.isClosedThread)
        assertFalse(note.text.contains(PersonaPrompts.CUT_MARK))
        assertTrue(PersonaNotes.read("thread | rig-voice | $text").shortened.isEmpty())
    }

    @Test
    fun `a thread that is too long is cut between two words and keeps its status, so a closed one stays closed`() {
        val phrase = "the tab at the host club went up again and momo still has not paid it back "
        val body = "street story: " + phrase.repeat(6)
        assertTrue(body.length > PersonaNotes.NOTE_CEILING_CHARS)
        for (status in listOf("open", "stalled", "closed")) {
            val note = PersonaNotes.parseLine("thread | momo-tab | $body| $status")!!
            assertTrue(note.text, note.text.length <= PersonaNotes.NOTE_CEILING_CHARS)
            assertTrue(note.text, note.text.endsWith(PersonaPrompts.CUT_MARK + " | $status"))
            assertEquals(status == "closed", note.isClosedThread)
            // Not in the middle of a word.
            val lastWord = note.text.substringBefore(PersonaPrompts.CUT_MARK).substringAfterLast(' ')
            assertTrue(lastWord, lastWord in phrase.trim().split(' '))
        }
        // Only a thread has a status: the same words at the end of another note are its text.
        val user = PersonaNotes.parseLine("user | door | " + "x".repeat(500) + " | closed")!!
        assertTrue(user.text.endsWith(PersonaPrompts.CUT_MARK))
    }

    @Test
    fun `the last line of a reply that broke off at the length limit is not kept as a whole note`() {
        val content = "me | soda | melon soda is mine\nuser | bees | he keeps bees and sells the ho"
        val reading = PersonaNotes.read(content, limit = 5)
        assertEquals(listOf("soda", "bees"), reading.notes.map { it.key })

        val cutOff = PersonaNotes.withoutBrokenLine(reading, content)
        assertEquals(listOf("soda"), cutOff.notes.map { it.key })
        assertEquals(listOf("user | bees | he keeps bees and sells the ho"), cutOff.notTaken)

        // A last line that was no note anyway changes nothing, and neither does an empty reply.
        val talk = "me | soda | melon soda is mine\nand that is all i"
        assertEquals(listOf("soda"), PersonaNotes.withoutBrokenLine(PersonaNotes.read(talk), talk).notes.map { it.key })
        assertTrue(PersonaNotes.withoutBrokenLine(PersonaNotes.read(""), "").notes.isEmpty())
    }

    @Test
    fun `a key is made to fit instead of losing the note under it`() {
        assertEquals("dads-job", PersonaNotes.parseLine("user | dad's-job | his dad drives a truck")!!.key)
        assertEquals("dads-job", PersonaNotes.parseLine("user | Dad\u2019s Job | his dad drives a truck")!!.key)
        assertEquals("v2-0-rig", PersonaNotes.parseLine("thread | v2.0_rig | the rig is half done | open")!!.key)
        // A slug that is too long is cut to the longest key there is, and still parses.
        val long = PersonaNotes.parseLine("user | the story of the day he found the first swarm in the orchard | he tells it at every dinner")!!
        assertEquals("the-story-of-the-day-he-found-the-first", long.key)
        assertEquals(long, PersonaNotes.parseLine(long.toLine()))
        // What is no key at all is still none.
        assertNull(PersonaNotes.parseLine("user | ?! | he tells it at every dinner"))
    }

    @Test
    fun `reading a block says which lines were meant as notes and were not taken`() {
        val reading = PersonaNotes.read(
            """
            NONE
            a word of talk that is no note
            # a comment | with a bar
            me | soda | melon soda is mine
            mood | x1 | not a kind the notebook has
            user | bees
            user | bees | he keeps bees
            rel | stage | past the polite part
            """.trimIndent(),
            limit = 2
        )
        assertEquals(listOf("soda", "bees"), reading.notes.map { it.key })
        // No kind, no text, and one line past the limit. Talk, NONE and a comment are not counted.
        assertEquals(
            listOf("mood | x1 | not a kind the notebook has", "user | bees", "rel | stage | past the polite part"),
            reading.notTaken
        )
        assertEquals(reading.notes, PersonaNotes.parse("me | soda | melon soda is mine\nuser | bees | he keeps bees"))
        assertTrue(PersonaNotes.read("NONE").notTaken.isEmpty())
    }

    @Test
    fun `parse keeps the last note per key and honours the limit`() {
        val text = """
            user | bee | he keeps 9 hives
            chatter that is not a note
            user | bee | he sold the hive
            thread | body | 3d model: rig still missing | open
            opinion | hosts | hosts are scammers with good hair
            fix | emoji | stop ending lines with an emoji
        """.trimIndent()
        val all = PersonaNotes.parse(text)
        assertEquals(listOf("he sold the hive"), all.filter { it.key == "bee" }.map { it.text })
        assertEquals(4, all.size)
        assertEquals(2, PersonaNotes.parse(text, limit = 2).size)
    }

    @Test
    fun `a closed thread is recognised`() {
        assertTrue(PersonaNotes.parseLine("thread | body | rig finished | closed")!!.isClosedThread)
        assertFalse(PersonaNotes.parseLine("thread | body | rig missing | open")!!.isClosedThread)
        assertFalse(PersonaNotes.parseLine("user | door | he closed the shop | closed")!!.isClosedThread)
    }

    @Test
    fun `storage round trip and foreign rows`() {
        val note = Note(Kind.THREAD, "body", "rig missing | open")
        assertEquals(note, PersonaNotes.fromStorage(note.storageKey, note.text))
        assertNull(PersonaNotes.fromStorage("wife_name", "Sara"))
        assertNull(PersonaNotes.fromStorage("yume.meta.seeded", "1"))
        assertNull(PersonaNotes.fromStorage("yume.user.", "x"))
    }

    @Test
    fun `render groups the notes under headings in a fixed order, what he corrected first`() {
        val notes = listOf(
            Note(Kind.OPINION, "hosts", "hosts are scammers"),
            Note(Kind.USER, "bee", "he keeps 9 hives"),
            Note(Kind.ME, "soda", "melon soda is mine and i do not share"),
            Note(Kind.FIX, "emoji", "an emoji at the end of every line read as fake"),
            Note(Kind.THREAD, "body", "rig missing | open"),
            Note(Kind.REL, "stage", "past the polite part")
        )
        val block = PersonaNotes.render(notes)
        val order = listOf(
            "What he corrected or called fake (the detail as it is now, or the line and what was off: examples, not a ban list):",
            "- an emoji at the end of every line read as fake",
            "Where you two stand:",
            "- past the polite part",
            "Who you are now (your own call, newer than your files; you change it when you change):",
            "- melon soda is mine and i do not share",
            "What you know about him:",
            "- he keeps 9 hives",
            "Still going on:",
            "- rig missing | open",
            "What you think now:",
            "- hosts are scammers"
        )
        assertEquals(order.joinToString("\n"), block)
        // A correction is an example she keeps, not an order she now follows.
        assertFalse(block.contains("this is how you do it now"))
        assertEquals("", PersonaNotes.render(emptyList()))
    }

    private fun sized(kind: Kind, key: String, chars: Int) = Note(kind, key, "$key ".padEnd(chars, 'x'))

    @Test
    fun `what he corrected gets a third of the room at most, so it cannot push out the rest`() {
        // Each note costs 100 characters: twelve corrections would have filled the room alone.
        val fixes = (1..12).map { sized(Kind.FIX, "fix-$it", 97) }
        val aboutHim = (1..12).map { sized(Kind.USER, "him-$it", 97) }

        val block = PersonaNotes.render(fixes + aboutHim, maxChars = 1200)

        val shownFixes = (1..12).filter { block.contains("- fix-$it x") }
        val shownAboutHim = (1..12).filter { block.contains("- him-$it x") }
        // A third of 1,200 holds the four newest corrections; the rest of the room is for the rest.
        assertEquals(listOf(1, 2, 3, 4), shownFixes)
        assertEquals((1..8).toList(), shownAboutHim)
        assertTrue(block.indexOf("- fix-1 ") < block.indexOf("- him-1 "))
        assertTrue(block, block.endsWith("\n(12 older notes of yours are not shown here)"))
    }

    @Test
    fun `corrections beyond their third are still shown when everything else has had its place`() {
        val fixes = (1..6).map { sized(Kind.FIX, "fix-$it", 97) }
        val block = PersonaNotes.render(fixes + Note(Kind.USER, "bees", "he keeps bees"), maxChars = 1200)
        for (number in 1..6) assertTrue("fix-$number", block.contains("- fix-$number x"))
        assertTrue(block.contains("- he keeps bees"))
        assertFalse(block.contains("not shown"))
    }

    @Test
    fun `notes that do not fit are counted in one line, and they are always the older ones`() {
        val views = (1..6).map { Note(Kind.OPINION, "view-$it", "view number $it holds") }

        // Each costs 22 characters, so 70 hold three.
        assertEquals(
            "What you think now:\n- view number 1 holds\n- view number 2 holds\n- view number 3 holds\n" +
                "(3 older notes of yours are not shown here)",
            PersonaNotes.render(views, maxChars = 70)
        )
        assertTrue(PersonaNotes.render(views.take(4), maxChars = 70).endsWith("\n(1 older note of yours is not shown here)"))
        assertFalse(PersonaNotes.render(views, maxChars = 6 * 22).contains("not shown"))

        // A short old note does not slip in past a newer one that did not fit.
        val uneven = listOf(
            Note(Kind.OPINION, "aa", "a".repeat(30)),
            Note(Kind.OPINION, "bb", "b".repeat(60)),
            Note(Kind.OPINION, "cc", "short")
        )
        val cut = PersonaNotes.render(uneven, maxChars = 50)
        assertTrue(cut.contains("a".repeat(30)))
        assertFalse(cut, cut.contains("short"))
        assertTrue(cut, cut.endsWith("(2 older notes of yours are not shown here)"))
    }

    @Test
    fun `the room holds the notebook she really has`() {
        assertEquals(9000, PersonaNotes.PROMPT_BUDGET_CHARS)
        // Sixty notes of 120 characters: far more than the old room of 2,400 held.
        val notebook = (1..60).map { sized(if (it % 2 == 0) Kind.USER else Kind.THREAD, "note-$it", 120) }
        val block = PersonaNotes.render(notebook)
        assertFalse(block.contains("not shown"))
        for (number in 1..60) assertTrue("note-$number", block.contains("- note-$number x"))
        assertEquals(60, PersonaNotes.renderForReview(notebook).lines().size)
    }

    @Test
    fun `closed threads have a heading of their own after the open ones, and only the newest five are shown`() {
        val closed = (1..7).map { Note(Kind.THREAD, "tab-$it", "street story: tab $it is paid off | closed") }
        val notes = listOf(Note(Kind.THREAD, "boots", "street story: saving for the boots | open")) +
            closed + Note(Kind.OPINION, "hosts", "hosts are scammers")

        val block = PersonaNotes.render(notes)

        val open = block.indexOf("Still going on:\n- street story: saving for the boots | open")
        val over = block.indexOf("Over, and you remember how it went:\n- street story: tab 1 is paid off | closed")
        val views = block.indexOf("What you think now:")
        assertTrue(block, open >= 0 && over > open && views > over)
        for (number in 1..5) assertTrue(block.contains("tab $number is paid off"))
        for (number in 6..7) assertFalse(block.contains("tab $number is paid off"))
        assertTrue(block.endsWith("\n(2 older notes of yours are not shown here)"))

        // The notebook pass is shown every one of them, so she can still reopen or reword one.
        // What she thinks now comes first on it, so she can always change it.
        val review = PersonaNotes.renderForReview(notes)
        assertEquals(listOf(notes.last().toLine()) + notes.dropLast(1).map { it.toLine() }, review.lines())
    }

    @Test
    fun `when room runs out, how a street story ended goes before anything about him or the two of them`() {
        val notes = listOf(
            Note(Kind.THREAD, "tab", "street story: the tab is paid | closed"),
            Note(Kind.USER, "bees", "he keeps bees"),
            Note(Kind.REL, "stage", "we are past the polite part")
        )
        // Room for the two older notes only: the newest one is the closed thread, and it is the one left out.
        val block = PersonaNotes.render(notes, maxChars = (13 + 3) + (27 + 3))
        assertTrue(block.contains("- he keeps bees"))
        assertTrue(block.contains("- we are past the polite part"))
        assertFalse(block.contains("the tab is paid"))
        assertFalse(block.contains("Over, and you remember how it went"))
        assertTrue(block.endsWith("\n(1 older note of yours is not shown here)"))
    }

    @Test
    fun `the notebook pass is shown the same notes as her chat prompt, and the same line when some did not fit`() {
        val notes = (1..6).map { Note(Kind.USER, "fact-$it", "fact number $it about him") }

        val chat = PersonaNotes.render(notes, maxChars = 90)
        val review = PersonaNotes.renderForReview(notes, maxChars = 90)

        assertEquals(
            listOf(
                "user | fact-1 | fact number 1 about him",
                "user | fact-2 | fact number 2 about him",
                "user | fact-3 | fact number 3 about him",
                "(3 older notes of yours are not shown here)"
            ),
            review.lines()
        )
        for (number in 1..3) assertTrue(chat.contains("- fact number $number about him"))
        for (number in 4..6) assertFalse(chat.contains("fact number $number about him"))
        assertTrue(chat.endsWith("(3 older notes of yours are not shown here)"))
    }

    @Test
    fun `she has a kind for what she settles about herself`() {
        val note = PersonaNotes.parseLine("me | soda | melon soda is mine and i do not share")!!
        assertEquals(Note(Kind.ME, "soda", "melon soda is mine and i do not share"), note)
        assertEquals("yume.me.soda", note.storageKey)
        assertEquals(note, PersonaNotes.fromStorage(note.storageKey, note.text))
        // The rows that record what the app did are still not notes.
        assertNull(PersonaNotes.fromStorage("yume.meta.lastreflection", "1700000000000"))
    }

    @Test
    fun `what she saw has a heading of its own and is never shown as told or as a correction`() {
        val notes = listOf(
            Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread and he calls me messy"),
            Note(Kind.USER, "calendar", "Saw: the hive inspector is in his calendar for friday"),
            Note(Kind.FIX, "wall", "saw: the wallpaper is still the old render"),
            Note(Kind.USER, "bees", "he keeps bees")
        )
        assertTrue(notes.take(3).all { it.isSeen })
        assertFalse(notes.last().isSeen)
        assertFalse(Note(Kind.USER, "saw", "he saw: nothing, he says").isSeen)

        assertEquals(
            "What you know about him:\n- he keeps bees\n" +
                "Things you saw (seen, not told):\n" +
                "- saw: his inbox has 4,000 unread and he calls me messy\n" +
                "- Saw: the hive inspector is in his calendar for friday\n" +
                "- saw: the wallpaper is still the old render",
            PersonaNotes.render(notes)
        )
    }

    private val aboutHim = PersonaNotes.aboutHim("Sam")

    @Test
    fun `every note that can be about him counts as one, whatever kind it was filed under`() {
        val his = listOf(
            // The kinds that are about him or about the two of them.
            Note(Kind.USER, "bees", "keeps bees"),
            Note(Kind.REL, "stage", "past the polite part"),
            // A thread or an opinion can be about him without a word that says so.
            Note(Kind.THREAD, "job-hunt", "interview at the cannery on friday, the flat is gone if it fails | open"),
            Note(Kind.OPINION, "jokes", "the jokes are bad"),
            // A note about herself, a correction or a street story that speaks of him.
            Note(Kind.ME, "soda", "i like that he brings melon soda"),
            Note(Kind.ME, "plans", "we are building my body"),
            Note(Kind.FIX, "eyes", "my eyes are dark, sam said the render had doll eyes"),
            Note(Kind.THREAD, "boots", "street story: told discount about him and his hives | open"),
            Note(Kind.ME, "his-ring-jokes", "ring jokes are off the table"),
            Note(Kind.ME, "lines", "hes wrong about the hoops"),
            // What she saw on his screen, under any kind.
            Note(Kind.ME, "inbox", "saw: 4,000 unread")
        )
        for (note in his) assertTrue(note.toLine(), aboutHim(note))

        val hers = listOf(
            Note(Kind.ME, "soda", "melon soda is mine and i do not share"),
            Note(Kind.FIX, "emoji", "an emoji at the end of every line read as fake"),
            Note(Kind.THREAD, "boots", "street story: 11,000 yen toward the boots | open"),
            Note(Kind.OPINION, "hosts", "street story: hosts are scammers with good hair"),
            // Words that only look like one of his: "the", "she", "house", "usual", "samurai".
            Note(Kind.ME, "taste", "the usual house rule: she who pays picks. samurai films are fine")
        )
        for (note in hers) assertFalse(note.toLine(), aboutHim(note))
        // Without a name on the profile the rest of the test is the same.
        assertFalse(PersonaNotes.canBeAboutHim(hers.last()))
        assertTrue(PersonaNotes.canBeAboutHim(his[4]))
        assertFalse(PersonaNotes.canBeAboutHim(Note(Kind.FIX, "eyes", "my eyes are dark, sam said so")))
    }

    @Test
    fun `where the notes about him are left out, what she saw and every thread and opinion go with them`() {
        val notes = listOf(
            Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread"),
            Note(Kind.THREAD, "screen", "saw: he is still on the rig tutorial | open"),
            Note(Kind.OPINION, "hosts", "hosts are scammers"),
            Note(Kind.THREAD, "boots", "street story: 11,000 yen toward the boots | open"),
            Note(Kind.ME, "soda", "melon soda is mine"),
            Note(Kind.USER, "bees", "he keeps bees")
        )
        val withoutHim = PersonaNotes.render(notes, leaveOut = aboutHim)
        assertEquals(
            "Who you are now (your own call, newer than your files; you change it when you change):\n- melon soda is mine\n" +
                "Still going on:\n- street story: 11,000 yen toward the boots | open",
            withoutHim
        )
        assertEquals(
            // Who she is now comes first on the notebook pass's page.
            "me | soda | melon soda is mine\nthread | boots | street story: 11,000 yen toward the boots | open",
            PersonaNotes.renderForReview(notes, leaveOut = aboutHim)
        )
        // Notes that are left out are not counted as notes that did not fit.
        assertFalse(withoutHim.contains("not shown"))
        // With nothing left out she has all of it.
        assertTrue(PersonaNotes.render(notes).contains("saw: his inbox has 4,000 unread"))
        assertTrue(PersonaNotes.render(notes).contains("- hosts are scammers"))
    }

    @Test
    fun `a note about what she saw is not written over blind, and not piled up`() {
        val existing = listOf(
            Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread"),
            Note(Kind.ME, "soda", "melon soda is mine")
        )
        val stored = PersonaNotes.besideUnseen(
            listOf(
                // Lands on the key of a note she was not shown: goes beside it.
                Note(Kind.OPINION, "inbox", "an inbox is a diary nobody edits"),
                // Says again what the hidden note says: dropped.
                Note(Kind.OPINION, "inbox-again", "Saw: his inbox has  4,000 unread"),
                // A note she could see is replaced, as it always is.
                Note(Kind.ME, "soda", "melon soda is mine and i do not share")
            ),
            existing,
            leftOut = aboutHim
        )
        assertEquals(
            listOf(
                Note(Kind.OPINION, "inbox-unseen", "an inbox is a diary nobody edits"),
                Note(Kind.ME, "soda", "melon soda is mine and i do not share")
            ),
            stored
        )
    }

    @Test
    fun `the copied notebook reads back as the same notes, oldest first`() {
        val newestFirst = listOf(
            Note(Kind.THREAD, "tab", "street story: the tab is paid | closed"),
            Note(Kind.ME, "soda", "melon soda is mine and i do not share"),
            Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread"),
            Note(Kind.USER, "bees", "he keeps bees")
        )
        val copied = PersonaNotes.export(newestFirst)
        assertEquals("user | bees | he keeps bees", copied.lines().first())
        // Handed over again, later lines count as newer: the order survives the move.
        assertEquals(newestFirst.reversed(), PersonaNotes.parse(copied))
        assertEquals("", PersonaNotes.export(emptyList()))
    }

    private val mixed = listOf(
        Note(Kind.USER, "bees", "he keeps bees"),
        Note(Kind.REL, "stage", "we are past the polite part"),
        Note(Kind.USER, "tea", "he drinks oolong"),
        Note(Kind.THREAD, "hive", "the second hive is not built | open"),
        Note(Kind.FIX, "emoji", "no emoji at the end of every line"),
        Note(Kind.OPINION, "hosts", "hosts are scammers")
    )

    @Test
    fun `notes that are left out are not rendered and everything else still is`() {
        val all = PersonaNotes.render(mixed)
        assertTrue(all.contains("What you know about him:"))
        assertTrue(all.contains("- he keeps bees"))
        assertEquals(all, PersonaNotes.render(mixed, leaveOut = null))

        val withoutHim = PersonaNotes.render(mixed, leaveOut = aboutHim)
        for (gone in listOf("What you know about him", "bees", "oolong", "past the polite part", "second hive", "hosts are scammers")) {
            assertFalse(gone, withoutHim.contains(gone))
        }
        // What is hers alone is still there.
        assertTrue(withoutHim, withoutHim.contains("- no emoji at the end of every line"))
        assertEquals("", PersonaNotes.render(mixed.filter { it.kind == Kind.USER }, leaveOut = aboutHim))
    }

    @Test
    fun `the notebook shown for review leaves the same notes out`() {
        val all = PersonaNotes.renderForReview(mixed)
        assertTrue(all.contains("user | bees | he keeps bees"))
        assertEquals(mixed.size, all.lines().size)

        val hers = listOf(
            Note(Kind.ME, "soda", "melon soda is mine and i do not share"),
            Note(Kind.ME, "ring", "the ring stays on"),
            Note(Kind.THREAD, "boots", "street story: 11,000 yen toward the boots | open")
        )
        val withoutHim = PersonaNotes.renderForReview(mixed + hers, leaveOut = aboutHim)
        assertFalse(withoutHim, withoutHim.contains("user |"))
        assertFalse(withoutHim, withoutHim.contains("bees"))
        assertEquals(4, withoutHim.lines().size)
        assertTrue(withoutHim.contains("fix | emoji | no emoji at the end of every line"))
        // A note that is left out does not use up the room of one that is shown, and is
        // not counted among the ones that did not fit. Who she is now comes first; the room
        // after it holds the thread and not the correction.
        val tight = PersonaNotes.renderForReview(mixed + hers, maxChars = (37 + 3) + (17 + 3) + (48 + 3), leaveOut = aboutHim)
        assertEquals(
            "me | soda | melon soda is mine and i do not share\n" +
                "me | ring | the ring stays on\n" +
                "thread | boots | street story: 11,000 yen toward the boots | open\n" +
                "(1 older note of yours is not shown here)",
            tight
        )
    }

    @Test
    fun `a note written without sight of the ones about him goes beside them, not over them`() {
        val existing = listOf(
            Note(Kind.USER, "bees", "he keeps bees and sells the honey at the market"),
            Note(Kind.USER, "bees-2", "he lost a hive last winter"),
            Note(Kind.REL, "stage", "we are past the polite part"),
            Note(Kind.ME, "soda", "melon soda is mine")
        )
        val changes = listOf(
            Note(Kind.USER, "bees", "he is building a second hive"),
            Note(Kind.USER, "tea", "he drinks oolong"),
            Note(Kind.REL, "stage", "he asks before he assumes now"),
            // She was shown this one. What she writes under its key replaces it, even
            // though the new words speak of him.
            Note(Kind.ME, "soda", "melon soda is mine, and he knows not to touch it")
        )

        val stored = PersonaNotes.besideUnseen(changes, existing, leftOut = aboutHim)

        // The note she could not see keeps its key, so it is not replaced. Neither is
        // "bees-2", which she may have written herself with all of her notebook in sight.
        assertEquals(Note(Kind.USER, "bees-unseen", "he is building a second hive"), stored[0])
        // A new key is stored as she wrote it.
        assertEquals(changes[1], stored[1])
        // Where the two of them stand was not on the page either.
        assertEquals(Note(Kind.REL, "stage-unseen", "he asks before he assumes now"), stored[2])
        assertEquals(changes[3], stored[3])
        // With all of the notebook in front of her a change replaces the note, as it always has.
        assertEquals(changes, PersonaNotes.besideUnseen(changes, existing, leftOut = null))
    }

    @Test
    fun `the notebook pass is told which notes were on its page`() {
        val notes = (1..6).map { Note(Kind.USER, "fact-$it", "fact number $it about him") }

        val all = PersonaNotes.review(notes)
        assertEquals(notes.map { it.storageKey }.toSet(), all.shownKeys)
        assertEquals(PersonaNotes.renderForReview(notes), all.text)

        // Room for three: the keys are those of the three lines, and of nothing else.
        val tight = PersonaNotes.review(notes, maxChars = 90)
        assertEquals(setOf("yume.user.fact-1", "yume.user.fact-2", "yume.user.fact-3"), tight.shownKeys)
        assertEquals(PersonaNotes.renderForReview(notes, maxChars = 90), tight.text)

        // A note that is left out is not on the page either.
        val withoutHim = PersonaNotes.review(notes + Note(Kind.ME, "soda", "melon soda is mine"), leaveOut = aboutHim)
        assertEquals(setOf("yume.me.soda"), withoutHim.shownKeys)
        assertEquals(emptySet<String>(), PersonaNotes.review(emptyList()).shownKeys)
    }

    @Test
    fun `a note the page had no room for is not written over blind either`() {
        // Newest first. The page holds the two newest; the two about his work are older.
        val existing = listOf(
            Note(Kind.OPINION, "hosts", "hosts are scammers"),
            Note(Kind.USER, "tea", "he drinks oolong"),
            Note(Kind.USER, "work", "he does night shifts at the bakery and sleeps at 3am because of it"),
            Note(Kind.REL, "stage", "past the polite part")
        )
        val page = PersonaNotes.review(existing, maxChars = (18 + 3) + (16 + 3))
        assertEquals(setOf("yume.opinion.hosts", "yume.user.tea"), page.shownKeys)
        assertTrue(page.text.endsWith("(2 older notes of yours are not shown here)"))

        val changes = listOf(
            // The obvious slug, which a note she was not shown already has: goes beside it.
            Note(Kind.USER, "work", "he was up late working again"),
            // A note that was on the page is replaced, as it always is.
            Note(Kind.USER, "tea", "he gave up oolong for mint"),
            // The same words as a note she was not shown, under its key: nothing to store.
            Note(Kind.REL, "stage", "Past the  polite part"),
            // A new key is stored as she wrote it.
            Note(Kind.ME, "soda", "melon soda is mine")
        )

        // Nothing is held back by route here: only the page was too small.
        val stored = PersonaNotes.besideUnseen(changes, existing, shownKeys = page.shownKeys)

        assertEquals(
            listOf(
                Note(Kind.USER, "work-unseen", "he was up late working again"),
                Note(Kind.USER, "tea", "he gave up oolong for mint"),
                Note(Kind.ME, "soda", "melon soda is mine")
            ),
            stored
        )
        // With the whole notebook on the page every change replaces its note.
        val whole = PersonaNotes.review(existing)
        assertEquals(changes, PersonaNotes.besideUnseen(changes, existing, shownKeys = whole.shownKeys))
    }

    @Test
    fun `a note she was handed while the pass was being written is not written over by it`() {
        val shown = listOf(Note(Kind.REL, "stage", "past the polite part"))
        val page = PersonaNotes.review(shown)
        // It came into the notebook after the page was made.
        val existing = listOf(Note(Kind.USER, "bees", "he keeps bees and sells the honey")) + shown

        val stored = PersonaNotes.besideUnseen(
            listOf(Note(Kind.USER, "bees", "he keeps bees")),
            existing,
            shownKeys = page.shownKeys
        )

        assertEquals(listOf(Note(Kind.USER, "bees-unseen", "he keeps bees")), stored)
    }

    @Test
    fun `a moved note keeps a key that still parses, and the same words are not stored twice`() {
        val longKey = "a".repeat(40)
        val existing = listOf(
            Note(Kind.USER, longKey, "he keeps bees"),
            Note(Kind.USER, "tea", "he drinks oolong"),
            Note(Kind.USER, "hives", "He has  two hives.")
        )
        val stored = PersonaNotes.besideUnseen(
            listOf(
                Note(Kind.USER, longKey, "he keeps two hives"),
                // The same words as a note she has: under its own key, and under another one.
                Note(Kind.USER, "tea", "he drinks oolong"),
                Note(Kind.USER, "apiary", "he has two hives."),
                // The same words under another kind are another note.
                Note(Kind.OPINION, "tea", "he drinks oolong")
            ),
            existing,
            leftOut = aboutHim
        )

        assertEquals(2, stored.size)
        assertEquals("a".repeat(33) + PersonaNotes.BESIDE_SUFFIX, stored[0].key)
        assertEquals(stored[0], PersonaNotes.parseLine(stored[0].toLine()))
        assertEquals(Note(Kind.OPINION, "tea", "he drinks oolong"), stored[1])
    }

    @Test
    fun `pass after pass without sight of a note, the same words are kept once and new words replace nothing`() {
        val notebook = LinkedHashMap<String, Note>()
        fun store(changes: List<Note>) {
            val existing = notebook.values.toList()
            for (note in PersonaNotes.besideUnseen(changes, existing, leftOut = aboutHim)) {
                notebook[note.storageKey] = note
            }
        }
        notebook["seen"] = Note(Kind.USER, "family", "his mom lives in osaka")

        // The same line comes back three times: it is kept once.
        repeat(3) { store(listOf(Note(Kind.USER, "family", "he has a sister, mika"))) }
        assertEquals(
            listOf(Note(Kind.USER, "family", "his mom lives in osaka"), Note(Kind.USER, "family-unseen", "he has a sister, mika")),
            notebook.values.toList()
        )

        // A later pass says something new under the same key. Her prompt tells her such a
        // line replaces nothing, and it does not: the sister is still there.
        repeat(2) { store(listOf(Note(Kind.USER, "family", "his dad died in 2019"))) }
        // Naming the beside-key itself is no way to write over a note she cannot see either.
        store(listOf(Note(Kind.USER, "family-unseen", "his sister mika gets married in june")))
        store(listOf(Note(Kind.USER, "family-unseen-2", "his dad was a beekeeper too")))
        assertEquals(
            listOf(
                Note(Kind.USER, "family", "his mom lives in osaka"),
                Note(Kind.USER, "family-unseen", "he has a sister, mika"),
                Note(Kind.USER, "family-unseen-2", "his dad died in 2019"),
                Note(Kind.USER, "family-unseen-3", "his sister mika gets married in june"),
                Note(Kind.USER, "family-unseen-4", "his dad was a beekeeper too")
            ),
            notebook.values.toList()
        )
        // Every one of those keys is one the notebook reads back.
        for (note in notebook.values) assertEquals(note, PersonaNotes.parseLine(note.toLine()))
    }

    @Test
    fun `two lines of one pass under the key of a note she was not shown are both kept`() {
        val stored = PersonaNotes.besideUnseen(
            listOf(Note(Kind.USER, "work", "he quit the bakery"), Note(Kind.USER, "work-unseen", "he starts at the cannery in march")),
            existing = listOf(Note(Kind.USER, "work", "he does night shifts at the bakery"), Note(Kind.USER, "work-unseen", "he hates the night shifts")),
            leftOut = aboutHim
        )
        assertEquals(listOf("work-unseen-2", "work-unseen-3"), stored.map { it.key })
        // A long key keeps room for the number.
        val long = "a".repeat(40)
        val beside = PersonaNotes.besideUnseen(
            listOf(Note(Kind.USER, long, "he keeps two hives")),
            existing = listOf(Note(Kind.USER, long, "he keeps bees"), Note(Kind.USER, "a".repeat(33) + "-unseen", "he sold one")),
            leftOut = aboutHim
        ).single()
        assertEquals("a".repeat(31) + "-unseen-2", beside.key)
        assertEquals(beside, PersonaNotes.parseLine(beside.toLine()))
    }

    // ── A notebook that is longer than the page ──────────────────────────────────────

    /** Sixty notes of 100 characters each, the oldest about him: three times what a page of 2,000 holds. */
    private val long = (1..60).map { number ->
        when {
            number > 50 -> Note(Kind.USER, "him-$number", "he said thing number $number ".padEnd(97, 'x'))
            number > 45 -> Note(Kind.THREAD, "done-$number", ("street story: tab $number ".padEnd(88, 'x') + " | closed"))
            else -> Note(Kind.OPINION, "view-$number", "view number $number ".padEnd(97, 'x'))
        }
    }

    private fun shownOf(block: String): List<Int> =
        (1..60).filter { block.contains("thing number $it ") || block.contains("view number $it ") || block.contains("tab $it ") }

    @Test
    fun `picked by age alone the oldest notes never come back, with a recall every note has its turn`() {
        // By age: the newest twenty, at any time.
        assertEquals((1..20).toList(), shownOf(PersonaNotes.render(long, maxChars = 2000)))

        // With a recall a quarter of the page is kept free: fifteen by age, five in turn.
        val seen = HashSet<Int>()
        val turns = 0L..9L
        for (turn in turns) {
            val block = PersonaNotes.render(long, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), turn))
            val shown = shownOf(block)
            assertEquals((1..15).toList(), shown.take(15))
            assertEquals(20, shown.size)
            seen += shown
            assertTrue(block, block.endsWith(
                "(40 more notes of yours are not on this page: it has no room for all of them. A note that fits what is " +
                    "being said is put on it first. The others take turns on it, except threads that are over.)"
            ))
        }
        // The first thing he told her is on the very first turn, and after eight turns
        // every note that stays in the notebook has been on the page.
        assertTrue(PersonaNotes.render(long, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), 0)).contains("thing number 60 "))
        assertEquals((1..45).toSet() + (51..60).toSet(), seen)
        // Threads that are over wait for the talk to touch them: they are what may be taken out.
        assertTrue((46..50).none { it in seen })
        // The turns come round again, and a turn before the first is one too.
        assertEquals(
            PersonaNotes.render(long, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), 0)),
            PersonaNotes.render(long, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), 8))
        )
        assertEquals(20, shownOf(PersonaNotes.render(long, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), -3))).size)
    }

    @Test
    fun `a note the talk touches is put on the page whatever its age`() {
        val notes = long + Note(Kind.USER, "work", "he does night shifts at the bakery")
        val atBakery = PersonaNotes.Recall.of(listOf("the bakery wants me on saturdays now"), nowMillis = 3 * PersonaNotes.TURN_MILLIS)
        assertEquals(3L, atBakery.turn)

        val block = PersonaNotes.render(notes, maxChars = 2000, recall = atBakery)
        assertTrue(block, block.contains("- he does night shifts at the bakery"))
        // A thread that is over comes back the same way, and its key counts as its words do.
        val tab = PersonaNotes.render(notes, maxChars = 2000, recall = PersonaNotes.Recall.of(listOf("what became of done 48"), 0))
        assertTrue(tab, tab.contains("tab 48 "))
        // What is being said does not change whose turn it is: the same notes come round with it or without.
        val turnOnly = shownOf(PersonaNotes.render(notes, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), 3)))
        assertTrue(shownOf(block).all { it in turnOnly })
        assertEquals(listOf(37, 38, 39, 40, 41), turnOnly.drop(15))
        // Talk that touches nothing brings nothing but the notes whose turn it is.
        val other = PersonaNotes.render(notes, maxChars = 2000, recall = PersonaNotes.Recall.of(listOf("melon soda again"), 3 * PersonaNotes.TURN_MILLIS))
        assertFalse(other.contains("bakery"))

        // The notebook pass picks its page the same way once who she is now has had its
        // place (forty of her views here), so a note the talk touches can be replaced, not
        // written beside.
        val reviewRoom = PersonaNotes.PRESENT_SELF_CHARS + 1000
        val page = PersonaNotes.review(notes, maxChars = reviewRoom, recall = atBakery)
        assertTrue("yume.user.work" in page.shownKeys)
        // It is the talk that put it there, not its turn.
        assertFalse("yume.user.work" in PersonaNotes.review(notes, maxChars = reviewRoom, recall = PersonaNotes.Recall(emptySet(), 3)).shownKeys)
        assertEquals(
            listOf(Note(Kind.USER, "work", "he does saturdays at the bakery too")),
            PersonaNotes.besideUnseen(listOf(Note(Kind.USER, "work", "he does saturdays at the bakery too")), notes, shownKeys = page.shownKeys)
        )
    }

    @Test
    fun `a notebook that fits the page is shown whole, with or without a recall`() {
        val notes = long.take(12)
        assertEquals(PersonaNotes.render(notes, maxChars = 2000), PersonaNotes.render(notes, maxChars = 2000, recall = PersonaNotes.Recall(setOf("bakery"), 5)))
        assertFalse(PersonaNotes.render(notes, maxChars = 2000, recall = PersonaNotes.Recall(emptySet(), 5)).contains("not on this page"))

        // Only the newest five threads that are over are shown in her chat prompt. The
        // line says that this, and not the room, is why the others are missing.
        val closed = (1..6).map { Note(Kind.THREAD, "tab-$it", "street story: tab $it is paid off | closed") } +
            Note(Kind.THREAD, "karaoke", "street story: the karaoke deposit came back | closed")
        val block = PersonaNotes.render(closed, recall = PersonaNotes.Recall(emptySet(), 0))
        assertTrue(block, block.endsWith(
            "(2 more notes of yours are not on this page: threads that are over, older than the ones shown. " +
                "One is put back on it when what is being said fits it.)"
        ))
        val touched = PersonaNotes.render(closed, recall = PersonaNotes.Recall.of(listOf("did that karaoke place ever give the deposit back"), 0))
        assertTrue(touched, touched.contains("- street story: the karaoke deposit came back | closed"))
        assertTrue(touched, touched.contains("(1 more note of yours is not on this page: threads that are over"))
    }

    // ── How old a note is ────────────────────────────────────────────────────────────

    @Test
    fun `an open thread and a thing she saw say how old they are, and the age is not read back as part of the note`() {
        val day = 24 * 60 * 60_000L
        val notes = listOf(
            Note(Kind.THREAD, "mom-surgery", "his mom has surgery on november 18 | open"),
            Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread"),
            Note(Kind.THREAD, "tab", "street story: the tab is paid | closed"),
            Note(Kind.USER, "bees", "he keeps bees")
        )
        val times = PersonaNotes.Times(
            writtenAt = notes.associate { it.storageKey to 1_000L } + ("yume.opinion.inbox" to 1_000L + 20 * day),
            nowMillis = 1_000L + 21 * day
        )

        val block = PersonaNotes.render(notes, times = times)
        assertTrue(block, block.contains("- his mom has surgery on november 18 | open (written 21 days ago)"))
        assertTrue(block, block.contains("- saw: his inbox has 4,000 unread (written yesterday)"))
        // A fact about him and a thread that is over are not dated.
        assertTrue(block, block.contains("- he keeps bees\n"))
        assertTrue(block, block.contains("- street story: the tab is paid | closed"))
        assertFalse(block.contains("closed (written"))
        // Without times, or for a note whose time is not known, nothing is added.
        assertFalse(PersonaNotes.render(notes).contains("(written"))
        assertFalse(PersonaNotes.render(notes, times = PersonaNotes.Times(emptyMap(), 5 * day)).contains("(written"))

        // Her notebook pass sees the same ages. A line that comes back with one is the note without it.
        val review = PersonaNotes.review(notes, times = times).text
        assertTrue(review, review.contains("thread | mom-surgery | his mom has surgery on november 18 | open (written 21 days ago)"))
        val back = PersonaNotes.parseLine("thread | mom-surgery | his mom had surgery on november 18 and it went fine | closed (written 21 days ago)")!!
        assertEquals("his mom had surgery on november 18 and it went fine | closed", back.text)
        assertTrue(back.isClosedThread)
    }

    @Test
    fun `only the age the notebook itself wrote is taken off a line, also when she put the new status behind it`() {
        fun text(line: String) = PersonaNotes.parseLine(line)!!.text
        // Every form the age takes on a page comes off again.
        val minute = 60_000L
        for (elapsed in listOf(0L, 59_000L, minute, 59 * minute, 60 * minute, 23 * 60 * minute, 24 * 60 * minute, 47 * 60 * minute, 48 * 60 * minute, 400 * 24 * 60 * minute)) {
            val age = PersonaPrompts.age(elapsed)
            assertEquals(age, "saw: his inbox has 4,000 unread", text("opinion | inbox | saw: his inbox has 4,000 unread (written $age)"))
            assertEquals(age, "the rig waits for payday | stalled", text("thread | rig | the rig waits for payday | stalled (written $age)"))
        }
        // She closes a thread by ending it with its status, as she is told to. The age the page showed is then
        // in the middle: it goes, and with it the status it stood behind.
        assertEquals(
            "his mom has surgery on november 18 | closed",
            text("thread | mom-surgery | his mom has surgery on november 18 | open (written 3 days ago) | closed")
        )
        assertTrue(PersonaNotes.parseLine("thread | mom-surgery | his mom has surgery on november 18 | open (written 3 days ago) | closed")!!.isClosedThread)
        assertEquals("the rig waits for payday | Open", text("thread | rig | the rig waits for payday (written yesterday) | Open"))
        assertEquals("saw: his inbox has 4,000 unread | closed", text("thread | inbox | saw: his inbox has 4,000 unread (written 2 h ago) | closed"))
        // Words of her own in brackets are hers, at the end of a note and anywhere else in it.
        assertEquals("i keep every dumb thing he says (written on my arm)", text("me | list | i keep every dumb thing he says (written on my arm)"))
        assertEquals("the song (written by momo) is mine now | open", text("thread | song | the song (written by momo) is mine now | open"))
        assertEquals("the note (written 3 days ago) he left on the fridge", text("user | fridge | the note (written 3 days ago) he left on the fridge"))
        assertEquals("the lyrics (written in 3 days) | closed", text("thread | lyrics | the lyrics (written in 3 days) | closed"))
        // He hands her lines through the same reading.
        assertEquals(
            listOf("i keep every dumb thing he says (written on my arm)"),
            PersonaNotes.read("me | list | i keep every dumb thing he says (written on my arm)").notes.map { it.text }
        )
    }

    // ── Where a note came from ───────────────────────────────────────────────────────

    private val day = 24 * 60 * 60_000L
    private val build = Note(Kind.THREAD, "3d-build", "he is building my 3d model: hair and face are going on now | open")
    private val builder = Note(Kind.USER, "builder", "he has been around about two months, building me")
    private val oldBuilder = Note(Kind.USER, "builder", "he has been around about two months, building her")
    private val surgery = Note(Kind.THREAD, "mom-surgery", "his mom has surgery on november 18 | open")
    private val bees = Note(Kind.USER, "bees", "he keeps bees")
    private val inbox = Note(Kind.OPINION, "inbox", "saw: his inbox has 4,000 unread")
    private val whereFrom = PersonaNotes.Origins.of(
        seed = listOf(build, builder),
        earlier = listOf(oldBuilder),
        how = mapOf(bees.storageKey to PersonaNotes.How.TOLD, inbox.storageKey to PersonaNotes.How.INFERRED, build.storageKey to PersonaNotes.How.READ)
    )
    private val sinceThen = PersonaNotes.Times(
        writtenAt = listOf(build, builder, surgery, bees).associate { it.storageKey to 1_000L } + (inbox.storageKey to 1_000L + 20 * day),
        nowMillis = 1_000L + 21 * day
    )

    @Test
    fun `a starting note in the words of her files says so instead of its age, and a note she marked says how she knows it`() {
        val block = PersonaNotes.render(listOf(build, builder, surgery, bees, inbox), times = sinceThen, origins = whereFrom)

        assertTrue(block, block.contains("- he is building my 3d model: hair and face are going on now | open (from your files, read)\n"))
        // Whatever its kind: a fact about him that her files gave her says so too.
        assertTrue(block, block.contains("- he has been around about two months, building me (from your files)\n"))
        assertTrue(block, block.contains("- his mom has surgery on november 18 | open (written 21 days ago)"))
        assertTrue(block, block.contains("- he keeps bees (told)\n"))
        assertTrue(block, block.contains("- saw: his inbox has 4,000 unread (written yesterday, inferred)"))
        assertFalse(block, block.contains("open (written 21 days ago, from"))

        // An earlier wording came from her files as well; a note she rewrote is hers and dates.
        val earlierWords = PersonaNotes.render(listOf(oldBuilder), origins = whereFrom)
        assertTrue(earlierWords, earlierWords.contains("- he has been around about two months, building her (from your files)"))
        val rewritten = build.copy(text = "he is building my 3d model and the hair finally reads as hair | open")
        val hers = PersonaNotes.render(listOf(rewritten), times = sinceThen, origins = PersonaNotes.Origins.of(listOf(build), emptyList()))
        assertTrue(hers, hers.endsWith("| open (written 21 days ago)"))
        assertFalse(hers, hers.contains(PersonaNotes.FROM_FILES))

        // Without where they came from, a page is as it was.
        assertFalse(PersonaNotes.render(listOf(build, bees), times = sinceThen).contains("(from"))
        assertFalse(PersonaNotes.render(listOf(build, bees), times = sinceThen).contains("(told)"))
    }

    @Test
    fun `a moment of hers shows the same beside each kind and key`() {
        val keyed = PersonaNotes.renderKeyed(listOf(build, bees, inbox), times = sinceThen, origins = whereFrom).text
        assertTrue(keyed, keyed.contains("- thread | 3d-build | he is building my 3d model: hair and face are going on now | open (from your files, read)"))
        assertTrue(keyed, keyed.contains("- user | bees | he keeps bees (told)"))
        assertTrue(keyed, keyed.contains("- opinion | inbox | saw: his inbox has 4,000 unread (written yesterday, inferred)"))
    }

    @Test
    fun `her notebook pass and her sleep see a starting note as one, with her marks left to their own list`() {
        val notes = listOf(build, builder, surgery, bees)
        val pass = PersonaNotes.review(notes, times = sinceThen, origins = whereFrom).text
        assertTrue(pass, pass.contains("thread | 3d-build | he is building my 3d model: hair and face are going on now | open (from your files)\n"))
        assertTrue(pass, pass.contains("thread | mom-surgery | his mom has surgery on november 18 | open (written 21 days ago)"))
        assertTrue(pass, pass.contains("user | bees | he keeps bees\n") || pass.endsWith("user | bees | he keeps bees"))
        // Her sleep page keeps every age, and a starting note says where it came from as well.
        val sleep = PersonaNotes.review(notes, times = sinceThen, allDated = true, origins = whereFrom).text
        assertTrue(sleep, sleep.contains("thread | 3d-build | he is building my 3d model: hair and face are going on now | open (written 21 days ago, from your files)"))
        assertTrue(sleep, sleep.contains("user | builder | he has been around about two months, building me (written 21 days ago, from your files)"))
        assertTrue(sleep, sleep.contains("user | bees | he keeps bees (written 21 days ago)"))
        assertFalse(sleep, sleep.contains("(told)"))
    }

    @Test
    fun `what a page put behind a note is taken off a line that comes back with it, and words of hers in brackets stay`() {
        fun text(line: String) = PersonaNotes.parseLine(line)!!.text
        assertEquals(build.text, text("thread | 3d-build | ${build.text} (from your files, read)"))
        assertEquals(builder.text, text("user | builder | ${builder.text} (from your files)"))
        assertEquals("he keeps bees", text("user | bees | he keeps bees (told)"))
        assertEquals("saw: his inbox has 4,000 unread", text("opinion | inbox | saw: his inbox has 4,000 unread (written yesterday, inferred)"))
        for (mark in PersonaNotes.How.entries) {
            assertEquals(mark.label, "he keeps bees", text("user | bees | he keeps bees (${mark.label})"))
        }
        // She closes a starting thread the way she closes any: the bracket goes with the status it stood behind.
        assertEquals(
            "he is building my 3d model: hair and face are on | closed",
            text("thread | 3d-build | he is building my 3d model: hair and face are on | open (written 3 days ago, from your files) | closed")
        )
        assertEquals("he is building my 3d model | closed", text("thread | 3d-build | he is building my 3d model | open (from your files, read) | closed"))
        // Brackets of hers stay: other words, or the notebook's words where they do not end the note.
        assertEquals("i read it twice (read it twice)", text("me | twice | i read it twice (read it twice)"))
        assertEquals("he means it (from your files, babe)", text("user | means | he means it (from your files, babe)"))
        assertEquals("the line (told) he keeps using", text("user | line | the line (told) he keeps using"))
    }

    @Test
    fun `a mark she puts behind a note in a bracket is kept as her mark, not lost with the bracket`() {
        assertEquals(PersonaNotes.How.UNSURE, PersonaNotes.markOf("user | job | he might quit (unsure)"))
        assertEquals(PersonaNotes.How.READ, PersonaNotes.markOf("thread | 3d-build | ${build.text} (from your files, read)"))
        assertEquals(PersonaNotes.How.INFERRED, PersonaNotes.markOf("opinion | inbox | saw: his inbox is full (written yesterday, inferred)"))
        assertEquals(PersonaNotes.How.LIVED, PersonaNotes.markOf("thread | 3d-build | he is building my 3d model | open (lived) | closed"))
        // An age or the files alone is no mark, and neither is a bracket of her own words.
        assertNull(PersonaNotes.markOf("user | builder | ${builder.text} (from your files)"))
        assertNull(PersonaNotes.markOf("user | bees | he keeps bees (written 3 days ago)"))
        assertNull(PersonaNotes.markOf("me | twice | i read it twice (read it twice)"))
        assertNull(PersonaNotes.markOf("user | line | the line (told) he keeps using"))

        // A block reads the mark of the line that stands as the note under each key.
        val reading = PersonaNotes.read(
            "user | job | he might quit (unsure)\nuser | bees | he keeps bees (told)\nuser | bees | he keeps two hives\nme | soda | melon soda (lived)"
        )
        assertEquals(listOf("he might quit", "he keeps two hives", "melon soda"), reading.notes.map { it.text })
        assertEquals(
            mapOf(Note(Kind.USER, "job", "x").storageKey to PersonaNotes.How.UNSURE, Note(Kind.ME, "soda", "x").storageKey to PersonaNotes.How.LIVED),
            reading.marks
        )
        // A line the length limit broke off takes its mark with it.
        val content = "user | job | he might quit (unsure)\nme | soda | melon soda (lived)"
        val broken = PersonaNotes.withoutBrokenLine(PersonaNotes.read(content), content)
        assertEquals(setOf(PersonaNotes.Note(PersonaNotes.Kind.USER, "job", "he might quit").storageKey), broken.marks.keys)

        // A note written beside one she could not see keeps its mark under the key it is stored under.
        val job = PersonaNotes.Note(PersonaNotes.Kind.USER, "job", "he might quit")
        val beside = job.copy(key = "job-unseen")
        assertEquals(
            mapOf(beside.storageKey to PersonaNotes.How.UNSURE),
            PersonaNotes.marksFor(listOf(beside), listOf(job), mapOf(job.storageKey to PersonaNotes.How.UNSURE))
        )
        assertTrue(PersonaNotes.marksFor(listOf(job), listOf(job), emptyMap()).isEmpty())
    }
}
