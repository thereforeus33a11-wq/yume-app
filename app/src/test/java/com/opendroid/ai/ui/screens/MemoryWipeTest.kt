package com.opendroid.ai.ui.screens

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Wipe Category" in the Memory tab asks first, naming what goes for the tab that is open,
 * and wipes only on his yes. Macros are kept in the Macros tab alone.
 */
class MemoryWipeTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `each tab's wipe is asked about in words that name what goes`() {
        assertEquals(
            listOf("GROWTH_GRAPH", "SEMANTIC", "WORKING", "EPISODIC"),
            MemoryScreenTab.entries.map { it.name }
        )
        assertEquals("Delete every chat?", memoryWipeQuestion(MemoryScreenTab.EPISODIC).title)
        assertTrue(memoryWipeQuestion(MemoryScreenTab.EPISODIC).text.contains("not only the one open now"))
        val longTerm = memoryWipeQuestion(MemoryScreenTab.SEMANTIC)
        assertEquals("Delete all saved facts and the growth graph?", longTerm.title)
        assertTrue(longTerm.text.contains("Her own notebook stays."))
        assertTrue(memoryWipeQuestion(MemoryScreenTab.GROWTH_GRAPH).text.contains("The facts you saved and your secrets stay."))
        for (tab in MemoryScreenTab.entries) {
            val question = memoryWipeQuestion(tab)
            assertTrue(tab.name, question.title.endsWith("?"))
            assertTrue(tab.name, question.confirm.isNotBlank())
        }
    }

    @Test
    fun `the button only asks, and the wipe runs from the dialog's yes`() {
        val screen = source("ui/screens/MemoryScreen.kt")
        val button = screen.substringAfter("actions = {").substringBefore("Wipe Category")
        assertTrue(button.contains("TextButton(onClick = { wipeAsked = selectedTab })"))
        assertFalse(button.contains("clearMemories"))
        val dialog = screen.substringAfter("wipeAsked?.let { tab ->").substringBefore("dismissButton")
        assertTrue(dialog.contains("val question = memoryWipeQuestion(tab)"))
        assertTrue(dialog.contains("viewModel.clearMemories(MemoryType.EPISODIC)"))
        assertTrue(dialog.contains("viewModel.clearMemoryTier(MemoryTier.LEARNED_PATTERN)"))
        // Nothing else in the screen wipes a whole category.
        assertEquals(4, Regex("viewModel\\.clear(Memories|MemoryTier)\\(").findAll(screen).count())
    }

    @Test
    fun `macros are listed and deleted in the Macros tab only`() {
        val screen = source("ui/screens/MemoryScreen.kt")
        assertFalse(screen.contains("ProceduralMemoryView"))
        assertFalse(screen.contains("MemoryType.PROCEDURAL"))
        val viewModel = source("ui/viewmodel/MemoryViewModel.kt")
        assertFalse(viewModel.contains("macrosList"))
        assertFalse(viewModel.contains("fun deleteMacro"))
        assertTrue(source("ui/screens/MacrosScreen.kt").contains("onDelete = { viewModel.deleteMacro(mc.id) }"))
    }
}
