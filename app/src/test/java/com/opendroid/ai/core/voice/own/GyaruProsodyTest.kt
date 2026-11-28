package com.opendroid.ai.core.voice.own

import org.junit.Assert.assertEquals
import org.junit.Test

class GyaruProsodyTest {

    @Test
    fun `confirmation tails rise`() {
        assertEquals("いいじゃん？", GyaruProsody.apply("いいじゃん"))
        assertEquals("いいじゃん？", GyaruProsody.apply("いいじゃん。"))
        assertEquals("ダサくない？", GyaruProsody.apply("ダサくない！"))
        assertEquals("むりでしょ？", GyaruProsody.apply("むりでしょ"))
    }

    @Test
    fun `soft tails are drawn out and still fall`() {
        assertEquals("まじねー。", GyaruProsody.apply("まじね。"))
        assertEquals("それだよねー", GyaruProsody.apply("それだよね"))
        assertEquals("ねー", GyaruProsody.apply("ねー"))
    }

    @Test
    fun `plain statements and questions are left as typed`() {
        assertEquals("ワテバー。", GyaruProsody.apply("ワテバー。"))
        assertEquals("まじ？", GyaruProsody.apply("まじ？"))
        assertEquals("", GyaruProsody.apply(""))
    }

    @Test
    fun `each sentence of a line is shaped on its own`() {
        assertEquals("いいじゃん？ワテバー。", GyaruProsody.apply("いいじゃん。ワテバー。"))
    }
}
