package com.opendroid.ai.core.life.inner

import java.io.File

/**
 * The device-tuning log (1.0.21): off unless he turns it on in Settings, written only to a file on this phone, and handed out
 * only through the share sheet when he asks to export it. Nothing is ever sent by the app. It records numbers (motor
 * timings, how outings ended, what her senses scored and the gate decided, drive levels), never screen text, never
 * what anyone said and never an app's labels, so the constants can be tuned from his real phone.
 */
class Telemetry(private val file: File, private val enabled: () -> Boolean, private val clock: () -> Long = System::currentTimeMillis) {

    /** Appends one line of numbers for [kind]; does nothing while it is off. Never throws. */
    @Synchronized fun log(kind: String, fields: Map<String, Number>) {
        if (!enabled()) return
        try {
            file.parentFile?.mkdirs()
            if (file.exists() && file.length() > MAX_BYTES) trim()
            val body = fields.entries.joinToString(",") { "\"${it.key.filter { c -> c.isLetterOrDigit() || c == '_' }}\":${num(it.value)}" }
            file.appendText("{\"t\":${clock()},\"k\":\"${kind.filter { c -> c.isLetterOrDigit() || c == '_' }}\"${if (body.isEmpty()) "" else ",$body"}}\n")
        } catch (e: Exception) {
            // The log is never allowed to be the reason something else fails.
        }
    }

    /** The log file for export, or null when there is nothing in it. */
    @Synchronized fun exportFile(): File? = file.takeIf { it.exists() && it.length() > 0 }

    /** Removes everything recorded. */
    @Synchronized fun clear() {
        runCatching { file.delete() }
    }

    private fun trim() {
        val lines = file.readLines()
        file.writeText(lines.drop(lines.size / 2).joinToString("\n") + "\n")
    }

    private fun num(n: Number): String {
        val d = n.toDouble()
        return if (d.isNaN() || d.isInfinite()) "0" else if (n is Int || n is Long) n.toString() else "%.4f".format(java.util.Locale.ROOT, d)
    }

    companion object {
        const val MAX_BYTES = 2_000_000L
    }
}
