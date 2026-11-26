package com.opendroid.ai.core.life.phone

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HisScreenWatchTest {

    private fun screen(pkg: String, vararg texts: String, password: Boolean = false) =
        Screen(pkg, 1080, 2520, texts.mapIndexed { i, t -> ScreenNode(text = t, bounds = Box(0, 200 + i * 100, 1080, 290 + i * 100), password = password) })

    @Test
    fun `1_0_16 - a glance at his screen now and then, only when it changed, never a password, his gates or her own app`() {
        val watch = HisScreenWatch("com.opendroid.aiagent.yume")
        val t = 1_000_000L
        val line = watch.glance(screen("com.twitter.android", "For you", "nene: kabukicho at 3am"), "X", t)
        assertNotNull(line)
        assertTrue(line!!.startsWith("his screen, while he uses his phone: he is in X."))
        assertTrue(line.contains("nene: kabukicho at 3am"))
        // The same screen, or too soon: nothing.
        assertNull(watch.glance(screen("com.twitter.android", "For you", "nene: kabukicho at 3am"), "X", t + HisScreenWatch.GAP_MILLIS + 1))
        assertNull(watch.glance(screen("com.twitter.android", "Settings", "Display"), "X", t + 10_000))
        // Another app, after its shorter gap.
        assertNotNull(watch.glance(screen("com.google.android.youtube", "Home", "cat video"), "YouTube", t + HisScreenWatch.NEW_APP_GAP_MILLIS + 1))
        // Not told: her own app, a password, a permission screen.
        val fresh = HisScreenWatch("com.opendroid.aiagent.yume")
        assertNull(fresh.glance(screen("com.opendroid.aiagent.yume", "hi"), "Yume", t))
        assertNull(fresh.glance(screen("com.example", "secret", password = true), "Example", t))
        assertNull(fresh.glance(screen("com.android.permissioncontroller", "Allow camera?"), "Permissions", t))
    }
}
