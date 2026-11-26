package com.opendroid.ai.core.alive

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.role.RoleManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.provider.Telephony
import android.util.Log

/**
 * What the phone allows the app that keeps her going (OS_PLAN §4.2, OS0): no battery limits,
 * exact alarms, the seat behind his side key, and which app holds his messages. Read from
 * Android's own answers each time, never set or asked for here: only he changes them, on the
 * phone's own screens (I20).
 */
object PhoneHealth {

    private const val TAG = "PhoneHealth"

    /** The phone lets the app run without battery limits. */
    fun unrestricted(context: Context): Boolean? = try {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isIgnoringBatteryOptimizations(context.packageName)
    } catch (e: Exception) {
        null
    }

    /**
     * The phone lets the app run in the background: Android's own public answer
     * ([ActivityManager.isBackgroundRestricted], Android 9 and later), false where he or the phone restricted it, which
     * the second grant of his computer session lifts. Null where the phone cannot say (before Android 9).
     */
    fun runsInBackground(context: Context): Boolean? = try {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) null else context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted?.not()
    } catch (e: Exception) {
        null
    }

    /** The phone lets the app set exact alarms (always before Android 12). */
    fun exactAlarms(context: Context): Boolean? = try {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) true else context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms()
    } catch (e: Exception) {
        null
    }

    /** The app holds the phone's assistant role (his side key). Read only: the app never asks for it. */
    fun holdsSideKey(context: Context): Boolean? = holdsRole(context, ROLE_ASSISTANT)

    /** [RoleManager.ROLE_ASSISTANT], by its value: the name exists before Android 10, where no role can be read. */
    const val ROLE_ASSISTANT = "android.app.role.ASSISTANT"

    /** Whether the app holds [role]; null where the phone cannot say. */
    fun holdsRole(context: Context, role: String): Boolean? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        return try {
            val roles = context.getSystemService(RoleManager::class.java) ?: return null
            if (!roles.isRoleAvailable(role)) null else roles.isRoleHeld(role)
        } catch (e: Exception) {
            Log.w(TAG, "A role could not be read: ${e.javaClass.simpleName}")
            null
        }
    }

    /** The package of his messages app: the one that holds the phone's messages role now, read each time. */
    fun messagesPackage(context: Context): String? = try {
        Telephony.Sms.getDefaultSmsPackage(context)
    } catch (e: Exception) {
        null
    }

    /** The name of an app as his phone shows it; null where it is not installed. */
    fun label(context: Context, pkg: String): String? = try {
        val info = context.packageManager.getApplicationInfo(pkg, 0)
        context.packageManager.getApplicationLabel(info).toString()
    } catch (e: PackageManager.NameNotFoundException) {
        null
    } catch (e: Exception) {
        null
    }
}
