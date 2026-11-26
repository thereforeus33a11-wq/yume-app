package com.opendroid.ai.core.service

import android.content.Intent
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The service that holds her space is started after a boot and after an update of the app,
 * and from the app whatever the microphone permission: her outings live in it, and without
 * it every one of them is refused.
 */
class BootReceiverTest {

    private val main = File("src/main")

    @Test
    fun `a boot and an update of the app start the service, nothing else does`() {
        assertTrue(BootReceiver.startsTheService(Intent.ACTION_BOOT_COMPLETED))
        assertTrue(BootReceiver.startsTheService(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertFalse(BootReceiver.startsTheService(Intent.ACTION_PACKAGE_REPLACED))
        assertFalse(BootReceiver.startsTheService(null))
    }

    @Test
    fun `the manifest hands the receiver both broadcasts`() {
        val receiver = File(main, "AndroidManifest.xml").readText()
            .substringAfter("android:name=\".core.service.BootReceiver\"").substringBefore("</receiver>")
        assertTrue(receiver.contains("<action android:name=\"android.intent.action.BOOT_COMPLETED\" />"))
        assertTrue(receiver.contains("<action android:name=\"android.intent.action.MY_PACKAGE_REPLACED\" />"))
    }

    @Test
    fun `the app starts the service whatever the microphone permission`() {
        // MainActivity starts it at each start of its screen through HisOpening, which it watches from onCreate.
        assertTrue(File(main, "java/com/opendroid/ai/MainActivity.kt").readText().contains("HisOpening.watch(this, savedInstanceState)"))
        for (path in listOf("java/com/opendroid/ai/MainActivity.kt", "java/com/opendroid/ai/core/alive/HisOpening.kt", "java/com/opendroid/ai/ui/Navigation.kt")) {
            val code = File(main, path).readText().lines().filterNot { it.trimStart().startsWith("//") }.joinToString("\n")
            if (!path.endsWith("MainActivity.kt")) assertTrue(path, code.contains("OpenDroidService.start("))
            assertFalse(path, code.contains("Manifest.permission.RECORD_AUDIO"))
            assertFalse(path, code.contains("recordAudioServiceStarted"))
        }
    }
}
