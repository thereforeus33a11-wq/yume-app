package com.opendroid.ai.core.voice.own

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Why her voice is not sounding, said where he can read it. Her voice is the only voice
 * there is (no phone voice speaks for her), so every way it can fail is a silence, and a
 * silence nobody can explain is what 1.0.23 had. Held in memory; the words carry no text
 * of hers, and are for him, in Settings.
 */
object VoiceHealth {
    private val state = MutableStateFlow<String?>(null)

    /** The latest reason her voice could not sound, or null while nothing has gone wrong since it last did. */
    val problem: StateFlow<String?> = state

    fun failed(why: String) {
        state.value = why
    }

    fun sounded() {
        state.value = null
    }

    const val NOT_IN_BUILD = "this build carries no voice for her"
    const val SWITCHED_OFF = "her voice is switched off, and nothing else speaks for her"
    fun couldNotLoad(why: String?) = "her voice could not load" + (why?.let { ": $it" } ?: "")
    const val LINE_UNREADABLE = "a line of hers had nothing her voice can read"
}
