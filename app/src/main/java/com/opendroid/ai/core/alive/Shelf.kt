package com.opendroid.ai.core.alive

import android.content.Context
import android.content.SharedPreferences

/**
 * A few numbers and fixed names, kept across restarts (I6, I8: never a word of hers or his).
 * The phone's copy lives in device-protected storage ([of]), which Android lets the app read
 * before his first unlock after a reboot, so that the state of his Stop can be read on any path.
 */
interface Shelf {
    fun long(key: String): Long?
    fun int(key: String): Int?
    fun text(key: String): String?
    fun put(key: String, value: Long?)
    fun putInt(key: String, value: Int?)
    fun putText(key: String, value: String?)

    /** Several changes at once, written together. */
    fun edit(change: Shelf.() -> Unit) = change()

    companion object {
        /** The one shelf of this phone: a small file in device-protected storage. */
        fun of(context: Context): Shelf {
            val storage = context.applicationContext.createDeviceProtectedStorageContext()
            return Prefs(storage.getSharedPreferences(FILE, Context.MODE_PRIVATE))
        }

        const val FILE = "her_stops"
    }

    /**
     * [Shelf] on Android's preferences. Written at once ([SharedPreferences.Editor.commit]), not in
     * the background: his Stop is often followed straight away by the app being stopped, and the
     * state must be on disk by then (I17).
     */
    @android.annotation.SuppressLint("ApplySharedPref")
    class Prefs(private val prefs: SharedPreferences) : Shelf {
        private var batch: SharedPreferences.Editor? = null

        override fun long(key: String): Long? = if (prefs.contains(key)) prefs.getLong(key, 0L) else null
        override fun int(key: String): Int? = if (prefs.contains(key)) prefs.getInt(key, 0) else null
        override fun text(key: String): String? = prefs.getString(key, null)

        private fun write(change: SharedPreferences.Editor.() -> Unit) {
            val open = batch
            if (open != null) open.change() else prefs.edit().apply(change).commit()
        }

        override fun put(key: String, value: Long?) = write { if (value == null) remove(key) else putLong(key, value) }
        override fun putInt(key: String, value: Int?) = write { if (value == null) remove(key) else putInt(key, value) }
        override fun putText(key: String, value: String?) = write { if (value == null) remove(key) else putString(key, value) }

        override fun edit(change: Shelf.() -> Unit) {
            val editor = prefs.edit()
            batch = editor
            try {
                change()
            } finally {
                batch = null
            }
            editor.commit()
        }
    }
}
