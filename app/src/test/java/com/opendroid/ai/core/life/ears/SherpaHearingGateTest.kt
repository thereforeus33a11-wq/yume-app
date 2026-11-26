package com.opendroid.ai.core.life.ears

import android.Manifest
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.opendroid.ai.data.db.MigrationTestApplication
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The ears do not open without the microphone permission, nor without their models on the phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = MigrationTestApplication::class)
class SherpaHearingGateTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val models = EarsModelStore(context)
    private val hearing = SherpaHearing(context, models, VoicePrintStore(context))
    private val listener = object : HearingEngine.Listener {
        override fun heard(heard: Heard) = Unit
    }

    @Test
    fun `without the microphone permission nothing opens`() {
        shadowOf(context).denyPermissions(Manifest.permission.RECORD_AUDIO)
        assertEquals(HearingEngine.Closed.NO_PERMISSION, hearing.open(listener))
        assertFalse(hearing.isOpen)
    }

    @Test
    fun `without the models nothing opens, for either recogniser`() {
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        for (choice in EarsModels.Recognizer.entries) {
            hearing.recognizer = choice
            assertFalse(models.ready(choice))
            assertEquals(EarsModels.needed(choice), models.missing(choice))
            assertEquals(HearingEngine.Closed.NO_MODELS, hearing.open(listener))
            assertFalse(hearing.isOpen)
        }
    }

    @Test
    fun `the models live in the app's no-backup storage`() {
        assertEquals(File(context.noBackupFilesDir, EarsModelStore.DIRECTORY), models.root)
        assertTrue(models.root.path.startsWith(context.noBackupFilesDir.path))
        assertEquals(0L, models.bytesOnPhone())
    }
}
