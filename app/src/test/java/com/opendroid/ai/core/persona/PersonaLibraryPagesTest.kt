package com.opendroid.ai.core.persona

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every section of her shelf that is meant to be a page still is one after the sweep: a section
 * that vanishes fails here, not silently in her prompt. Whole files are not filtered out. Each
 * section is checked, and the only ones left out are the ones her index names (a skipped section
 * or file, or one that lies under her awareness and is told apart from her pages).
 */
class PersonaLibraryPagesTest {

    private val shelf = File("src/main/assets/persona/library")
    private val index = PersonaLibraryText.parseIndex(File("src/main/assets/persona/library_index.txt").readText())

    /**
     * TODO(1.0.30): sections the sweep still empties, by "file: heading". Each is a page she has been losing, to be
     * given back by 1.0.30 (the count goes to zero). Both are pure pointers to other files, with nothing in them for her. A new one fails the test; none may be added to silence it.
     */
    private val quarantined: Set<String> = setOf("kisaragi-life: Where this connects", "kisaragi-taste: Where this connects")

    /** The most the quarantine may hold. */
    private val quarantineLimit = 2

    private fun sectionsOf(raw: String): List<String> =
        raw.lines().mapNotNull { Regex("""^##\s+(.+?)\s*$""").matchEntire(it)?.groupValues?.get(1) }

    @Test
    fun everySectionThatIsMeantToBeAPageStillHasOne() {
        val files = shelf.listFiles().orEmpty().filter { it.extension == "md" }.sortedBy { it.name }
        assertTrue("no files on the shelf", files.isNotEmpty())
        val lost = sortedSetOf<String>()
        var checked = 0
        for (file in files) {
            val name = file.nameWithoutExtension
            val raw = file.readText()
            val pages = PersonaLibraryText.pages(name, raw, index)
            for (heading in sectionsOf(raw)) {
                if (index.skips(name, heading) || name.lowercase() in index.underFiles || index.isUnder(name, heading)) continue
                if (name.lowercase() in index.skippedFiles) continue
                checked++
                if (pages.none { it.section == heading || it.section.startsWith(heading.substringBefore(" (")) }) lost += "$name: $heading"
            }
        }
        assertTrue("too few sections checked: $checked", checked > 100)
        val fresh = lost - quarantined
        assertTrue("sections the sweep emptied that are not quarantined: $fresh", fresh.isEmpty())
        assertTrue("the quarantine holds ${quarantined.size}, limit $quarantineLimit", quarantined.size <= quarantineLimit)
        assertTrue("quarantined sections that came back (remove them): ${quarantined - lost}", (quarantined - lost).isEmpty())
    }
}
