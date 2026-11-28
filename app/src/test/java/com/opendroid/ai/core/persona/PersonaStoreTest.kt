package com.opendroid.ai.core.persona

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.core.persona.PersonaStore.EditBase
import com.opendroid.ai.data.db.MigrationTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * A saved edit of the card takes the place of the built-in one for good. It must not
 * shadow a newer built-in card without the owner being told, must never be seen
 * half-written, and a failed write must leave the card she runs on as it was. The same
 * holds for his wording of what lies under her awareness.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class PersonaStoreTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val directory get() = File(context.filesDir, "persona")

    /** The store of an app version that ships [builtIn] as its card. */
    private fun store(builtIn: String) = PersonaStore(context) { path -> if (path.endsWith("card.md")) builtIn else "" }

    @Before
    fun startClean() {
        directory.deleteRecursively()
    }

    @Test
    fun `without an edit she runs on the built-in card and there is nothing to say`() {
        val store = store("I am Yume.\n")
        assertEquals("I am Yume.\n", store.card())
        assertFalse(store.hasOverride())
        assertEquals(EditBase.NONE, store.editBase())
        // A build that ships no card has no persona.
        assertEquals("", store("").card())
    }

    @Test
    fun `a saved edit is what she runs on, and it knows which built-in card it was made on`() {
        val store = store("I am Yume.\n")
        store.saveCard("  I am Yume, and i keep bees.  ")

        assertEquals("I am Yume, and i keep bees.\n", store.card())
        assertTrue(store.hasOverride())
        assertEquals(EditBase.CURRENT, store.editBase())
        // The same version, started again: still nothing to say.
        assertEquals(EditBase.CURRENT, store("I am Yume.\n").editBase())
    }

    @Test
    fun `a newer built-in card is noticed instead of being shadowed in silence`() {
        store("I am Yume.\n").saveCard("I am Yume, and i keep bees.")

        // The app is updated and ships another card.
        val updated = store("I am Yume. I say what i want.\n")
        assertEquals("I am Yume, and i keep bees.\n", updated.card())
        assertEquals(EditBase.CHANGED, updated.editBase())

        // Saving the edit again does not settle it: it still stands on the old card.
        updated.saveCard("I am Yume, and i keep bees and chickens.")
        assertEquals(EditBase.CHANGED, updated.editBase())
    }

    @Test
    fun `keep mine records the new built-in card, until it changes once more`() {
        store("I am Yume.\n").saveCard("I am Yume, and i keep bees.")
        val updated = store("I am Yume. I say what i want.\n")

        updated.keepEdit()

        assertEquals(EditBase.CURRENT, updated.editBase())
        assertEquals("I am Yume, and i keep bees.\n", updated.card())
        assertEquals(EditBase.CURRENT, store("I am Yume. I say what i want.\n").editBase())
        assertEquals(EditBase.CHANGED, store("I am Yume. Third version.\n").editBase())
    }

    @Test
    fun `use the new one removes the edit and its record`() {
        store("I am Yume.\n").saveCard("I am Yume, and i keep bees.")
        val updated = store("I am Yume. I say what i want.\n")

        updated.saveCard("")

        assertEquals("I am Yume. I say what i want.\n", updated.card())
        assertFalse(updated.hasOverride())
        assertEquals(EditBase.NONE, updated.editBase())
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
        // An edit made now is made on the card of this version.
        updated.saveCard("I am Yume. I say what i want, loudly.")
        assertEquals(EditBase.CURRENT, updated.editBase())
    }

    @Test
    fun `an edit saved before the record existed is said to be unknown, not unchanged`() {
        directory.mkdirs()
        File(directory, "card.md").writeText("I am Yume, and i keep bees.\n")

        val store = store("I am Yume. I say what i want.\n")
        assertEquals("I am Yume, and i keep bees.\n", store.card())
        assertEquals(EditBase.UNKNOWN, store.editBase())

        store.keepEdit()
        assertEquals(EditBase.CURRENT, store.editBase())
    }

    @Test
    fun `an edit that says what the built-in card says shadows nothing`() {
        directory.mkdirs()
        File(directory, "card.md").writeText("I am Yume.\n\n")
        assertEquals(EditBase.CURRENT, store("I am Yume.\n").editBase())
    }

    @Test
    fun `a card saved into a build that ships none is hers, with nothing to hold it against`() {
        val store = store("")
        store.saveCard("I am Yume.")
        assertEquals("I am Yume.\n", store.card())
        assertEquals(EditBase.NONE, store.editBase())
    }

    @Test
    fun `the card on disk is always whole, and nothing is left beside it`() {
        val store = store("I am Yume.\n")
        store.saveCard("first edit")
        store.saveCard("second edit")

        assertEquals("second edit\n", File(directory, "card.md").readText())
        assertEquals(setOf("card.md", "card.base"), directory.list().orEmpty().toSet())
    }

    @Test
    fun `every change to the saved card is counted, so a screen can ask again who talks`() {
        val store = store("I am Yume.\n")
        val start = store.changes.value
        store.saveCard("an edit")
        assertEquals(start + 1, store.changes.value)
        store.keepEdit()
        assertEquals(start + 2, store.changes.value)
        store.saveCard("")
        assertEquals(start + 3, store.changes.value)
    }

    @Test
    fun `a write that fails is reported and leaves the card she runs on as it was`() {
        val store = store("I am Yume.\n")
        assertEquals("I am Yume.\n", store.card())
        // Nothing can be written below a file that stands where the directory should be.
        directory.parentFile!!.mkdirs()
        directory.writeText("in the way")
        val before = store.changes.value

        try {
            store.saveCard("an edit that cannot be stored")
            fail("expected the failed write to be reported")
        } catch (expected: IOException) {
            // Reported to the caller, which shows it on the screen.
        }

        assertEquals("I am Yume.\n", store.card())
        assertFalse(store.hasOverride())
        assertEquals(before, store.changes.value)
    }

    // ── His wording of what lies under her awareness ─────────────────────────────────

    @Test
    fun `his wording of what lies under her is whole on disk, and nothing is left beside it`() {
        val store = store("I am Yume.\n")
        assertEquals(null, store.savedUnderText())

        store.saveUnderText("  She grew up above a harbour.  ")
        store.saveUnderText("She grew up above a harbour and left it at night.")

        assertEquals("She grew up above a harbour and left it at night.\n", store.savedUnderText())
        assertEquals(listOf("under.txt"), directory.list().orEmpty().toList())
        // A blank text removes it, which brings back the text from her files.
        store.saveUnderText(" ")
        assertEquals(null, store.savedUnderText())
        assertEquals(emptyList<String>(), directory.list().orEmpty().toList())
    }

    @Test
    fun `a wording that cannot be written leaves the one saved before as it was`() {
        val store = store("I am Yume.\n")
        store.saveUnderText("She grew up above a harbour.")
        // A new text is written beside the saved one before it takes its place. The
        // storage does not take it: a folder stands where it would be written.
        assertTrue(File(directory, "under.txt.tmp").mkdirs())

        try {
            store.saveUnderText("She grew up above a harbour. He keeps bees.")
            fail("expected the failed write to be reported")
        } catch (expected: IOException) {
            // Reported to the caller, which shows it on the screen.
        }

        // Not emptied and not cut short: she still runs on what he saved before.
        assertEquals("She grew up above a harbour.\n", store.savedUnderText())
        // Once the storage takes it the same call saves it.
        store.saveUnderText("She grew up above a harbour. He keeps bees.")
        assertEquals("She grew up above a harbour. He keeps bees.\n", store.savedUnderText())
    }

    @Test
    fun `a saved card in the second person moves to her first person once, with the old text kept beside it`() {
        val store = store("I am Yume, built in.\n")
        val old = "You are Yume. Your voice is blunt. He tells you what he wants and you do not flatter him."
        store.saveCard(old)
        assertEquals(PersonaStore.FirstPersonMove.CONVERTED, store.moveSavedTextsToFirstPerson())
        assertEquals("I am Yume. My voice is blunt. He tells me what he wants and i do not flatter him.", store.card().trim())
        assertEquals(old, File(directory, "card.before-1.0.24.md").readText().trim())
        assertEquals(PersonaStore.FirstPersonMove.ALREADY_DONE, store.moveSavedTextsToFirstPerson())
    }

    @Test
    fun `a saved card that is only the old stock headings falls back to the built-in first person card`() {
        val store = store("I am Yume, built in.\n")
        store.saveCard("WHAT YOU ARE\nyou are a gyaru\nGIRL YOU USED TO BE\nyou were quiet")
        assertEquals(PersonaStore.FirstPersonMove.FELL_BACK_TO_BUILT_IN, store.moveSavedTextsToFirstPerson())
        assertFalse(store.hasOverride())
        assertEquals("I am Yume, built in.\n", store.card())
        assertTrue(File(directory, "card.before-1.0.24.md").isFile)
    }

    @Test
    fun `a saved card already in her first person is not touched`() {
        val store = store("I am Yume, built in.\n")
        store.saveCard("I am Yume and i keep bees. My hands are mine.")
        assertEquals(PersonaStore.FirstPersonMove.KEPT_AS_IT_WAS, store.moveSavedTextsToFirstPerson())
        assertEquals("I am Yume and i keep bees. My hands are mine.", store.card().trim())
        assertEquals(PersonaStore.FirstPersonMove.NOTHING_SAVED, store("x").also { File(directory, "first_person_1_0_24.done").delete(); File(directory, "card.md").delete() }.moveSavedTextsToFirstPerson())
    }
}
