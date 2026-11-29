package com.opendroid.ai.core.persona

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every file on her shelf still yields a page after the sweep: a section that vanishes fails here, not in her prompt. */
class PersonaLibraryPagesTest {

    private val shelf = File("src/main/assets/persona/library")
    private val index = PersonaLibraryText.parseIndex(File("src/main/assets/persona/library_index.txt").readText())

    @Test
    fun everyFileOnTheShelfStillHasPages() {
        val files = shelf.listFiles().orEmpty().filter { it.extension == "md" }
        assertTrue("no files on the shelf", files.isNotEmpty())
        val empty = files.filter { PersonaLibraryText.pages(it.nameWithoutExtension, it.readText(), index).isEmpty() }
        assertTrue("files the sweep emptied: " + empty.map { it.name }, empty.isEmpty())
    }

    @Test
    fun aSectionOpeningOnTheBuriedThingKeepsTheRestOfItsLine() {
        val raw = "## A section\n\nShe has a blind spot about the weather. She likes rain and keeps an umbrella.\n"
        val pages = PersonaLibraryText.pages("neutral-test", raw, PersonaLibraryText.parseIndex(""))
        assertTrue("the section vanished", pages.isNotEmpty())
        assertTrue(pages.first().text, "She likes rain" in pages.first().text)
    }
}
