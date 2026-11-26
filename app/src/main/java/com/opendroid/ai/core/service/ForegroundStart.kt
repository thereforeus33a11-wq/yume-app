package com.opendroid.ai.core.service

import android.annotation.SuppressLint
import android.content.pm.ServiceInfo

/**
 * Picks the foreground service type for [OpenDroidService] and starts it without
 * letting a refused start escape onCreate.
 */
internal object ForegroundStart {

    /**
     * Types to try in order, widest first: camera, microphone and special use together, then
     * without the camera, then special use alone, each mask tried only for what is granted
     * ([micGranted], [cameraGranted]). Android 14 and later refuse a camera or microphone type
     * the app may not use from where it was started (in the background), so the next mask is
     * tried. null means an untyped startForeground (before API 30). The constants are
     * compile-time ints gated on [sdk], which lint's InlinedApi check cannot tie to SDK_INT.
     */
    @SuppressLint("InlinedApi")
    fun typesFor(sdk: Int, micGranted: Boolean, cameraGranted: Boolean = false): List<Int?> {
        val camera = ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        val mic = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val special = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        return when {
            sdk >= 34 -> buildList<Int?> {
                if (cameraGranted && micGranted) add(camera or mic or special)
                if (cameraGranted && !micGranted) add(camera or special)
                if (micGranted) add(mic or special)
                add(special)
            }
            sdk >= 30 -> if (cameraGranted) listOf(camera or mic, mic) else listOf(mic)
            else -> listOf(null)
        }
    }

    /**
     * Whether a service started with [type] may use the camera: its type has the camera, and
     * it was started from the front ([fromForeground]). From Android 14 a camera type is
     * refused outright where it may not be used, so one that was taken holds; before, it is
     * taken anyway and only a start from the front lets the camera open. Before Android 11 a
     * service has no type and the camera is the app's while it runs in front.
     */
    @SuppressLint("InlinedApi")
    fun holdsCamera(sdk: Int, type: Int?, fromForeground: Boolean): Boolean = when {
        sdk < 30 -> true
        type == null -> false
        (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA) == 0 -> false
        else -> sdk >= 34 || fromForeground
    }

    /** As [holdsCamera], for the microphone. */
    @SuppressLint("InlinedApi")
    fun holdsMicrophone(sdk: Int, type: Int?, fromForeground: Boolean): Boolean = when {
        sdk < 30 -> true
        type == null -> false
        (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) == 0 -> false
        else -> sdk >= 34 || fromForeground
    }

    /**
     * Whether a start from the front would add a type: the camera or the microphone is
     * granted ([cameraGranted], [micGranted]) but not held ([cameraHeld], [micHeld]). With
     * neither granted there is nothing to add, so the app's start on every resume changes nothing.
     */
    fun lacksAGrantedType(cameraGranted: Boolean, cameraHeld: Boolean, micGranted: Boolean, micHeld: Boolean): Boolean =
        (cameraGranted && !cameraHeld) || (micGranted && !micHeld)

    /**
     * Tries each type until one starts. Android 14+ refuses a microphone FGS without
     * RECORD_AUDIO in use (SecurityException). Android 15 refuses one from BOOT_COMPLETED,
     * and Android 12+ refuses any FGS started from the background, such as a START_STICKY
     * restart; both throw ForegroundServiceStartNotAllowedException, an IllegalStateException.
     * False means nothing started and the caller must stop instead of crashing.
     */
    fun startFirstAllowed(types: List<Int?>, start: (Int?) -> Unit): Boolean = startedWith(types, start) != NOT_STARTED

    /** [startFirstAllowed], answering the type that started, null for an untyped start, or [NOT_STARTED]. */
    fun startedWith(types: List<Int?>, start: (Int?) -> Unit): Int? {
        for (type in types) {
            try {
                start(type)
                return type
            } catch (e: SecurityException) {
                // try the next type
            } catch (e: IllegalStateException) {
                // try the next type
            }
        }
        return NOT_STARTED
    }

    /** What [startedWith] answers when no type started. */
    const val NOT_STARTED = -1
}
