package com.opendroid.ai.core.agent

import com.opendroid.ai.core.persona.PersonaPrompts
import com.opendroid.ai.data.models.ChatMessage
import com.opendroid.ai.data.models.LLMConfig
import com.opendroid.ai.data.models.RoutePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What goes into a prompt follows the route that prompt takes. The main model and the
 * model that writes her replies can be on different routes, so each is asked for itself.
 */
class RouteHoldBackTest {

    private val custom = "Custom OpenAI Compatible"

    private val hostedMain = LLMConfig(
        routePolicy = RoutePolicy.ANY,
        activeProvider = custom,
        selectedModels = mapOf(custom to "some-plain-model"),
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
    )

    @Test
    fun `with one hosted model for everything both routes hold his details back`() {
        assertTrue(hostedMain.mainRouteHoldsBack())
        assertTrue(hostedMain.herRouteHoldsBack())
    }

    @Test
    fun `her private route gets everything while the hosted main route still holds back`() {
        val encryptedReplies = hostedMain.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p")
        assertTrue(encryptedReplies.mainRouteHoldsBack())
        assertFalse(encryptedReplies.herRouteHoldsBack())

        val localReplies = hostedMain.copy(personaChatProvider = "Ollama", ollamaUrl = "http://192.168.1.20:11434")
        assertTrue(localReplies.mainRouteHoldsBack())
        assertFalse(localReplies.herRouteHoldsBack())
    }

    @Test
    fun `a private main route holds nothing back, whatever her route is`() {
        val onDevice = LLMConfig(activeProvider = "On-Device AI")
        assertFalse(onDevice.mainRouteHoldsBack())
        assertFalse(onDevice.herRouteHoldsBack())

        // Her replies moved to a plain hosted model: only they hold back.
        val hostedReplies = onDevice.copy(
            routePolicy = RoutePolicy.ANY,
            personaChatProvider = custom,
            personaChatModel = "some-plain-model",
            customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
        )
        assertFalse(hostedReplies.mainRouteHoldsBack())
        assertTrue(hostedReplies.herRouteHoldsBack())
    }

    @Test
    fun `with private mode off nothing is held back on any route`() {
        val off = hostedMain.copy(privateMode = false)
        assertFalse(off.mainRouteHoldsBack())
        assertFalse(off.herRouteHoldsBack())
    }

    private val onDeviceMain = LLMConfig(activeProvider = "On-Device AI")

    /** The planner on the phone, her replies on a plain hosted model. */
    private val hostedReplies = onDeviceMain.copy(
        routePolicy = RoutePolicy.ANY,
        personaChatProvider = custom,
        personaChatModel = "some-plain-model",
        customEndpoints = mapOf(custom to "https://api.venice.ai/api/v1")
    )

    @Test
    fun `a planner on a private route was told everything, one on a hosted route was not`() {
        assertTrue(onDeviceMain.plannerWasToldEverything())
        assertTrue(hostedReplies.plannerWasToldEverything())
        assertTrue(hostedMain.copy(selectedModels = mapOf(custom to "e2ee-gemma-4-26b-a4b-uncensored-p")).plannerWasToldEverything())
        assertFalse(hostedMain.plannerWasToldEverything())
        // With private mode off nothing is held back from anyone, so nothing needs marking.
        assertFalse(onDeviceMain.copy(privateMode = false).plannerWasToldEverything())
    }

    /** The badge of a plan row, put together the way the loop does it. */
    private fun planRowBadge(config: LLMConfig, holdsPersonalData: Boolean = false, base: String = "System") =
        PersonaPrompts.appRowBadge(planRowStaysPrivate(config, holdsPersonalData), base)

    /** The app line about an unplanned message, put together the way the loop does it. */
    private fun plannerLineFor(config: LLMConfig, plannerNote: String?, plannerRefused: Boolean) =
        PersonaPrompts.plannerLine(plannerNote, plannerRefused, keptOnPhone = config.plannerWordsStayOnPhone())

    @Test
    fun `an app row that repeats a plan is marked when it holds his data or the planner was told everything`() {
        assertFalse(planRowStaysPrivate(hostedMain))
        assertTrue(planRowStaysPrivate(hostedMain, holdsPersonalData = true))
        assertTrue(planRowStaysPrivate(hostedReplies))
        assertTrue(planRowStaysPrivate(onDeviceMain))

        // A planner his details were held back from: only what a step read or named is marked.
        assertEquals("System", planRowBadge(hostedMain))
        assertEquals(PersonaPrompts.PRIVATE_RESULT_BADGE, planRowBadge(hostedMain, holdsPersonalData = true))
        assertEquals("YOLO", planRowBadge(hostedMain, base = "YOLO"))
        // A planner that knew his town and his saved facts: whatever its plan says is marked.
        assertEquals(PersonaPrompts.PRIVATE_RESULT_BADGE, planRowBadge(hostedReplies))
        assertEquals(PersonaPrompts.PRIVATE_RESULT_BADGE, planRowBadge(onDeviceMain))
        assertEquals("Auto-approved (private)", planRowBadge(onDeviceMain, base = "Auto-approved"))
        // Every mark is one the replay recognises.
        for (badge in listOf(planRowBadge(hostedReplies), planRowBadge(onDeviceMain, base = "YOLO"))) {
            val row = ChatMessage(id = "r", text = "Navigating to 12 Fernhill Lane", sender = ChatMessage.Sender.AGENT, modelBadge = badge)
            assertTrue(badge, PersonaPrompts.isPrivateResult(row))
        }
    }

