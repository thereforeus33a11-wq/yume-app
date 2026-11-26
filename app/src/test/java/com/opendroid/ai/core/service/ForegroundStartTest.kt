package com.opendroid.ai.core.service

import android.content.pm.ServiceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundStartTest {

    // ForegroundServiceStartNotAllowedException is an IllegalStateException; the stub
    // android.jar can't construct it on the JVM, so the tests throw its supertype.
    private fun notAllowed() = IllegalStateException("startForeground() not allowed due to mAllowStartForeground false")

    private val camera = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
    private val mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
    private val special = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE

    @Test
    fun `android 14 and later try the widest granted mask first and fall back to special use`() {
        // OWN_LIFE_PLAN phase 2: camera|microphone|specialUse, then microphone|specialUse, then specialUse.
        assertEquals(listOf(camera or mic or special, mic or special, special), ForegroundStart.typesFor(sdk = 35, micGranted = true, cameraGranted = true))
        assertEquals(listOf(mic or special, special), ForegroundStart.typesFor(sdk = 35, micGranted = true))
        // Each mask is tried only for what is granted.
        assertEquals(listOf(camera or special, special), ForegroundStart.typesFor(sdk = 34, micGranted = false, cameraGranted = true))
        assertEquals(listOf(special), ForegroundStart.typesFor(sdk = 34, micGranted = false))
    }

    @Test
    fun `android 11 to 13 use microphone, with the camera where granted, and older versions start untyped`() {
        assertEquals(listOf(mic), ForegroundStart.typesFor(sdk = 33, micGranted = true))
        assertEquals(listOf(camera or mic, mic), ForegroundStart.typesFor(sdk = 30, micGranted = true, cameraGranted = true))
        assertEquals(listOf<Int?>(null), ForegroundStart.typesFor(sdk = 29, micGranted = true, cameraGranted = true))
    }

    @Test
    fun `the camera is held only with its type, and before android 14 only after a start from the front`() {
        // Android 14 refuses a camera type it would not let the service use, so one that was taken holds.
        assertTrue(ForegroundStart.holdsCamera(sdk = 35, type = camera or mic or special, fromForeground = false))
        assertFalse(ForegroundStart.holdsCamera(sdk = 35, type = mic or special, fromForeground = true))
        assertFalse(ForegroundStart.holdsCamera(sdk = 35, type = special, fromForeground = true))
        // Android 11 to 13 take the type from the background too, and keep the camera shut then.
        assertFalse(ForegroundStart.holdsCamera(sdk = 33, type = camera or mic, fromForeground = false))
        assertTrue(ForegroundStart.holdsCamera(sdk = 33, type = camera or mic, fromForeground = true))
        assertTrue(ForegroundStart.holdsCamera(sdk = 29, type = null, fromForeground = false))
        assertTrue(ForegroundStart.holdsMicrophone(sdk = 34, type = mic or special, fromForeground = false))
        assertFalse(ForegroundStart.holdsMicrophone(sdk = 34, type = special, fromForeground = true))
    }

    @Test
    fun `after a start from the background the camera mask is refused and the next one is taken`() {
        val attempted = mutableListOf<Int?>()
        val type = ForegroundStart.startedWith(ForegroundStart.typesFor(sdk = 35, micGranted = true, cameraGranted = true)) { t ->
            attempted += t
            if (t != special) throw SecurityException("Starting FGS with type camera requires the app to be in the eligible state")
        }
        assertEquals(special, type)
        assertEquals(listOf<Int?>(camera or mic or special, mic or special, special), attempted)
        assertFalse(ForegroundStart.holdsCamera(sdk = 35, type = type, fromForeground = false))
        assertEquals(ForegroundStart.NOT_STARTED, ForegroundStart.startedWith(listOf(special)) { throw notAllowed() })
    }

    @Test
    fun `a boot start refused for microphone falls back to special use`() {
        val attempted = mutableListOf<Int?>()

        val started = ForegroundStart.startFirstAllowed(ForegroundStart.typesFor(sdk = 35, micGranted = true)) { type ->
            attempted += type
            if (type == (mic or special)) throw notAllowed()
        }

        assertTrue(started)
        assertEquals(listOf<Int?>(mic or special, special), attempted)
    }

    @Test
    fun `a sticky restart refused for every type reports failure instead of throwing`() {
        val started = ForegroundStart.startFirstAllowed(ForegroundStart.typesFor(sdk = 35, micGranted = true)) {
            throw notAllowed()
        }

        assertFalse(started)
    }

    @Test
    fun `a refused start on android 12 and 13 reports failure instead of throwing`() {
        val started = ForegroundStart.startFirstAllowed(ForegroundStart.typesFor(sdk = 31, micGranted = true)) {
            throw notAllowed()
        }

        assertFalse(started)
    }

    @Test
    fun `a missing mic permission still falls back to special use`() {
        val attempted = mutableListOf<Int?>()

        val started = ForegroundStart.startFirstAllowed(ForegroundStart.typesFor(sdk = 34, micGranted = true)) { type ->
            attempted += type
            if (type == (mic or special)) throw SecurityException("mic not in use")
        }

        assertTrue(started)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, attempted.last())
    }

    @Test
    fun `a start from the front adds a type only where one is granted and not held`() {
        // Neither granted: the app's start on every resume adds nothing.
        assertFalse(ForegroundStart.lacksAGrantedType(cameraGranted = false, cameraHeld = false, micGranted = false, micHeld = false))
        // Both held: nothing to add.
        assertFalse(ForegroundStart.lacksAGrantedType(cameraGranted = true, cameraHeld = true, micGranted = true, micHeld = true))
        // The microphone granted since the service started without it.
        assertTrue(ForegroundStart.lacksAGrantedType(cameraGranted = false, cameraHeld = false, micGranted = true, micHeld = false))
        // The camera granted, or refused where the service was started, and so not held.
        assertTrue(ForegroundStart.lacksAGrantedType(cameraGranted = true, cameraHeld = false, micGranted = true, micHeld = true))
    }
}
