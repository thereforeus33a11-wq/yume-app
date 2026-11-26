package com.opendroid.ai.core.service

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What Android's own Settings shows for the app: the channel of the permanent notification
 * (Settings > Apps > Yume > Notifications) and the accessibility service's text
 * (Settings > Accessibility > Yume). Neither names the stock app.
 */
class SystemNamesTest {

    @Test
    fun `the permanent notification's channel is named for her and keeps its old id`() {
        assertEquals("Yume app running", OpenDroidService.SERVICE_CHANNEL_NAME)
        assertFalse(OpenDroidService.SERVICE_CHANNEL_DESCRIPTION.contains("OpenDroid"))
        val service = File("src/main/java/com/opendroid/ai/core/service/OpenDroidService.kt").readText()
        // The id is what his settings for the channel hang on: renaming must not change it.
        assertTrue(service.contains("private const val CHANNEL_ID = \"opendroid_channel\""))
        assertTrue(service.contains("SERVICE_CHANNEL_NAME,"))
        assertTrue(service.contains("description = SERVICE_CHANNEL_DESCRIPTION"))
    }

    @Test
    fun `the accessibility service says what it does for her and for him`() {
        val strings = File("src/main/res/values/strings.xml").readText()
        val desc = strings.substringAfter("<string name=\"accessibility_service_desc\">").substringBefore("</string>")
        assertFalse(desc, desc.contains("OpenDroid"))
        assertTrue(desc, desc.contains("read your screen when you ask"))
        assertTrue(desc, desc.contains("lend it to her"))
    }
}
