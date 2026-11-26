package com.opendroid.ai.core.voice

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenMicrophonesTest {

    @After
    fun tearDown() {
        OpenMicrophones.forgetAll()
    }

    @Test
    fun `the microphone is open for as long as any one recogniser is listening`() {
        val service = Any()
        val chatScreen = Any()
        assertFalse(OpenMicrophones.open.value)

        OpenMicrophones.opened(service)
        OpenMicrophones.opened(chatScreen)
        assertTrue(OpenMicrophones.open.value)

        OpenMicrophones.closed(service)
        assertTrue("the chat screen is still listening", OpenMicrophones.open.value)
        OpenMicrophones.closed(chatScreen)
        assertFalse(OpenMicrophones.open.value)
    }

    @Test
    fun `saying twice that one recogniser listens is not two recognisers`() {
        val recogniser = Any()
        OpenMicrophones.opened(recogniser)
        OpenMicrophones.opened(recogniser)

        OpenMicrophones.closed(recogniser)
        assertFalse(OpenMicrophones.open.value)
        // And one that was never listening closes nothing that is.
        OpenMicrophones.opened(recogniser)
        OpenMicrophones.closed(Any())
        assertTrue(OpenMicrophones.open.value)
    }

    @Test
    fun `a listen that never reported its end can be forgotten`() {
        OpenMicrophones.opened(Any())
        OpenMicrophones.opened(Any())

        OpenMicrophones.forgetAll()

        assertFalse(OpenMicrophones.open.value)
    }
}
