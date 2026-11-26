package com.opendroid.ai.core.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.opendroid.ai.core.alive.HerStart
import com.opendroid.ai.core.alive.StartGate

/**
 * Starts the service that holds her space after the phone boots and after the app is updated
 * (a sideloaded APK installed over the last one stops the app, and he may tap Done rather than
 * Open). Both broadcasts let an app start a foreground service from the background; the
 * service then takes what Android allows from there (ForegroundStart.typesFor).
 *
 * His Stop first (I17): while she sleeps by it nothing starts and her heartbeat stays off. A boot
 * arrives once he has unlocked the phone, so her sealed stores can be read by then; until he
 * unlocks, nothing of the app runs at all.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val path = pathOf(intent?.action) ?: return
        if (context == null) return
        if (HerStart.mayStart(context, path) != StartGate.Decision.GO) {
            Heartbeat.off(context)
            return
        }
        // Her heartbeat is set again for this boot, or this update: Android dropped it with the old one.
        Heartbeat.arm(context)
        // An update of the app or of the phone may have dropped her accessibility service: put back only then (I20).
        com.opendroid.ai.core.alive.HandsBack.look(context)
        OpenDroidService.start(context)
    }

    companion object {
        /** Whether a broadcast with [action] starts the service: a boot, or this app replaced by an update. */
        fun startsTheService(action: String?): Boolean = pathOf(action) != null

        /** The start path a broadcast with [action] is, or null when it starts nothing. */
        fun pathOf(action: String?): StartGate.Path? = when (action) {
            Intent.ACTION_BOOT_COMPLETED -> StartGate.Path.BOOT
            Intent.ACTION_MY_PACKAGE_REPLACED -> StartGate.Path.UPDATE
            else -> null
        }
    }
}
