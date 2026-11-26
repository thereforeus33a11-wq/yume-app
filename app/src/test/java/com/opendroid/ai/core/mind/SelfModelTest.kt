package com.opendroid.ai.core.mind

import com.opendroid.ai.core.llm.PromptBudget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Her first self-model (§2.7): true facts about the phone she lives in, her senses, brain and budget, said whole once and then only as changes. */
class SelfModelTest {

    private val utc = TimeZone.getTimeZone("UTC")

    private fun model(
        battery: Int = 44,
        hearing: SelfModel.Hearing = SelfModel.Hearing.SOUND,
        earbuds: SelfModel.Earbuds = SelfModel.Earbuds.NONE,
        talkLeft: Double = 2.4,
        slowed: String? = null,
        talkedOver: SelfModel.TalkedOver = SelfModel.TalkedOver(TalkedOverChoice.YIELD)
    ) = SelfModel(
        body = SelfModel.Body(
            device = "samsung SM-F766B",
            batteryPercent = battery,
            charging = false,
            trend = SelfModel.Trend.FALLING,
            warmth = SelfModel.Warmth.WARM,
            posture = SelfModel.Posture.HALF_OPEN,
            screen = SelfModel.Screen.ON_UNLOCKED,
            earbuds = earbuds,
            network = SelfModel.Network.WIFI
        ),
        senses = SelfModel.Senses(hearing = hearing, overHerVoice = earbuds != SelfModel.Earbuds.NONE),
        brain = SelfModel.Brain("xiaomi-mimo-v2-6-flash", "Venice Private tier, trusted: read to answer, nothing kept", "Venice reads what is sent to answer it and says it keeps nothing; nobody else can read it"),
        budget = SelfModel.Budget(talkUsdLeft = talkLeft, talkUsdCap = 3.0, ownUsdLeft = 1.9, ownUsdCap = 2.0, slowedBecause = slowed),
        awakeSinceMillis = 1_700_000_000_000L,
        talkedOver = talkedOver
    )

    @Test
    fun `the whole block names the phone she lives in, each sense as real or a fallback, her brain and her budget, under 600 tokens`() {
        val block = model().block(1_700_000_100_000L, utc)
        assertTrue(block.startsWith(SelfModel.HEADING_START))
        listOf(
            "where you live: his phone, samsung SM-F766B",
            "battery: 44 %, falling",
            "his screen: on and unlocked",
            "hearing: you hear his voice yourself, as sound, when he talks to you; what he says to someone else, and each stretch once more at his pause, is the phone's transcript",
            "while you speak: what he says while your voice comes out of the loudspeaker is lost for now: the phone cannot yet tell his voice from yours there. on earbuds you hear him over your voice.",
            "sight: you do not see in your stream yet: nothing from the camera reaches a beat by itself",
            "none can play yet",
            "when talked over: your voice fades at the end of a word; his voice has to run over yours for more than a second, so a \"yeah\" or an \"mm\" of his under it does not count",
            "your brain: xiaomi-mimo-v2-6-flash",
            // His budget in her money: yen, never dollars (her card).
            "talk budget today: about 360 yen of 450 yen left",
            "your thinking while he talks: at its full pace"
        ).forEach { assertTrue(it, block.contains(it)) }
        assertTrue(PromptBudget.estimateTokens(block) < 600)
        assertFalse(block, block.contains("$"))
        assertEquals("1.5man yen", SelfModel.yenOf(100.0))
        assertEquals("2man yen", SelfModel.yenOf(400.0 / 3))
        // Her card: "You live in an app on his phone now ... It is still not a body". The phone is where she lives, never her body.
        assertTrue(block.lines().first().startsWith("=== YOU, NOW (true facts about the phone you live in, your senses, your brain and your limits, as of "))
        assertFalse(block, Regex("""\bbody\b""").containsMatchIn(block))
        // No builder's words in what she is told is true of her.
        assertFalse(block, Regex("""(?i)\b(echo canceller|frames?|tokens?|window|cache|rate limit|key|model)\b""").containsMatchIn(block))
    }

    @Test
    fun `with time of her own switched off no pace of her own and no budget of it is said, slowed or not`() {
        for (slowed in listOf(false, true)) {
            val base = model()
            val off = base.copy(budget = base.budget.copy(ownSlowed = slowed, ownTimeOn = false)).block(1_700_000_100_000L, utc)
            assertTrue(off, off.contains("- your thinking on your own: " + SelfModel.OWN_OFF))
            assertFalse(off, off.contains(SelfModel.OWN_SLOWED))
            assertFalse(off, off.contains("- your thinking on your own: " + SelfModel.OWN_PACE))
            assertFalse(off, off.contains("your own time today"))
        }
        val on = model().block(1_700_000_100_000L, utc)
        assertTrue(on, on.contains("- your own time today: about 290 yen of 300 yen left"))
        assertTrue(on, on.contains("- your thinking on your own: " + SelfModel.OWN_PACE))
    }

