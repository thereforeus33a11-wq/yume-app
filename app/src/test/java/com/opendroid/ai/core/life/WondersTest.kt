package com.opendroid.ai.core.life

import com.opendroid.ai.core.persona.TestThoughtsCipher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Her curiosity list: at most twelve, closed by the same words, sealed on the disk. */
class WondersTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val hour = 60 * 60_000L

    private fun wonders(cipher: TestThoughtsCipher = TestThoughtsCipher()) = Wonders({ File(folder.root, "persona") }, cipher)

    @Test
    fun `a wonder line reads as a question or as one she lets go`() {
        assertEquals(Wonders.Line.Add("who started ganguro"), Wonders.parse(" who started ganguro "))
        assertEquals(Wonders.Line.Gone("who started ganguro"), Wonders.parse("who started ganguro | gone"))
        assertEquals(Wonders.Line.Gone("who started ganguro"), Wonders.parse("\"who started ganguro\" | Gone."))
        assertNull(Wonders.parse("  ...  "))
        assertEquals(Wonders.MAX_CHARS, (Wonders.parse("x".repeat(500)) as Wonders.Line.Add).text.length)
    }

    @Test
    fun `wonders are added once, closed by the same words, and past twelve the oldest moves to her archive`() = runBlocking {
        val store = wonders()
        assertTrue(store.apply(listOf(Wonders.Line.Add("who started ganguro")), atMillis = 0))
        assertTrue(store.apply(listOf(Wonders.Line.Add("Who started ganguro?")), atMillis = hour))
        assertEquals(listOf(Wonders.Wonder("who started ganguro", 0)), store.open())

        store.apply(listOf(Wonders.Line.Gone("who started ganguro")))
        assertEquals(0, store.count())

        store.apply((1..14).map { Wonders.Line.Add("question number $it") }, atMillis = 2 * hour)
        val open = store.open()
        assertEquals(Wonders.MAX, open.size)
        assertEquals("question number 3", open.first().text)
        assertEquals("question number 14", open.last().text)
        // None is let go of: the two oldest are in her archive, oldest first, with when she wrote them.
        assertEquals(listOf("question number 1", "question number 2"), store.archived().map { it.text })
        assertEquals(2 * hour, store.archived().first().atMillis)
        // And read back from the disk the same.
        assertEquals(listOf("question number 1", "question number 2"), wonders().archived().map { it.text })
    }

    @Test
    fun `a thirteenth wonder leaves the first in her archive`() = runBlocking {
        val store = wonders()
        store.apply((1..12).map { Wonders.Line.Add("wonder $it") }, atMillis = 0)
        assertTrue(store.archived().isEmpty())
        store.apply(listOf(Wonders.Line.Add("which host club does momo owe")), atMillis = hour)
        assertEquals(listOf("wonder 1"), store.archived().map { it.text })
        assertFalse(store.open().any { it.text == "wonder 1" })
        // His Empty takes the archive too.
        store.wipe()
        assertTrue(store.archived().isEmpty())
    }

    @Test
    fun `a gone line finds the wonder she means by most of its words`() = runBlocking {
        val store = wonders()
        store.apply(listOf(Wonders.Line.Add("why did egg magazine stop in 2014"), Wonders.Line.Add("what is a kogal")))
        store.apply(listOf(Wonders.Line.Gone("why did egg magazine stop")))
        assertEquals(listOf("what is a kogal"), store.open().map { it.text })
        store.apply(listOf(Wonders.Line.Gone("something else entirely")))
        assertEquals(1, store.count())
    }

    @Test
    fun `the file is sealed and survives a restart`() = runBlocking {
        val cipher = TestThoughtsCipher()
        wonders(cipher).apply(listOf(Wonders.Line.Add("SENTINEL who invented purikura")))
        val sealed = File(folder.root, "persona").listFiles()!!.single { it.name == "wonders.sealed" }
        assertFalse(sealed.readText().contains("SENTINEL"))
        assertEquals(listOf("SENTINEL who invented purikura"), wonders(cipher).open().map { it.text })
    }

    @Test
    fun `a file that cannot be opened reads as empty and is not written over`() = runBlocking {
        val cipher = TestThoughtsCipher()
        wonders(cipher).apply(listOf(Wonders.Line.Add("kept")))
        val file = File(File(folder.root, "persona"), "wonders.sealed")
        val before = file.readText()
        cipher.noReads = true
        val again = wonders(cipher)
        assertEquals(emptyList<Wonders.Wonder>(), again.open())
        assertFalse(again.apply(listOf(Wonders.Line.Add("new"))))
        assertEquals(before, file.readText())
    }

    @Test
    fun `the moment line lists them with their ages`() {
        val now = 3 * 24 * hour
        val line = Wonders.momentLine(listOf(Wonders.Wonder("who started ganguro", now - 2 * 24 * hour), Wonders.Wonder("what is a kogal", now - 5 * hour)), now)
        assertEquals("- things you wondered about, still on your list: \"who started ganguro\" (2 days ago), \"what is a kogal\" (5 h ago).", line)
        assertNull(Wonders.momentLine(emptyList(), now))
    }
}
