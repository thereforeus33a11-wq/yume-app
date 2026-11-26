package com.opendroid.ai.core.service

import com.opendroid.ai.data.models.LLMConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The local MCP server let a program on the phone that held the app's token run any
 * action or shell command through it, with no approval prompt. It is off in this build,
 * and its code is gone, with the privileged shell (Shizuku, root or the app's own shell)
 * behind it: nothing can start a server that is not there, whatever its saved switch says.
 */
class McpServerOffTest {

    private val main = File("src/main/java/com/opendroid/ai")

    private fun sources() = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun `the service never starts a server, whatever the saved switch says`() {
        val service = File(main, "core/service/OpenDroidService.kt").readText()
        assertFalse(service.contains("mcpServer"))
        assertFalse(service.contains("McpServer"))
        assertFalse(service.contains("mcpServerEnabled"))
        // The switch still reads off on a phone that never saved it.
        assertFalse(LLMConfig().mcpServerEnabled)
    }

    @Test
    fun `the server and the privileged shell behind it are gone from the app`() {
        val gone = listOf(
            "McpServer", "McpConfigStore", "McpConnectionPool", "McpHttpRequestReader",
            "PersistentTerminalManager", "PrivilegedCommandExecutor"
        )
        for (name in gone) {
            assertTrue(name, sources().none { it.name == "$name.kt" })
            val loaded = runCatching { Class.forName("com.opendroid.ai.core.service.$name") }.isSuccess
            assertFalse(name, loaded)
        }
        assertEquals(emptyList<String>(), sources().filter { it.name.startsWith("Mcp") }.map { it.name })
        assertTrue(sources().none { it.readText().contains("rikka.shizuku") })
        assertTrue(sources().none { it.readText().contains("run_privileged_command") })
    }

    @Test
    fun `the APK no longer offers itself to Shizuku`() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse(manifest.contains("rikka.shizuku.ShizukuProvider"))
        assertFalse(manifest.contains("moe.shizuku.manager.permission.API_V23"))
        val build = File("build.gradle").readText()
        assertFalse(build.contains("dev.rikka.shizuku"))
    }

    @Test
    fun `Settings never asks him to redo an MCP setup that nothing could pair with`() {
        for (path in listOf("ui/screens/SettingsScreen.kt", "ui/viewmodel/SettingsViewModel.kt", "ui/screens/PersonaSettingsCards.kt")) {
            val settings = File(main, path).readText()
            assertFalse(path, settings.contains("pair your MCP client"))
            assertFalse(path, settings.contains("MCP SETUP MUST BE REDONE"))
            assertFalse(path, settings.contains("Reset MCP setup"))
            assertFalse(path, settings.contains("mcpConfig"))
        }
    }
}
