package com.opendroid.ai.actions

import android.content.Context
import android.content.ContextWrapper
import com.opendroid.ai.actions.base.ActionResult
import com.opendroid.ai.core.agent.ActionSchema
import com.opendroid.ai.data.models.BuildSwitchOffs
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Auto-reply is off in this build: nothing answers a message for him. Asking to switch it
 * on, off or the other way, for one app or for all, is refused with the plain line that
 * says so, and the planner is told not to offer it at all.
 */
class AutoReplyToggleActionTest {

    private val context: Context = ContextWrapper(null)

    @Test
    fun `every request to switch auto-reply is refused with the plain line`() = runBlocking {
        for (state in listOf("on", "off", "enabled", "disabled", null)) {
            for (app in listOf(null, "", "all", "whatsapp", "telegram", "discord", "sms", "email", "signal")) {
                val params = buildMap {
                    state?.let { put("state", it) }
                    app?.let { put("app", it) }
                }

                val result = dispatch(params)

                assertFalse("$params", result.success)
                assertTrue("$params", result is ActionResult.Failure)
                assertEquals("$params", BuildSwitchOffs.AUTO_REPLY_OFF, result.error)
            }
        }
    }

    @Test
    fun `the refusal says auto-reply is off and nothing answers messages for him`() {
        assertEquals("Auto-reply is off in this build. Nothing answers messages for you.", BuildSwitchOffs.AUTO_REPLY_OFF)
    }

    @Test
    fun `the action holds no setting it could change`() {
        // Nothing to switch: the handler is built from nothing and reads no settings.
        val constructors = AutoReplyToggleAction::class.java.declaredConstructors
        assertTrue(constructors.all { it.parameterCount == 0 })
    }

    @Test
    fun `the schema tells the planner auto-reply is off and not to plan it`() {
        val description = ActionSchema.getAction("AUTO_REPLY_TOGGLE")!!.description

        assertTrue(description, description.startsWith("Auto-reply is off in this build"))
        assertTrue(description, description.contains("nothing answers messages for the owner"))
        assertTrue(description, description.contains("Do not plan it"))
    }

    /** What [ActionDispatcher] does before it calls a handler: the schema's defaults, then the action. */
    private suspend fun dispatch(params: Map<String, String>): ActionResult {
        val (validation, enriched) = ActionSchema.validateParams("AUTO_REPLY_TOGGLE", params)
        assertEquals(ActionSchema.ValidationResult.Valid, validation)
        return AutoReplyToggleAction().execute(enriched.mapValues { it.value.toString() }, context)
    }
}
