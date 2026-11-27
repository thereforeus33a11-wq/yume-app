package com.opendroid.ai.core.life.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RememberedTapTest {

    private fun node(label: String, l: Int, t: Int, r: Int, b: Int) = ScreenNode(desc = label, bounds = Box(l, t, r, b), clickable = true)

    private val icon = node("", 900, 100, 1000, 200)
    private val other = node("Settings", 100, 1000, 300, 1100)

    @Test
    fun `a remembered place is the control under it now, when that control can stand for what she means`() {
        // Remembered at 95% across and 7.5% down of a 1000 x 2000 screen: the icon's place.
        assertEquals(icon, PhoneSpace.byMemory(0.95 to 0.075, "search", 1000, 2000, listOf(icon, other)))
        // The same place with a label that says it is search.
        val labelled = node("Search", 900, 100, 1000, 200)
        assertEquals(labelled, PhoneSpace.byMemory(0.95 to 0.075, "search", 1000, 2000, listOf(labelled)))
    }

    @Test
    fun `a control that says it is something else, or an empty place, is not what she remembers`() {
        val moved = node("Settings", 900, 100, 1000, 200)
        assertNull(PhoneSpace.byMemory(0.95 to 0.075, "search", 1000, 2000, listOf(moved)))
        assertNull(PhoneSpace.byMemory(0.5 to 0.5, "search", 1000, 2000, listOf(icon, other)))
        assertNull(PhoneSpace.byMemory(null, "search", 1000, 2000, listOf(icon)))
        assertNull(PhoneSpace.byMemory(0.95 to 0.075, "search", 0, 0, listOf(icon)))
    }

    @Test
    fun `where two controls hold the place, the smaller one is it`() {
        val big = node("", 800, 0, 1000, 400)
        assertEquals(icon, PhoneSpace.byMemory(0.95 to 0.075, "search", 1000, 2000, listOf(big, icon)))
    }
}