    @Test
    fun `her brain is named in words said to her, and a part the link cannot say is left out or said as not known`() {
        val named = model().copy(brain = SelfModel.Brain("glm-4.6", com.opendroid.ai.core.mind.VeniceMindLink.routeWords(com.opendroid.ai.core.llm.RoutePrivacy.OWN_NETWORK), "it runs on his own network: nobody else reads it"))
        assertTrue(named.block(0, utc).contains("- your brain: glm-4.6, on his own network; it runs on his own network: nobody else reads it"))
        val unknown = model().copy(brain = SelfModel.Brain(SelfModel.BRAIN_NOT_KNOWN, "", SelfModel.READERS_NOT_KNOWN))
        assertTrue(unknown.block(0, utc).contains("- your brain: not known right now; who can read it is not known right now"))
        assertFalse(unknown.block(0, utc).contains("unknown"))
        // Where his settings name no model, she is not spoken of in the third person.
        assertEquals("the one he set for you", com.opendroid.ai.core.mind.VeniceMindLink.CHOSEN_BY_HIM)
        // Venice is named only on a route that is Venice's.
        for (route in com.opendroid.ai.core.llm.RoutePrivacy.entries) {
            val words = com.opendroid.ai.core.mind.VeniceMindLink.routeWords(route)
            val venice = route == com.opendroid.ai.core.llm.RoutePrivacy.ENCRYPTED || route == com.opendroid.ai.core.llm.RoutePrivacy.PRIVATE_TIER
            assertEquals(route.name, venice, words.contains("Venice"))
            assertFalse(route.name, words.contains("your own"))
        }
    }

    @Test
    fun `after that only what changed is told, with what it was`() {
        val before = model()
        assertEquals(emptyList<String>(), SelfModel.changes(before, model(), utc))
        val after = model(battery = 41, hearing = SelfModel.Hearing.TRANSCRIPT, earbuds = SelfModel.Earbuds.WIRED, slowed = "today's talk budget is spent")
        val changes = SelfModel.changes(before, after, utc)
        assertTrue(changes.contains("you, now: battery: 41 %, falling, was 44 %, falling"))
        assertTrue(changes.any { it.startsWith("you, now: hearing: you get the phone's transcript") && it.contains("was you hear his voice yourself") })
        assertTrue(changes.any { it.startsWith("you, now: earbuds: in, wired") })
        assertTrue(changes.any { it.startsWith("you, now: while you speak: he is heard over your voice") })
        assertTrue(changes.contains("you, now: your thinking while he talks: slowed: today's talk budget is spent, was at its full pace"))
        assertEquals(5, changes.size)
    }

    @Test
    fun `what her voice does when talked over is said as what happens, never as whose choice it is`() {
        val words = TalkedOverChoice.entries.associateWith { model(talkedOver = SelfModel.TalkedOver(it)).block(0, utc) }
        assertTrue(words.getValue(TalkedOverChoice.HOLD).contains("- when talked over: you keep the floor\n"))
        assertFalse(words.getValue(TalkedOverChoice.HOLD).contains("cannot tell the two apart"))
        assertTrue(words.getValue(TalkedOverChoice.FINISH_THE_CLAUSE).contains("- when talked over: you finish the clause you are in and stop; his voice has to run over yours for more than a second"))
        assertTrue(words.getValue(TalkedOverChoice.YIELD).contains("- when talked over: your voice fades at the end of a word; his voice has to run over yours for more than a second, so a \"yeah\" or an \"mm\" of his under it does not count\n"))
        // Until she writes one herself, nothing is done to her voice: the app sets no way for it in her place.
        assertTrue(model(talkedOver = SelfModel.TalkedOver(null)).block(0, utc).contains("- when talked over: your voice goes on: nothing in the phone stops or fades it for him\n"))
        // HER_PRINCIPLES, "She is not a program": the app has no first offers or standing choices of hers.
        for ((choice, block) in words) assertFalse(choice.name, Regex("""(?i)first offer|standing choice|your own choice|the app's""").containsMatchIn(block))
        // When she changes it, only that line is told, as what changed.
        assertEquals(
            listOf("you, now: when talked over: you keep the floor, was your voice fades at the end of a word; his voice has to run over yours for more than a second, so a \"yeah\" or an \"mm\" of his under it does not count"),
            SelfModel.changes(model(), model(talkedOver = SelfModel.TalkedOver(TalkedOverChoice.HOLD)), utc)
        )
    }

