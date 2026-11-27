package com.opendroid.ai.core.voice

import org.junit.Assert.assertFalse
import org.junit.Test

class SystemVoiceTest {
    @Test
    fun `the phone's own speech engine is never allowed to speak for her`() {
        assertFalse(SystemVoice.allowed)
    }
}
