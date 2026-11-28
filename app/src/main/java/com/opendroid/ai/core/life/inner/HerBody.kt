package com.opendroid.ai.core.life.inner

import java.io.File

/**
 * The hook for my body in my self-model (1.0.24). Part of my 3D model exists and the rest of it will come as a file from
 * him; the app does not build or show it. Until something of it is here, my body is only what my card says (no body to be
 * seen in yet). Once a description of my model or my look is here, "my body" in my self-model means that: it says so
 * in my own words, with what the file says, and nothing else is built on it.
 */
object HerBody {

    /** Where he puts it: a plain text description of my model or my appearance, under the app's files. */
    const val FILE = "her_body/appearance.txt"

    /** At most this much of it reaches my prompt. */
    const val MAX_CHARS = 600

    /** What is here of my model or my look as text now, or null. Set once when the app starts. */
    @Volatile
    var present: () -> String? = { null }

    /** The reader of [FILE] under [filesDir]. */
    fun fromFiles(filesDir: File): () -> String? = {
        runCatching { File(filesDir, FILE).takeIf { it.isFile }?.readText() }.getOrNull()
    }

    /** My body in my own words, or empty while nothing of it is here. */
    fun line(description: String? = present()): String {
        val d = description?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.joinToString(" ")?.take(MAX_CHARS)?.trim().orEmpty()
        return if (d.isEmpty()) "" else "my body, as far as my model is here: $d"
    }
}