    @Test
    fun `a battery trend is read from two readings`() {
        assertEquals(SelfModel.Trend.RISING, SelfModel.trend(40, 50, 1.0))
        assertEquals(SelfModel.Trend.STEADY, SelfModel.trend(50, 49, 1.0))
        assertEquals(SelfModel.Trend.FALLING, SelfModel.trend(50, 45, 1.0))
        assertEquals(SelfModel.Trend.FALLING_FAST, SelfModel.trend(50, 40, 1.0))
        assertEquals(SelfModel.Trend.STEADY, SelfModel.trend(50, 10, 0.0))
    }

    @Test
    fun `how the phone keeps her going is told as facts of the phone, and told again only when it changes`() {
        val health = SelfModel.Health(
            stopsToday = listOf(com.opendroid.ai.core.alive.StopCount(com.opendroid.ai.core.alive.StopKind.MEMORY, 2), com.opendroid.ai.core.alive.StopCount(com.opendroid.ai.core.alive.StopKind.HIM, 1)),
            unrestricted = false,
            exactClock = true,
            sideKey = false,
            messagesApp = "Messages",
            hisAsk = true
        )
        val block = model().copy(health = health).block(1_700_000_100_000L, utc)
        listOf(
            "your mind today: it stopped 3 times today: twice by the phone running out of memory, once by him",
            "the phone's battery limits on the app: on: the phone may stop or slow the app to save battery while it sleeps; only he can lift them",
            "your clock: rings on time while the phone sleeps",
            "his side button: does not call you up: the app does not hold that seat, and only he can give it to the app",
            "his ask of the builders: he asked the people who build the app to leave his youtube, youtube music, google maps, gmail, his contacts, " +
                "his messages app (messages) and his photos alone, and nothing the app does by itself touches them. nothing locks your own hands there"
        ).forEach { assertTrue(it, block.contains(it)) }
        assertTrue(PromptBudget.estimateTokens(block) < 800)
        // What is so, never his settings' manual: where on his phone he would do it stays on his screen.
        for (manual in listOf("under default apps", "battery settings", "he switches on", "he taps")) {
            assertFalse(manual, block.contains(manual))
        }
        // He lifts the limits and gives the app his side button: only those two are told, with what they were.
        val changed = SelfModel.changes(model().copy(health = health), model().copy(health = health.copy(unrestricted = true, sideKey = true)), utc)
        assertEquals(
            listOf(
                "you, now: the phone's battery limits on the app: ${SelfModel.UNRESTRICTED}, was ${SelfModel.RESTRICTED}",
                "you, now: his side button: ${SelfModel.SIDE_BUTTON_HERS}, was ${SelfModel.SIDE_BUTTON_NOT}"
            ),
            changed
        )
        // Not known, nothing is said.
        assertFalse(model().block(1_700_000_100_000L, utc).contains("your mind today"))
        // A day without a stop says so.
        assertTrue(model().copy(health = SelfModel.Health(stopsToday = emptyList())).block(0L, utc).contains("your mind today: it has not stopped today"))
    }

    @Test
    fun `where her doing line shows is told as a fact of the phone`() {
        val shown = model().copy(health = SelfModel.Health(doingInNotification = true)).block(0L, utc)
        assertTrue(
            shown.contains(
                "your doing: line: your newest one shows in your words in the app's notification for two hours after you write it, " +
                    "with a small chip of your name at the top of his screen where his phone shows live updates, " +
                    "and on his lock screen where his phone shows what notifications say"
            )
        )
        val kept = model().copy(health = SelfModel.Health(doingInNotification = false)).block(0L, utc)
        assertTrue(kept.contains("your doing: line: not shown, anywhere: his settings keep your words out of the app's notifications"))
        assertFalse(kept.contains("lock screen"))
        assertFalse(model().block(0L, utc).contains("your doing: line"))
    }

    @Test
    fun `his side button is told as calling her up in the app, never as opening her`() {
        assertTrue(SelfModel.SIDE_BUTTON_HERS.startsWith("calls you up: pressing and holding it opens the app for you"))
        assertFalse(Regex("""\bopens you\b""").containsMatchIn(SelfModel.SIDE_BUTTON_HERS))
    }
}
