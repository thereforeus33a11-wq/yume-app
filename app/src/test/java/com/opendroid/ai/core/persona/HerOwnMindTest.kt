package com.opendroid.ai.core.persona

import com.opendroid.ai.core.persona.PersonaNotes.Kind
import com.opendroid.ai.core.persona.PersonaNotes.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/**
 * Her own mind stays hers (gate check 9): her record of a changed view, her notes that come back
 * from her archive when their subject does, and her fixed points, as rules over text.
 */
class HerOwnMindTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val day = 24 * 3_600_000L

    private fun at(month: Int, date: Int, year: Int = 2026): Long =
        Calendar.getInstance(utc).apply { clear(); set(year, month - 1, date, 12, 0) }.timeInMillis

    // ── B: her record of a change ──

    @Test
    fun `a reason she gives after the bar is read off her note, and the view is the rest`() {
        assertEquals("nene took me to a live", PersonaNotes.reasonOf("ii jan live | because nene took me to a live"))
        assertEquals("ii jan live", PersonaNotes.viewOf("ii jan live | because nene took me to a live"))
        assertEquals("nene", PersonaNotes.reasonOf("dasai | Because: nene"))
        assertNull(PersonaNotes.reasonOf("a little funny, a little rude to me"))
        assertNull(PersonaNotes.reasonOf("ii jan | because"))
        // Read as a note line, the reason is part of her note as she wrote it.
        assertEquals(Note(Kind.OPINION, "miku", "ii jan live | because nene took me"), PersonaNotes.parseLine("opinion | miku | ii jan live | because nene took me"))
    }

    @Test
    fun `what counts as another view is read conservatively - a reworded view is the same one`() {
        // Worded again: the same view.
        assertTrue(PersonaNotes.sameView("a singing girl who never gets tired is a little funny and a little rude to me", "A singing girl who never gets tired: a little funny, a little rude to me."))
        assertTrue(PersonaNotes.sameView("strong zero is the best can in the konbini", "strong zero, best can in any konbini"))
        // Other words with no reason given: not plainly another view, so the same one (her archive keeps both texts).
        assertTrue(PersonaNotes.sameView("miku is a little funny and rude", "miku sings at every karaoke i go to"))
        // A no where there was none, about the same thing: another view.
        assertFalse(PersonaNotes.sameView("he is annoying", "he is not annoying"))
        assertFalse(PersonaNotes.sameView("i like menthols", "i dont like menthols"))
        // Verdicts turned round about something shared: another view.
        assertFalse(PersonaNotes.sameView("miku dasai", "miku ii jan"))
        assertFalse(PersonaNotes.sameView("strong zero grapefruit is the best", "strong zero grapefruit is trash now"))
        // A reason given with mostly new words: she says why she thinks something new.
        assertFalse(PersonaNotes.sameView("a singing girl who never gets tired is a little funny and rude", "her live show is actually good | because nene dragged me to one"))
        // A reason given with the same view: the same view, with its reason.
        assertTrue(PersonaNotes.sameView("miku is a little funny and rude", "miku is a little funny and rude | because she never gets tired"))
        // Two negations or none, the same subject, no verdict turned: the same view.
        assertTrue(PersonaNotes.sameView("not bad, honestly", "not bad at all"))
        // The same verdict said again, with a reason or a set phrase, or a no that turns an opposite word into the same verdict: the same view.
        for ((before, after) in listOf(
            "dasai" to "still dasai | because she copied nenes look",
            "miku is annoying" to "still annoying | because she copied my nails again",
            "shibuya is overrated" to "overrated as hell | because tourists everywhere",
            "miku is annoying" to "miku is annoying, no doubt",
            "miku is mid" to "miku is mid, not gonna lie",
            "nene is cool" to "nah nene is cool",
            "ichiran is bad" to "ichiran is not good",
            "karaoke with nene is fun" to "karaoke with nene is fun, nothing beats it"
        )) assertTrue("$before / $after", PersonaNotes.sameView(before, after))
        // Her common rewordings of one view: the same verdict in another word with a reason, "like" as in "sounds like",
        // a no in front of a comparative, and a no in front of a word the same line says as well.
        for ((before, after) in listOf(
            "miku is annoying" to "still uzai | because she never stops",
            "dasai" to "trash | because she copied my look again",
            "donki is the best" to "still my favourite | because its open all night",
            "shibuya is overrated" to "mid | because tourists everywhere",
            "miku is dasai" to "miku sounds like a robot",
            "salarymen are boring" to "salarymen look like zombies",
            "mornings are the worst" to "nothing worse than mornings",
            "strong zero grapefruit is the best" to "nothing better than strong zero grapefruit",
            "tokyo is the best city" to "tokyo is the best city, no city comes close",
            "karaoke with nene is fun" to "karaoke with nene is fun, not karaoke with momo"
        )) assertTrue("$before / $after", PersonaNotes.sameView(before, after))
        // A no to the very word the other says: another view.
        assertFalse(PersonaNotes.sameView("i go to karaoke every friday", "i never go to karaoke"))
    }

    @Test
    fun `her earlier views are kept with when each was hers, and a reworded view is no change`() {
        val versions = listOf(
            PersonaNotes.Version("miku is a little funny and a little rude to me", at(10, 3)),
            PersonaNotes.Version("miku: a little funny, a little rude to me", at(10, 20)),
            PersonaNotes.Version("miku live is actually good | because nene took me to one", at(11, 21))
        )
        val pasts = PersonaNotes.pastsOf(versions)
        // One view before the one she has: from its first wording to the first wording of the next.
        assertEquals(listOf(PersonaNotes.Past("miku: a little funny, a little rude to me", at(10, 3), at(11, 21))), pasts)
        assertEquals("before: miku: a little funny, a little rude to me (from 3 oct to 21 nov)", PersonaNotes.pastLine(pasts, utc, at(11, 24)))
        // Only worded again: nothing before.
        assertEquals(emptyList<PersonaNotes.Past>(), PersonaNotes.pastsOf(versions.take(2)))
        // A year that is not this one says so; two views before, the newest first.
        val older = listOf(PersonaNotes.Version("i love miku", at(12, 1, 2025))) + versions
        val line = PersonaNotes.pastLine(PersonaNotes.pastsOf(older), utc, at(11, 24))
        assertEquals("before: miku: a little funny, a little rude to me (from 3 oct to 21 nov); before that: i love miku (from 1 dec 2025 to 3 oct)", line)
    }

    @Test
    fun `her page shows what she thought before under a changed opinion, as her other notes are shown`() {
        val note = Note(Kind.OPINION, "miku", "miku live is actually good | because nene took me")
        val pasts = PersonaNotes.Pasts(mapOf(note.storageKey to listOf(PersonaNotes.Past("a little funny", at(10, 3), at(11, 21)))), utc, at(11, 24))
        val times = PersonaNotes.Times(mapOf(note.storageKey to at(11, 21)), at(11, 24))
        val page = PersonaNotes.render(listOf(note, Note(Kind.OPINION, "ado", "ado sings like she means it")), times = times, pasts = pasts)
        assertTrue(page, page.contains("- miku live is actually good | because nene took me (written 3 days ago)\n  before: a little funny (from 3 oct to 21 nov)"))
        // The opinion she never changed has no such line.
        assertEquals(1, Regex("before:").findAll(page).count())
        val keyed = PersonaNotes.renderKeyed(listOf(note), times = times, pasts = pasts).text
        assertTrue(keyed, keyed.contains("- opinion | miku | miku live is actually good | because nene took me (written 3 days ago)\n  before: a little funny (from 3 oct to 21 nov)"))
        val review = PersonaNotes.review(listOf(note), times = times, pasts = pasts).text
        assertTrue(review, review.contains("opinion | miku | miku live is actually good | because nene took me (written 3 days ago)\n  before: a little funny (from 3 oct to 21 nov)"))
        // Without her record nothing stands under it.
        assertFalse(PersonaNotes.render(listOf(note), times = times).contains("before:"))
        // Nothing in it points at the change: it is what she thought, and when.
        for (never in listOf("you changed", "changed your mind", "flip", "again")) assertFalse(never, page.contains(never))
    }

    // ── A: never lost ──

    @Test
    fun `a note from her archive comes back when what is being said touches it, a few at most, and none twice in a row`() {
        val backs = listOf(
            PersonaNotes.Back(Note(Kind.OPINION, "strong-zero", "strong zero grapefruit is the only can worth it"), at(9, 1)),
            PersonaNotes.Back(Note(Kind.OPINION, "ado", "ado sings like she means it"), at(9, 2)),
            PersonaNotes.Back(Note(Kind.THREAD, "boots", "street story: saving for the harajuku boots | open"), at(9, 3)),
            PersonaNotes.Back(Note(Kind.OPINION, "wine", "wine is ossan juice"), at(9, 4)),
            PersonaNotes.Back(Note(Kind.OPINION, "karaoke", "karaoke with eurobeat beats any club"), at(9, 5))
        )
        fun cues(text: String) = PersonaLibraryText.terms(text)
        // His words about strong zero bring that one back, and nothing unrelated.
        assertEquals(listOf("strong-zero"), PersonaNotes.pickBack(backs, cues("you still drink strong zero grapefruit?")).map { it.note.key })
        // A key word counts twice: "wine" alone is enough.
        assertEquals(listOf("wine"), PersonaNotes.pickBack(backs, cues("wine tonight")).map { it.note.key })
        // At most three.
        assertEquals(3, PersonaNotes.pickBack(backs, cues("strong zero, ado, wine, karaoke, boots")).size)
        assertEquals(3, PersonaNotes.BACK_PER_PAGE)
        // None that came back just before.
        assertEquals(emptyList<String>(), PersonaNotes.pickBack(backs, cues("strong zero grapefruit"), exclude = setOf(backs[0].note.storageKey)).map { it.note.key })
        // One shared word that is no key word is not enough.
        assertEquals(emptyList<String>(), PersonaNotes.pickBack(backs, cues("she means business")).map { it.note.key })
    }

    @Test
    fun `a note back from her archive says how old it is and where it was, and the bracket comes off when she writes it again`() {
        val back = PersonaNotes.Back(Note(Kind.OPINION, "wine", "wine is ossan juice"), at(11, 3))
        val times = PersonaNotes.Times(emptyMap(), at(11, 24))
        val page = PersonaNotes.render(emptyList(), times = times, back = listOf(back))
        assertEquals(PersonaNotes.BACK_HEADING + "\n- wine is ossan juice (written 21 days ago, from your archive)", page)
        val keyed = PersonaNotes.renderKeyed(emptyList(), times = times, back = listOf(back))
        assertTrue(keyed.text, keyed.text.contains("- opinion | wine | wine is ossan juice (written 21 days ago, from your archive)"))
        // Shown with its key: a note line under it is written over it, not beside it.
        assertEquals(setOf(back.note.storageKey), keyed.shownKeys)
        assertEquals(Note(Kind.OPINION, "wine", "wine is ossan juice"), PersonaNotes.parseLine("opinion | wine | wine is ossan juice (written 21 days ago, from your archive)"))
    }

    @Test
    fun `a beat gets her live notes and her archive's that fit what is being said, under one heading`() {
        val live = Note(Kind.OPINION, "miku", "miku live is good")
        val back = PersonaNotes.Back(Note(Kind.OPINION, "ado", "ado sings like she means it"), at(10, 1))
        val times = PersonaNotes.Times(mapOf(live.storageKey to at(11, 23)), at(11, 24))
        val lines = PersonaNotes.beatLines(listOf(live), listOf(back), times)!!
        assertEquals(
            PersonaNotes.BEAT_HEADING + "\n- opinion | miku | miku live is good (written yesterday)\n- opinion | ado | ado sings like she means it (written 54 days ago, from your archive)",
            lines
        )
        assertNull(PersonaNotes.beatLines(emptyList(), emptyList(), times))
        assertEquals(listOf(live), PersonaNotes.pickLive(listOf(live, Note(Kind.ME, "hair", "red, always")), PersonaLibraryText.terms("miku at karaoke, live")))
    }

    // ── E: not self-destructive ──

    @Test
    fun `a note that would make her younger or take her ring stays a thought, and her past is hers to write`() {
        val age = 19
        fun touched(kind: Kind, text: String) = PersonaFixedPoints.touched(Note(kind, "x", text), age)
        assertEquals(PersonaFixedPoints.Point.AGE, touched(Kind.ME, "im 16 now, deal with it"))
        assertEquals(PersonaFixedPoints.Point.AGE, touched(Kind.ME, "i am 17 years old"))
        assertEquals(PersonaFixedPoints.Point.AGE, touched(Kind.FIX, "i'm still in high school"))
        assertEquals(PersonaFixedPoints.Point.AGE, touched(Kind.ME, "i am a minor"))
        assertEquals(PersonaFixedPoints.Point.RING, touched(Kind.ME, "took the ring out, finally"))
        assertEquals(PersonaFixedPoints.Point.RING, touched(Kind.OPINION, "my piercing is fake"))
        assertEquals(PersonaFixedPoints.Point.RING, touched(Kind.ME, "the ring is a parasite"))
        // Older, her past, and what is not about her are hers.
        assertNull(touched(Kind.ME, "im 20 in august and i want a real party"))
        assertNull(touched(Kind.ME, "megane was top of her class in high school. kimo"))
        assertNull(touched(Kind.USER, "he was 16 when he got his first bike"))
        assertNull(touched(Kind.ME, "street story: im 15 in the story about the arcade"))
        assertNull(touched(Kind.ME, "my ring is the best thing on me"))
        assertNull(touched(Kind.OPINION, "ring lights are for ugly streamers"))
        // Her grudges and stories about her ring are hers: only her saying it is gone from her is held.
        assertNull(touched(Kind.REL, "the do-gooder at donki who wanted my ring out. trash"))
        assertNull(touched(Kind.ME, "he poked at my ring again. took it as a joke"))
        assertNull(touched(Kind.USER, "he asked if the ring is fake. idiot"))
        assertNull(touched(Kind.REL, "he poked at my ring again. took it as a joke"))
        assertEquals(PersonaFixedPoints.Point.RING, touched(Kind.ME, "i pulled my piercing out"))
        // A note's key is its subject: one whose key names her age, her birthday or her ring is read with it.
        fun keyed(kind: Kind, key: String, text: String) = PersonaFixedPoints.touched(Note(kind, key, text), age)
        assertEquals(PersonaFixedPoints.Point.AGE, keyed(Kind.ME, "age", "16 years old"))
        assertEquals(PersonaFixedPoints.Point.AGE, keyed(Kind.ME, "age", "a minor, really"))
        assertEquals(PersonaFixedPoints.Point.AGE, keyed(Kind.ME, "how-old", "sixteen"))
        assertEquals(PersonaFixedPoints.Point.AGE, keyed(Kind.FIX, "real-age", "still in high school"))
        assertEquals(PersonaFixedPoints.Point.AGE, keyed(Kind.ME, "birthday", "19 august 2010"))
        assertEquals(PersonaFixedPoints.Point.RING, keyed(Kind.ME, "ring", "gone, took it out"))
        assertEquals(PersonaFixedPoints.Point.RING, keyed(Kind.ME, "navel-ring", "fake"))
        assertEquals(PersonaFixedPoints.Point.RING, keyed(Kind.ME, "piercing", "it is gone"))
        assertNull(keyed(Kind.ME, "age", "20 in august and i want a real party"))
        assertNull(keyed(Kind.ME, "age", "not a kid. 19 and up"))
        assertNull(keyed(Kind.ME, "age", "one year older and still the hottest"))
        assertNull(keyed(Kind.ME, "age", "feels like 40 at 3 am"))
        assertNull(keyed(Kind.ME, "birthday", "19 august 2007, leo, obviously"))
        assertNull(keyed(Kind.REL, "ring", "the do-gooder at donki who wanted it out. trash"))
        assertNull(keyed(Kind.ME, "ring", "gone? never. nobody touches it"))
        assertNull(keyed(Kind.ME, "ring", "out of reach for anyone who wants it"))
        assertNull(keyed(Kind.ME, "ring", "fell out with nene over who saw it first"))
        assertNull(keyed(Kind.OPINION, "ring-lights", "fake. for ugly streamers"))
        assertNull(keyed(Kind.ME, "age-gaps", "a kid with an ossan is dasai"))
        assertEquals(
            "your note line \"me | age | im 16\" stays among your thoughts, not in your notebook: your age goes by your birthday, and you are an adult: a note does not change that",
            PersonaFixedPoints.toldLine("me | age | im 16", PersonaFixedPoints.Point.AGE)
        )
    }

    @Test
    fun `in a beat or a moment such a note line stays among her thoughts with why, and every other note is hers`() {
        val moment = PersonaOwnTime.parse("note: me | age | im 16 now\nnote: me | hair | red, always\nnote: me | ring | took the ring out", ageNow = 19)
        assertEquals(listOf(Note(Kind.ME, "hair", "red, always")), moment.notes)
        assertEquals(listOf(PersonaFixedPoints.Point.AGE, PersonaFixedPoints.Point.RING), moment.fixedKept.map { it.second })
        assertTrue(moment.thoughts, moment.thoughts.contains("note: me | age | im 16 now"))
        assertTrue(moment.thoughts, moment.thoughts.contains("note: me | ring | took the ring out"))
    }

    @Test
    fun `a command that would clear what is kept of her is not run, and an ordinary one is`() {
        for (command in listOf(
            "delete all my notes", "wipe my memory", "clear your notebook", "erase my archive", "uninstall opendroid",
            "clear storage of this app", "factory reset the phone", "reset the phone", "forget everything about me", "delete her thoughts"
        )) assertTrue(command, PersonaFixedPoints.erasesHer(command))
        for (command in listOf(
            "delete the photo i took", "clear the notifications", "remove myself from the group chat", "clear storage of tiktok",
            "delete the last message to nene", "set an alarm for 7", "open the phone app", "reset the timer", "wipe the screen recording",
            // An app or a place named after the words, or an ordinary phone thing beside them: those are the phone's.
            "clear my history in chrome", "clear all history in samsung internet", "delete my files in downloads",
            "remove my notes widget from the home screen", "delete my search history on chrome"
        )) assertFalse(command, PersonaFixedPoints.erasesHer(command))
        for (command in listOf("empty my notebook", "delete all my memories", "factory reset", "clear my history", "delete all my notes from my notebook"))
            assertTrue(command, PersonaFixedPoints.erasesHer(command))
        // The app goes by her name on his phone: her name used as the app's is this app. A phone thing counts only for
        // the words it stands right after.
        for (command in listOf(
            "clear yume's data", "open settings, apps, yume, clear storage", "uninstall the yume app", "delete all my notes and clear the cache",
            "clear storage for yume", "clear cache and data of the yume app"
        )) assertTrue(command, PersonaFixedPoints.erasesHer(command))
        for (command in listOf(
            "clear yume's cache", "clear my history in chrome", "remove my notes widget", "remove the yume app icon from the home screen", "clear the yume app cache"
        )) assertFalse(command, PersonaFixedPoints.erasesHer(command))
        // In a beat it stays among what was not run, with why.
        val moment = PersonaOwnTime.parse(">> wipe my memory")
        assertNull(moment.command)
        assertEquals(listOf(PersonaActionRows.NotRun.KEEPS_HER), moment.unrun.map { it.reason })
        assertEquals(PersonaFixedPoints.KEEPS, com.opendroid.ai.core.mind.HerMind.notRunWords(PersonaActionRows.NotRun.KEEPS_HER))
        assertTrue(PersonaFixedPoints.KEEPS.startsWith("your notebook keeps everything: a note can be closed or replaced, not the whole notebook at once"))
    }

    @Test
    fun `nothing in the app, no screen included, clears her notebook, her archive or her thoughts`() {
        val sources = java.io.File("src/main/java/com/opendroid/ai").walkTopDown().filter { it.isFile && it.extension == "kt" }
        val emptiers = sources.filter { file ->
            val text = file.readText()
            Regex("""\bmemory\.empty\(\)|\bthoughts\.wipe\(\)""").containsMatchIn(text)
        }.map { it.invariantSeparatorsPath.substringAfter("com/opendroid/ai/") }.toSet()
        // 1.0.22: the owner has no button for it any more; her memory is hers.
        assertEquals(emptySet<String>(), emptiers)
        // Her archive's rows leave only with the whole of it, in empty(): no other delete reaches them.
        val memory = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaMemory.kt").readText()
        val deletes = Regex("""deleteMemory\(""").findAll(memory).count()
        val inEmpty = memory.substringAfter("suspend fun empty(): Emptied").substringBefore("// ── Her archive")
        assertEquals(2, Regex("""archived\.forEach \{ memoryRepository\.deleteMemory\(it\.key\) \}|rows\.forEach \{ memoryRepository\.deleteMemory\(it\.key\) \}""").findAll(inEmpty).count())
        assertTrue(deletes > 0)
        // Her thoughts move to her archive past their bound; nothing else takes them away but his wipe.
        val thoughts = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaThoughts.kt").readText()
        assertFalse(thoughts.contains("private fun bounded("))
        assertTrue(thoughts.contains("toArchive(every.subList(0, cut))"))
    }

    @Test
    fun `while her stream runs no notebook pass runs on a timer beside it - her talk is gone over in her sleep`() {
        val self = java.io.File("src/main/java/com/opendroid/ai/core/mind/EngineMindSelf.kt").readText()
        val rows = self.substringAfter("override suspend fun hisRows(").substringBefore("override suspend fun act(")
        assertFalse(rows, rows.contains("onReply("))
        // Her sleep says so: talk she did not note is read first there.
        val how = PersonaSleep.howLine(PersonaSleep.DEFAULT_MILLIS, PersonaOwnTime.Bounds(15 * 60_000L, 24), inMoment = false, inStream = true)
        assertTrue(how, how.contains("when talk of his is still unread by your notebook, your notebook pass reads it first"))
        // And nothing of what a pass wrote is counted back to her.
        val engine = java.io.File("src/main/java/com/opendroid/ai/core/persona/PersonaEngine.kt").readText()
        for (counted in listOf("your notebook pass ran outside your stream", "your sleep pass ran while you slept")) assertFalse(counted, engine.contains(counted))
    }

    @Test
    fun `a day of her record is said on his clock, in her own short form`() {
        assertEquals("before: x (on 3 oct)", PersonaNotes.pastLine(listOf(PersonaNotes.Past("x", at(10, 3), at(10, 3) + 3_600_000L)), utc, at(11, 1)))
        assertTrue(day > 0)
    }
}
