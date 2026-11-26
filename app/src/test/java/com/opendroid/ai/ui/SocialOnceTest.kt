package com.opendroid.ai.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Social is one screen: the dashboard's tab. The navigation graph has no second copy of it. */
class SocialOnceTest {

    @Test
    fun `social opens only as the dashboard tab`() {
        assertTrue(Screen.Social in DASHBOARD_TABS)
        val navigation = File("src/main/java/com/opendroid/ai/ui/Navigation.kt").readText()
        assertFalse(navigation.contains("OpenDroidRoutes.SOCIAL"))
        assertFalse(navigation.contains("const val SOCIAL"))
        assertEquals(1, Regex("SocialScreen\\(").findAll(navigation).count())
        assertTrue(navigation.contains("Screen.Social -> SocialScreen(viewModel = socialViewModel)"))
    }
}
