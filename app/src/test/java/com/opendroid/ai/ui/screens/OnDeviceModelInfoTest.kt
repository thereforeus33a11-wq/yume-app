package com.opendroid.ai.ui.screens

import com.opendroid.ai.core.llm.OnDeviceModelRegistry
import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Info button of an on-device model opens what the catalog says of it, and is never a dead tap. */
class OnDeviceModelInfoTest {

    @Test
    fun `info names the file, the size, the context, the checksum and how it is downloaded`() {
        val managed = OnDeviceModelRegistry.liteRTOnly.first { it.isManagedDownloadAvailable }
        val lines = onDeviceModelInfo(managed)
        assertTrue(lines.toString(), lines.contains("File: ${managed.modelFilename}"))
        assertTrue(lines.toString(), lines.any { it.startsWith("Download size: ") })
        assertTrue(lines.toString(), lines.contains("Context: ${managed.contextWindow} tokens, prompt and reply together"))
        assertTrue(lines.toString(), lines.contains("SHA-256: ${managed.sha256}"))
        assertTrue(
            lines.toString(),
            lines.contains(if (managed.authRequired) "Gated download: needs a Hugging Face token." else "Public download: no token needed.")
        )

        // An import of his own has no size, checksum or source in the catalog: those lines are left out.
        val custom = OnDeviceModelRegistry.customSpec("custom-x", "Mine", "mine.task")
        val own = onDeviceModelInfo(custom)
        assertTrue(own.contains("No checked download in the app: import the file yourself."))
        assertFalse(own.any { it.startsWith("SHA-256") || it.startsWith("Download size") || it.startsWith("From:") })
    }

    @Test
    fun `the button opens the details instead of doing nothing`() {
        val settings = File("src/main/java/com/opendroid/ai/ui/screens/SettingsScreen.kt").readText()
        assertFalse(settings.contains("No-op"))
        assertTrue(settings.contains("onClick = { modelInfoShown = spec }"))
        assertTrue(settings.contains("onDeviceModelInfo(spec).forEach"))
    }
}
