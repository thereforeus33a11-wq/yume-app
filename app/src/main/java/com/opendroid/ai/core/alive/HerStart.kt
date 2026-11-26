package com.opendroid.ai.core.alive

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.util.Log

/**
 * The phone's [StartGate], for every start path of hers: receivers, workers and services call it
 * first, before anything of theirs runs. One look at a time in this process ([LOCK]), so that two
 * paths starting together read each stop once. Only device-protected storage is touched, and
 * only numbers are read of how the app stopped (I8).
 */
object HerStart {

    private const val TAG = "HerStart"
    private val LOCK = Any()

    /** How many of the app's stops are asked of Android at a look. */
    private const val EXITS_ASKED = 16

    fun book(context: Context): StopBook = StopBook(Shelf.of(context))

    fun gate(context: Context): StartGate = StartGate(book(context), AndroidPhone(context.applicationContext))

    /** Whether a start by [path] may go on: the first thing every start path asks. */
    fun mayStart(context: Context, path: StartGate.Path): StartGate.Decision = synchronized(LOCK) {
        try {
            gate(context).mayStart(path).also { decision ->
                if (decision != StartGate.Decision.GO) Log.i(TAG, "No start by ${path.name}: ${decision.name}")
            }
        } catch (e: Exception) {
            // A record that cannot be read does not keep her asleep for ever; its kind only (I8).
            Log.w(TAG, "The record of her stops could not be read: ${e.javaClass.simpleName}")
            StartGate.Decision.GO
        }
    }

    fun mayStart(context: Context, path: StartGate.Path, then: () -> Unit) {
        if (mayStart(context, path) == StartGate.Decision.GO) then()
    }

    /** Whether she sleeps by his Stop (or the phone is not unlocked yet). */
    fun asleep(context: Context): Boolean = synchronized(LOCK) {
        try {
            gate(context).asleep()
        } catch (e: Exception) {
            Log.w(TAG, "The record of her stops could not be read: ${e.javaClass.simpleName}")
            false
        }
    }

    /** He opened her app or called her up: a sleep of his Stop ends. */
    fun heCalls(context: Context, by: WokeBy): StartGate.Decision = synchronized(LOCK) {
        try {
            gate(context).heCalls(by)
        } catch (e: Exception) {
            Log.w(TAG, "The record of her stops could not be read: ${e.javaClass.simpleName}")
            StartGate.Decision.GO
        }
    }

    /** He tapped her Stop in the app. */
    fun hisStop(context: Context): Unit = synchronized(LOCK) {
        try {
            gate(context).hisStop()
        } catch (e: Exception) {
            Log.w(TAG, "His Stop could not be kept: ${e.javaClass.simpleName}")
        }
    }

    /** What her next stream is told of how the last one stopped, after a look. */
    fun stopsAfter(context: Context, aliveAtMillis: Long): Stops = synchronized(LOCK) {
        try {
            val phone = AndroidPhone(context.applicationContext)
            val book = book(context)
            val gate = StartGate(book, phone)
            if (phone.unlocked()) gate.look()
            book.stopsAfter(aliveAtMillis, gate.updateLikeHis())
        } catch (e: Exception) {
            Log.w(TAG, "How her stream stopped could not be read: ${e.javaClass.simpleName}")
            Stops()
        }
    }

    /**
     * Her stream runs at [atMillis] ([StopBook.streamAlive]), or was stopped with a word ([ended]): kept beside the stops on
     * the device-protected shelf, so that only a stop that came while her mind ran counts as one of hers. A time only.
     */
    fun streamAlive(context: Context, atMillis: Long, ended: Boolean = false): Unit = synchronized(LOCK) {
        try {
            if (ended) book(context).streamEnded() else book(context).streamAlive(atMillis)
        } catch (e: Exception) {
            Log.w(TAG, "That her stream runs was not kept beside her stops: ${e.javaClass.simpleName}")
        }
    }

    /** What [stopsAfter] handed out was told. */
    fun letGoOfTold(context: Context): Unit = synchronized(LOCK) {
        try {
            book(context).letGoOfTold()
        } catch (e: Exception) {
            Log.w(TAG, "What she was told could not be kept: ${e.javaClass.simpleName}")
        }
    }

    /** The stops since [fromMillis], by kind. */
    fun countsSince(context: Context, fromMillis: Long): List<StopCount> = synchronized(LOCK) {
        try {
            book(context).countsSince(fromMillis, gate(context).updateLikeHis())
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** The phone as [StartGate] reads it. */
    class AndroidPhone(private val context: Context) : StartGate.Phone {
        override fun unlocked(): Boolean = (context.getSystemService(Context.USER_SERVICE) as? UserManager)?.isUserUnlocked != false

        override fun exits(): List<Exit> {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return emptyList()
            return try {
                // The reason, the time and the importance: never the description or the trace (I8).
                manager.getHistoricalProcessExitReasons(context.packageName, 0, EXITS_ASKED).map { Exit(it.reason, it.timestamp, it.importance) }
            } catch (e: Exception) {
                Log.w(TAG, "How the app stopped could not be read: ${e.javaClass.simpleName}")
                emptyList()
            }
        }

        override fun updatedAt(): Long? = try {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        } catch (e: Exception) {
            null
        }

        override fun sdk(): Int = Build.VERSION.SDK_INT

        override fun bootCount(): Int? = try {
            Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
        } catch (e: Exception) {
            null
        }

        override fun bootAt(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()
    }
}