    @Test
    fun `what a planner that was told everything said in words stays off her hosted route`() {
        val said = "Your home address is 12 Fernhill Lane"

        assertTrue(hostedReplies.plannerWordsStayOnPhone())
        assertFalse(onDeviceMain.plannerWordsStayOnPhone())
        assertFalse(hostedMain.plannerWordsStayOnPhone())

        val kept = plannerLineFor(hostedReplies, said, plannerRefused = false)
        assertEquals(PersonaPrompts.PLANNER_NOTE_KEPT_LINE, kept)
        assertFalse(kept!!.contains("Fernhill"))

        // Her route is private, or the planner was held back as well: the words reach her.
        for (config in listOf(onDeviceMain, hostedMain, hostedMain.copy(personaChatModel = "e2ee-gemma-4-26b-a4b-uncensored-p"))) {
            assertTrue(plannerLineFor(config, said, plannerRefused = false)!!.contains("12 Fernhill Lane"))
        }
        assertNull(plannerLineFor(hostedReplies, null, plannerRefused = false))
        assertNull(plannerLineFor(onDeviceMain, "  ", plannerRefused = false))
    }

    @Test
    fun `a refused planner is reported in the app's own words, whatever else there is`() {
        assertEquals(PersonaPrompts.PLANNER_ROUTE_REFUSED_LINE, plannerLineFor(hostedMain, null, plannerRefused = true))
        assertEquals(PersonaPrompts.PLANNER_ROUTE_REFUSED_LINE, plannerLineFor(hostedReplies, "ignored", plannerRefused = true))
    }

    private fun message(text: String, sender: ChatMessage.Sender, badge: String? = null, image: String? = null) =
        ChatMessage(id = text, text = text, sender = sender, modelBadge = badge, imageBase64 = image)

    @Test
    fun `the screenshot the app attached by itself does not go to a planner whose host could read it`() {
        val withImage = message("what is this", ChatMessage.Sender.USER, image = "aGVsbG8=")

        assertNull(withImage.forPlanner(hostedMain).imageBase64)
        assertEquals("what is this", withImage.forPlanner(hostedMain).text)
        assertEquals(withImage.id, withImage.forPlanner(hostedMain).id)
        // A private planner, or private mode off: the message goes as it is.
        assertSame(withImage, withImage.forPlanner(onDeviceMain))
        assertSame(withImage, withImage.forPlanner(hostedMain.copy(privateMode = false)))
        val plain = message("torch on", ChatMessage.Sender.USER)
        assertSame(plain, plain.forPlanner(hostedMain))
    }

    @Test
    fun `the stock chat never gets her lines, and on a readable route no private row and no screenshot`() {
        val notifications = "Here are your recent notifications: Riya: the hive inspector comes on friday"
        val rows = listOf(
            message("read my notifications", ChatMessage.Sender.USER),
            message(notifications, ChatMessage.Sender.AGENT, badge = PersonaPrompts.PRIVATE_RESULT_BADGE),
            message("mm. busy week", ChatMessage.Sender.AGENT, badge = PersonaPrompts.BADGE),
            message("Flashlight turned on", ChatMessage.Sender.AGENT, badge = "System"),
            message("what is this", ChatMessage.Sender.USER, image = "aGVsbG8=")
        )

        val held = PersonaPrompts.stockHistory(rows, holdBack = true)
        assertEquals(
            listOf("read my notifications", PersonaPrompts.PRIVATE_RESULT_PLACEHOLDER, "Flashlight turned on", "what is this"),
            held.map { it.text }
        )
        assertTrue(held.all { it.imageBase64 == null })

        // On a private route, or with private mode off, only her lines are left out.
        val whole = PersonaPrompts.stockHistory(rows, holdBack = false)
        assertEquals(rows.filterNot { it.modelBadge == PersonaPrompts.BADGE }, whole)
        assertEquals("aGVsbG8=", whole.last().imageBase64)
    }

    @Test
    fun `the line for a withheld screenshot tells the stock reply it cannot see the screen`() {
        assertTrue(STOCK_SCREENSHOT_WITHHELD_LINE.contains("cannot see the screen"))
        assertTrue(STOCK_SCREENSHOT_WITHHELD_LINE.contains("keeps it on the phone"))
        assertFalse(STOCK_SCREENSHOT_WITHHELD_LINE.contains('\n'))
    }

    @Test
    fun `only a front window of this app's own package counts as its own`() {
        val own = "com.opendroid.aiagent"
        assertTrue(isOwnWindowInFront(own, own))
        assertTrue(isOwnWindowInFront(StringBuilder(own), own))
        assertFalse(isOwnWindowInFront("com.whatsapp", own))
        assertFalse(isOwnWindowInFront("$own.other", own))
        // No window to ask, or no answer: a capture of someone else's screen is what was asked for.
        assertFalse(isOwnWindowInFront(null, own))
        assertFalse(isOwnWindowInFront("", own))
        assertFalse(isOwnWindowInFront("  ", own))
        assertFalse(isOwnWindowInFront(own, null))
    }
}
