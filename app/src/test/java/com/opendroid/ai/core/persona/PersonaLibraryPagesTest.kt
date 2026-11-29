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
}
