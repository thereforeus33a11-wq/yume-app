package com.opendroid.ai.core.security

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Backups stay off (#86). Workspace documents, background photos and model files live outside the
 * sharedpref/database/datastore exclusions, so these guard the two settings that keep them on the device.
 */
@RunWith(RobolectricTestRunner::class)
class BackupPostureTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `merged manifest does not allow backup`() {
        assertEquals(0, context.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }

    @Test
    fun `device transfer excludes app files and external files`() {
        // Some manufacturers keep device transfer on despite allowBackup=false, so it needs its own rules.
        val deviceTransfer = File("src/main/res/xml/data_extraction_rules.xml").readText()
            .substringAfter("<device-transfer>")
            .substringBefore("</device-transfer>")

        assertTrue(deviceTransfer.contains("<exclude domain=\"file\" path=\".\"/>"))
        assertTrue(deviceTransfer.contains("<exclude domain=\"external\" path=\".\"/>"))
    }

    @Test
    fun `cloud backup and the older backup rules exclude app files and external files too`() {
        // The files directory holds more than the settings store: the persona's edited card is there.
        val cloudBackup = File("src/main/res/xml/data_extraction_rules.xml").readText()
            .substringAfter("<cloud-backup>")
            .substringBefore("</cloud-backup>")
        val olderRules = File("src/main/res/xml/backup_rules.xml").readText()

        for (rules in listOf(cloudBackup, olderRules)) {
            assertTrue(rules.contains("<exclude domain=\"file\" path=\".\"/>"))
            assertTrue(rules.contains("<exclude domain=\"external\" path=\".\"/>"))
            // What was excluded before still is.
            assertTrue(rules.contains("<exclude domain=\"sharedpref\" path=\".\"/>"))
            assertTrue(rules.contains("<exclude domain=\"database\" path=\".\"/>"))
            assertTrue(rules.contains("<exclude domain=\"file\" path=\"datastore/\"/>"))
        }
    }
}
