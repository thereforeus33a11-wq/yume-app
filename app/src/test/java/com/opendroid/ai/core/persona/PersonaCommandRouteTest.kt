package com.opendroid.ai.core.persona

import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A command she writes is free text, written with her notes about the owner in front of
 * her. Which model may read it in order to plan it follows from where the planner runs
 * and where she runs: what she wrote on a route nobody else can read is not handed to a
 * hosted planner that private mode keeps his details from.
 */
class PersonaCommandRouteTest {

    private val custom = "Custom OpenAI Compatible"

    /** The planner at a company that can read what it is sent. Her replies come from the same model unless set. */
    private val hostedPlanner = LLMConfig(
        activeProvider = custom,
        selectedModels = mapOf(custom to "some-plain-model"),
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1"),
        routePolicy = RoutePolicy.ANY
    )
    private val herOnHisNetwork = hostedPlanner.copy(personaChatProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")
    private val herEncrypted = hostedPlanner.copy(personaChatModel = "e2ee-some-model")

    private val notes = """
        he keeps bees and sells honey at the saturday market
        his sister can be reached on 555 010 4321
        i think he works too late
    """.trimIndent()

    private val ownWords = "text nene: where are you"
    private val fromHerNotes = "text nene: he keeps bees and sells honey at the saturday market"

    private fun route(config: LLMConfig, command: String = ownWords) =
        PersonaEngine.commandRouteFor(config, command, notes)

    @Test
    fun `a planner that may read his details anyway plans her command as it plans his`() {
        // Private mode off: nothing is held back from the hosted planner.
        assertEquals(CommandRoute.MAIN, route(hostedPlanner.copy(privateMode = false), fromHerNotes))
        assertEquals(CommandRoute.MAIN, route(herOnHisNetwork.copy(privateMode = false), fromHerNotes))
        // A planner on his own hardware or behind the encrypted exchange may see everything.
        val plannerAtHome = LLMConfig(activeProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434", privateMode = true)
        assertEquals(CommandRoute.MAIN, route(plannerAtHome, fromHerNotes))
        val plannerEncrypted = hostedPlanner.copy(selectedModels = mapOf(custom to "e2ee-some-model"), privateMode = true)
        assertEquals(CommandRoute.MAIN, route(plannerEncrypted, fromHerNotes))
    }

    @Test
    fun `what she wrote on a private route is planned there, not by a hosted planner his details are kept from`() {
        for (config in listOf(herOnHisNetwork, herEncrypted)) {
            // Whatever the command says: nothing looks into it, it simply does not go there.
            assertEquals(CommandRoute.HERS, route(config.copy(privateMode = true), ownWords))
            assertEquals(CommandRoute.HERS, route(config.copy(privateMode = true), fromHerNotes))
        }
    }

    @Test
    fun `with both on hosted routes a command that repeats her notes stays on the phone`() {
        val bothHosted = hostedPlanner.copy(privateMode = true)
        assertEquals(CommandRoute.KEPT, route(bothHosted, fromHerNotes))
        assertEquals(CommandRoute.KEPT, route(bothHosted, "call 5550104321"))
        // Her own words go on as before.
        assertEquals(CommandRoute.MAIN, route(bothHosted, ownWords))
        assertEquals(CommandRoute.MAIN, route(bothHosted, "flashlight on"))
    }

    @Test
    fun `with no notes there is nothing of hers to repeat`() {
        val bothHosted = hostedPlanner.copy(privateMode = true)
        assertEquals(CommandRoute.MAIN, PersonaEngine.commandRouteFor(bothHosted, fromHerNotes, ""))
    }
}
