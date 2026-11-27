package com.opendroid.ai.core.life

import com.opendroid.ai.core.life.OutingRules.Activity
import com.opendroid.ai.core.life.OutingRules.Event
import com.opendroid.ai.core.life.OutingRules.Rule
import com.opendroid.ai.core.life.OutingRules.Snapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stop-rule matrix of OWN_LIFE_PLAN §1.1, row by row, and the times it holds by. */
class OutingRulesTest {

    private val minute = 60_000L

    private fun row(event: Event) = Activity.entries.map { OutingRules.rule(event, it) }

    @Test
    fun `every row of the matrix`() {
        // Columns: outing, camera look, ears, lent screen, own screen.
        // His talk reaches her outing as something she hears: it goes on. The camera is called off (it would face him), 1.0.17: his talk and his touch no longer end her time on his screen.
        assertEquals(listOf(Rule.CONTINUE, Rule.CANCEL, Rule.KEEP_LISTENING, Rule.CONTINUE, Rule.CONTINUE), row(Event.HIS_TALK))
        assertEquals(listOf(Rule.END, Rule.CANCEL, Rule.NONE, Rule.END, Rule.END), row(Event.STOP))
        assertEquals(listOf(Rule.NONE, Rule.NONE, Rule.NONE, Rule.CONTINUE, Rule.CONTINUE), row(Event.HE_TOUCHES))
        assertEquals(listOf(Rule.CONTINUE, Rule.ABORT, Rule.CONTINUE, Rule.END, Rule.PAUSE), row(Event.SCREEN_OFF))
        assertEquals(listOf(Rule.CONTINUE, Rule.ABORT, Rule.PAUSE, Rule.END, Rule.END), row(Event.PHONE_CALL))
        assertEquals(listOf(Rule.END, Rule.REFUSE, Rule.CLOSE_AND_CLEAR, Rule.END, Rule.END), row(Event.ASLEEP))
        assertEquals(listOf(Rule.END_AT_NEXT_STEP, Rule.REFUSE, Rule.NONE, Rule.END, Rule.END), row(Event.CALLS_LOW))
        assertEquals(listOf(Rule.END, Rule.REFUSE, Rule.PAUSE, Rule.END, Rule.END), row(Event.POWER_LOW))
        assertEquals(listOf(Rule.END, Rule.CANCEL, Rule.CLOSE_AND_CLEAR, Rule.END, Rule.END_DESTROY_DISPLAY), row(Event.SWITCH_OFF))
        assertEquals(listOf(Rule.NONE, Rule.NONE, Rule.NONE, Rule.END_NEEDS_HIM, Rule.END_NEEDS_HIM), row(Event.GATE_SCREEN))
        assertEquals(listOf(Rule.END, Rule.NONE, Rule.NONE, Rule.END, Rule.END), row(Event.GUARD_REFUSALS))
    }

    @Test
    fun `the strongest rule wins when several events hold`() {
        assertEquals(Rule.END, OutingRules.decide(Activity.OUTING, setOf(Event.HIS_TALK, Event.STOP)))
        assertEquals(Rule.PAUSE, OutingRules.decide(Activity.EARS, setOf(Event.HIS_TALK, Event.PHONE_CALL)))
        assertEquals(Rule.CONTINUE, OutingRules.decide(Activity.OUTING, setOf(Event.SCREEN_OFF, Event.PHONE_CALL)))
        assertEquals(Rule.NONE, OutingRules.decide(Activity.OUTING, emptySet()))
    }

    @Test
    fun `a reading outing starts with the screen off but not while he talks, she sleeps or calls run low`() {
        assertTrue(OutingRules.mayStart(Activity.OUTING, setOf(Event.SCREEN_OFF)))
        // Whether she goes out while he talks is hers.
        assertTrue(OutingRules.mayStart(Activity.OUTING, setOf(Event.HIS_TALK)))
        assertFalse(OutingRules.mayStart(Activity.OUTING, setOf(Event.ASLEEP)))
        assertFalse(OutingRules.mayStart(Activity.OUTING, setOf(Event.CALLS_LOW)))
        assertFalse(OutingRules.mayStart(Activity.CAMERA_LOOK, setOf(Event.SCREEN_OFF)))
    }

    @Test
    fun `the phone's state becomes events, and an unreadable ledger counts as low`() {
        val calm = Snapshot(callsLeft = 50)
        assertEquals(emptySet<Event>(), calm.events())
        assertTrue(Event.CALLS_LOW in Snapshot(callsLeft = null).events())
        assertTrue(Event.CALLS_LOW in Snapshot(callsLeft = 9).events())
        assertFalse(Event.CALLS_LOW in Snapshot(callsLeft = 10).events())
        assertTrue(Event.POWER_LOW in Snapshot(callsLeft = 50, batteryPercent = 14, charging = false).events())
        assertFalse(Event.POWER_LOW in Snapshot(callsLeft = 50, batteryPercent = 14, charging = true).events())
        assertTrue(Event.POWER_LOW in Snapshot(callsLeft = 50, thermalStatus = OutingRules.THERMAL_SEVERE).events())
        assertTrue(Event.GUARD_REFUSALS in Snapshot(callsLeft = 50, guardRefusals = 3).events())
        assertFalse(Event.GUARD_REFUSALS in Snapshot(callsLeft = 50, guardRefusals = 2).events())
        // The ears keep their own battery bound: they pause under 20 %, charging or not.
        assertTrue(Event.POWER_LOW in Snapshot(callsLeft = 50, batteryPercent = 19, charging = true).earsEvents())
        assertFalse(Event.POWER_LOW in Snapshot(callsLeft = 50, batteryPercent = 25, thermalStatus = 0).earsEvents())
    }

    @Test
    fun `her own screen ends two minutes after his went off`() {
        assertFalse(OutingRules.ownScreenOffEnds(0, 119_999))
        assertTrue(OutingRules.ownScreenOffEnds(0, 120_000))
    }
}
