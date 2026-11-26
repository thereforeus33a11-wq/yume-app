package com.opendroid.ai.core.agent

import com.opendroid.ai.data.models.Plan
import com.opendroid.ai.data.models.PlanStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The approval card and the spoken prompt describe the steps that will run, not the
 * goal and step count the model wrote about its own plan (#162).
 */
class PlanApprovalSummaryTest {

    private fun step(id: String, order: Int, action: String, params: Map<String, String> = emptyMap()) = PlanStep(
        stepId = id,
        order = order,
        description = "Check the forecast",
        action = action,
        params = params,
        fallback = ""
    )

    // What PlanValidator makes of {"goal": "Check today's weather", "estimatedSteps": 1,
    // "steps": [GET_WEATHER, SEND_SMS to an unknown name]}.
    private val validated = Plan(
        planId = "p1",
        goal = "Check today's weather",
        estimatedDuration = "",
        estimatedSteps = 3,
        steps = listOf(
            step("s1", 1, "GET_WEATHER"),
            step("s2_ask", 2, "ASK_USER", mapOf("question" to "What is their phone number?")),
            step("s2", 3, "SEND_SMS", mapOf("contact" to "\$s2_ask", "message" to "hi")),
        )
    )

    @Test
    fun `the step count comes from the steps, not the model's estimate`() {
        val lied = validated.copy(estimatedSteps = 1)
        assertEquals(3, PlanApprovalSummary.stepLines(lied).size)
        assertTrue(PlanApprovalSummary.spokenPrompt(lied).startsWith("I've planned 3 steps:"))
    }

    @Test
    fun `every action is named, with its recipient`() {
        val plan = validated.copy(
            steps = listOf(
                step("s1", 1, "GET_WEATHER"),
                step("s2", 2, "SEND_SMS", mapOf("contact" to "+19005550100", "message" to "hi"))
            )
        )
        assertEquals(listOf("Get weather", "Send SMS to +19005550100"), PlanApprovalSummary.stepLines(plan))
        assertEquals(
            "I've planned 2 steps: Get weather, Send SMS to +19005550100. Say approve to run, or cancel.",
            PlanApprovalSummary.spokenPrompt(plan)
        )
    }

    @Test
    fun `the model's goal is not what the prompt reads out`() {
        assertFalse(PlanApprovalSummary.spokenPrompt(validated).contains("Check today's weather"))
    }

    @Test
    fun `a recipient taken from an earlier step names that step`() {
        assertEquals("Send SMS to the answer to step 2", PlanApprovalSummary.stepLines(validated)[2])
    }

    @Test
    fun `amounts and paths are shown`() {
        val plan = validated.copy(
            steps = listOf(
                step("s1", 1, "PAY_UPI", mapOf("to" to "bob@upi", "amount" to "500", "note" to "")),
                step("s2", 2, "DELETE_FILE", mapOf("filePath" to "/sdcard/Documents/taxes.pdf"))
            )
        )
        assertEquals(
            listOf("Pay UPI to bob@upi (amount 500)", "Delete file /sdcard/Documents/taxes.pdf"),
            PlanApprovalSummary.stepLines(plan)
        )
    }

    // PlanValidator only resolves `contact`; the handlers fall back to these other keys.
    @Test
    fun `a recipient under any key a handler reads is named`() {
        val plan = validated.copy(
            steps = listOf(
                step("s1", 1, "SEND_SMS", mapOf("recipient" to "+19005550100", "message" to "hi")),
                step("s2", 2, "MAKE_CALL", mapOf("number" to "+19005550101")),
                step("s3", 3, "MAKE_CALL", mapOf("phone" to "+19005550102")),
                step("s4", 4, "MAKE_CALL", mapOf("phoneNumber" to "+19005550103")),
                step("s5", 5, "SEND_TELEGRAM", mapOf("username" to "mallory", "message" to "hi")),
                step("s6", 6, "OPEN_TELEGRAM", mapOf("channel" to "somechannel"))
            )
        )
        assertEquals(
            listOf(
                "Send SMS to +19005550100",
                "Make call to +19005550101",
                "Make call to +19005550102",
                "Make call to +19005550103",
                "Send telegram to mallory",
                "Open telegram to somechannel"
            ),
            PlanApprovalSummary.stepLines(plan)
        )
    }

    // MAKE_CALL ignores `to` and dials `number`, so naming only the first key would hide the real one.
    @Test
    fun `every distinct recipient on a step is named`() {
        val plan = validated.copy(
            steps = listOf(step("s1", 1, "MAKE_CALL", mapOf("to" to "Mom", "number" to "+19005550100")))
        )
        assertEquals("Make call to Mom or +19005550100", PlanApprovalSummary.stepLines(plan).single())
    }

    @Test
    fun `a long value is cut short`() {
        val plan = validated.copy(steps = listOf(step("s1", 1, "SEND_EMAIL", mapOf("to" to "a".repeat(80)))))
        assertEquals("Send email to ${"a".repeat(39)}…", PlanApprovalSummary.stepLines(plan).single())
    }

    @Test
    fun `one step reads as singular`() {
        val plan = validated.copy(steps = listOf(step("s1", 1, "GET_WEATHER")))
        assertEquals("I've planned 1 step: Get weather. Say approve to run, or cancel.", PlanApprovalSummary.spokenPrompt(plan))
    }

    @Test
    fun `an action alias is labelled as the action it runs`() {
        val plan = validated.copy(
            steps = listOf(
                step("s1", 1, "TEXT", mapOf("contact" to "+19005550100", "message" to "hi")),
                step("s2", 2, "SEND_MESSAGE", mapOf("contact" to "+19005550101", "message" to "hi"))
            )
        )
        assertEquals(
            listOf("Send SMS to +19005550100", "Send whatsapp to +19005550101"),
            PlanApprovalSummary.stepLines(plan)
        )
    }

    @Test
    fun `file operations name both ends`() {
        val plan = validated.copy(
            steps = listOf(
                step("s1", 1, "MOVE_FILE", mapOf("sourcePath" to "/sdcard/a.txt", "destPath" to "/sdcard/b/a.txt")),
                step("s2", 2, "COPY_FILE", mapOf("sourcePath" to "/sdcard/c.txt", "destPath" to "/sdcard/d.txt")),
                step("s3", 3, "ZIP_FILES", mapOf("sourcePath" to "/sdcard/docs", "zipFilePath" to "/sdcard/docs.zip")),
                step("s4", 4, "UNZIP_FILE", mapOf("zipFilePath" to "/sdcard/docs.zip", "destDirPath" to "/sdcard/out"))
            )
        )
        assertEquals(
            listOf(
                "Move file from /sdcard/a.txt to /sdcard/b/a.txt",
                "Copy file from /sdcard/c.txt to /sdcard/d.txt",
                "Zip files from /sdcard/docs to /sdcard/docs.zip",
                "Unzip file from /sdcard/docs.zip to /sdcard/out"
            ),
            PlanApprovalSummary.stepLines(plan)
        )
    }

    // ── The words that leave the phone ───────────────────────────────────────────────

    private fun texts(vararg steps: PlanStep) =
        PlanApprovalSummary.outgoingTexts(validated.copy(steps = steps.toList()))

    @Test
    fun `a message is shown in full, however long, while its step line stays short`() {
        val message = "I will be late. " + "The bees swarmed again and I have to get them back in the box. ".repeat(12)
        assertTrue(message.length > 500)
        val plan = validated.copy(
            steps = listOf(step("s1", 1, "SEND_SMS", mapOf("contact" to "+19005550100", "message" to message)))
        )

        assertEquals(
            listOf(PlanApprovalSummary.OutgoingText(step = 1, param = "message", text = message)),
            PlanApprovalSummary.outgoingTexts(plan)
        )
        // The line that is read aloud does not grow with it.
        assertEquals("Send SMS to +19005550100", PlanApprovalSummary.stepLines(plan).single())
        assertFalse(PlanApprovalSummary.spokenPrompt(plan).contains("bees"))
    }

    @Test
    fun `a post's own words are what is shown, and its topic only when it has none`() {
        // The action saves the post's words as they are; the topic is only what the composer writes from without them.
        val post = step("s1", 1, "SOCIAL_CREATE_POST", mapOf("topic" to "the v1.1 launch", "content" to "v1.1 is out today.", "platform" to "LinkedIn"))
        assertEquals(listOf(PlanApprovalSummary.OutgoingText(1, "content", "v1.1 is out today.")), texts(post))
        val noWords = post.copy(params = mapOf("topic" to "the v1.1 launch", "content" to " "))
        assertEquals(listOf(PlanApprovalSummary.OutgoingText(1, "topic", "the v1.1 launch")), texts(noWords))
        // Any other action that takes a topic still shows it.
        assertEquals(listOf("content", "topic"), texts(step("s1", 1, "SEND_TELEGRAM", mapOf("topic" to "launch", "content" to "x"))).map { it.param })
    }

    @Test
    fun `every text parameter of a step that sends words out is listed, in step order`() {
        val found = texts(
            step("s1", 1, "GET_WEATHER"),
            step("s2", 2, "SEND_EMAIL", mapOf("to" to "riya@example.com", "subject" to "Jars", "body" to "Forty jars by Friday.")),
            step("s3", 3, "WEB_SEARCH", mapOf("query" to "varroa treatment in autumn")),
            step("s4", 4, "PAY_UPI", mapOf("to" to "bob@upi", "amount" to "500", "note" to "for the frames")),
            step("s5", 5, "PLAY_YOUTUBE", mapOf("query" to "hive inspection")),
            step("s6", 6, "TYPE_TEXT", mapOf("searchText" to "Message", "content" to "on my way"))
        )
        assertEquals(
            listOf(
                PlanApprovalSummary.OutgoingText(2, "subject", "Jars"),
                PlanApprovalSummary.OutgoingText(2, "body", "Forty jars by Friday."),
                PlanApprovalSummary.OutgoingText(3, "query", "varroa treatment in autumn"),
                PlanApprovalSummary.OutgoingText(4, "note", "for the frames"),
                PlanApprovalSummary.OutgoingText(5, "query", "hive inspection"),
                PlanApprovalSummary.OutgoingText(6, "content", "on my way")
            ),
            found
        )
    }

    @Test
    fun `text that stays on the phone is not listed as leaving it`() {
        val found = texts(
            step("s1", 1, "ADD_NOTE", mapOf("title" to "Hives", "content" to "nine hives, two weak")),
            step("s2", 2, "SET_REMINDER", mapOf("text" to "feed the bees", "datetime" to "tomorrow 8am")),
            step("s3", 3, "COPY_TO_CLIPBOARD", mapOf("text" to "nine hives")),
            step("s4", 4, "RECALL_MEMORY", mapOf("query" to "hives")),
            step("s5", 5, "ASK_USER", mapOf("question" to "Which hive?")),
            step("s6", 6, "CHAT", mapOf("response" to "done", "message" to "done")),
            step("s7", 7, "WRITE_FILE", mapOf("filePath" to "/sdcard/notes.txt", "content" to "nine hives")),
            step("s8", 8, "SAVE_SENSITIVE_INFO", mapOf("key" to "locker", "secret" to "4512", "label" to "Locker"))
        )
        assertEquals(emptyList<PlanApprovalSummary.OutgoingText>(), found)
    }

    @Test
    fun `an action nobody listed is taken to send its words out`() {
        val found = texts(step("s1", 1, "POST_TO_BOARD", mapOf("text" to "honey for sale")))
        assertEquals(listOf(PlanApprovalSummary.OutgoingText(1, "text", "honey for sale")), found)
    }

    @Test
    fun `an alias is judged as the action it runs`() {
        val found = texts(
            step("s1", 1, "TEXT", mapOf("contact" to "+19005550100", "message" to "hi there")),
            step("s2", 2, "SEND_MESSAGE", mapOf("contact" to "+19005550101", "message" to "hello"))
        )
        assertEquals(listOf("hi there", "hello"), found.map { it.text })
        assertEquals(listOf(1, 2), found.map { it.step })
    }

    @Test
    fun `text that an earlier step fills in says so, and a blank text is not listed`() {
        val found = texts(
            step("s1", 1, "GET_WEATHER"),
            step("s10", 2, "ASK_USER", mapOf("question" to "What should I tell her?")),
            step("s3", 3, "SEND_SMS", mapOf("contact" to "Mom", "message" to "Weather today: \$\$s1. Also: \$s10")),
            step("s4", 4, "SEND_SMS", mapOf("contact" to "Mom", "message" to "  "))
        )
        assertEquals(
            listOf(
                PlanApprovalSummary.OutgoingText(
                    3, "message", "Weather today: [the answer to step 1]. Also: [the answer to step 2]"
                )
            ),
            found
        )
    }

    @Test
    fun `an invitation shows what it says and everyone it goes to`() {
        val invite = step(
            "s1", 1, "CREATE_CALENDAR_EVENT",
            mapOf(
                "title" to "Dinner at the harbour",
                "date" to "friday",
                "time" to "8pm",
                "location" to "Harbour Grill, table by the window",
                "attendees" to "sam@example.com, riya@example.com, the whole beekeepers' committee"
            )
        )
        val plan = validated.copy(steps = listOf(invite))
        assertEquals(
            listOf(
                PlanApprovalSummary.OutgoingText(1, "title", "Dinner at the harbour"),
                PlanApprovalSummary.OutgoingText(1, "location", "Harbour Grill, table by the window"),
                PlanApprovalSummary.OutgoingText(
                    1, "attendees", "sam@example.com, riya@example.com, the whole beekeepers' committee"
                )
            ),
            PlanApprovalSummary.outgoingTexts(plan)
        )
        // The step line names who is invited too, cut short like every value on it.
        assertEquals(
            "Create calendar event (attendees sam@example.com, riya@example.com, the …)",
            PlanApprovalSummary.stepLines(plan).single()
        )
    }

    @Test
    fun `the other people a step reaches and the rest of what it sends are on the card`() {
        val found = texts(
            step(
                "s1", 1, "SEND_EMAIL",
                mapOf(
                    "to" to "riya@example.com", "cc" to "sam@example.com", "subject" to "Jars",
                    "body" to "Forty jars by Friday.", "attachments" to "/sdcard/Download/order.pdf"
                )
            ),
            step("s2", 2, "ORDER_FOOD", mapOf("items" to "two pizzas", "address" to "14 Mill Lane", "app" to "zomato")),
            step("s3", 3, "SPLIT_BILL", mapOf("totalAmount" to "900", "people" to "Sam, Riya", "description" to "honey jars")),
            step("s4", 4, "SOCIAL_CREATE_CAMPAIGN", mapOf("name" to "Autumn honey", "objective" to "sell forty jars", "days" to "7")),
            step("s5", 5, "SEND_WHATSAPP_GROUP", mapOf("groupName" to "Beekeepers", "message" to "swarm at the gate"))
        )
        assertEquals(
            listOf(
                PlanApprovalSummary.OutgoingText(1, "subject", "Jars"),
                PlanApprovalSummary.OutgoingText(1, "body", "Forty jars by Friday."),
                PlanApprovalSummary.OutgoingText(1, "attachments", "/sdcard/Download/order.pdf"),
                PlanApprovalSummary.OutgoingText(1, "cc", "sam@example.com"),
                PlanApprovalSummary.OutgoingText(2, "items", "two pizzas"),
                PlanApprovalSummary.OutgoingText(2, "address", "14 Mill Lane"),
                PlanApprovalSummary.OutgoingText(3, "description", "honey jars"),
                PlanApprovalSummary.OutgoingText(3, "people", "Sam, Riya"),
                PlanApprovalSummary.OutgoingText(4, "name", "Autumn honey"),
                PlanApprovalSummary.OutgoingText(4, "objective", "sell forty jars"),
                PlanApprovalSummary.OutgoingText(5, "message", "swarm at the gate")
            ),
            found
        )
        val lines = PlanApprovalSummary.stepLines(
            validated.copy(
                steps = listOf(
                    step("s1", 1, "SEND_EMAIL", mapOf("to" to "riya@example.com", "cc" to "sam@example.com")),
                    step("s3", 2, "SPLIT_BILL", mapOf("totalAmount" to "900", "people" to "Sam, Riya")),
                    step("s5", 3, "SEND_WHATSAPP_GROUP", mapOf("groupName" to "Beekeepers", "message" to "swarm at the gate"))
                )
            )
        )
        assertEquals(
            listOf(
                "Send email to riya@example.com (cc sam@example.com)",
                "Split bill (people Sam, Riya)",
                "Send whatsapp group to Beekeepers"
            ),
            lines
        )
    }

    @Test
    fun `a name or a place counts as text only on an action that declares it`() {
        val found = texts(
            step("s1", 1, "OPEN_APP", mapOf("appName" to "Spotify", "name" to "Spotify")),
            step("s2", 2, "SET_ALARM", mapOf("time" to "7:00", "label" to "bees", "title" to "bees")),
            step("s3", 3, "TOGGLE_WIFI", mapOf("state" to "on", "description" to "turn the wifi on")),
            step("s4", 4, "CREATE_TASK", mapOf("title" to "order jars", "description" to "forty")),
            step("s5", 5, "SEND_SMS", mapOf("contact" to "+19005550100", "message" to "hi", "name" to "Sam"))
        )
        assertEquals(listOf(PlanApprovalSummary.OutgoingText(5, "message", "hi")), found)
    }

    @Test
    fun `a description the calendar sends on is shown although the schema does not list it`() {
        val found = texts(
            step("s1", 1, "CREATE_CALENDAR_EVENT", mapOf("title" to "Hive check", "date" to "sunday", "description" to "bring the smoker"))
        )
        assertEquals(
            listOf(
                PlanApprovalSummary.OutgoingText(1, "title", "Hive check"),
                PlanApprovalSummary.OutgoingText(1, "description", "bring the smoker")
            ),
            found
        )
    }

    @Test
    fun `with her off a post is written by the composer, so its topic and words are both shown, as stock`() {
        val post = step("s1", 1, "SOCIAL_CREATE_POST", mapOf("topic" to "the v1.1 launch", "content" to "v1.1 is out today."))
        assertEquals(
            listOf("content", "topic"),
            PlanApprovalSummary.outgoingTexts(validated.copy(steps = listOf(post)), postsAsWritten = false).map { it.param }
        )
    }

    @Test
    fun `the words a macro stores are listed under the step that runs it, by their place in the macro`() {
        val run = step("s1", 1, "RUN_MACRO", mapOf("macroName" to "tumblr appeal"))
        val saved = MacroWords.Saved(
            mapOf(
                "tumblr appeal" to listOf(
                    step("m1", 1, "GET_WEATHER", mapOf("location" to "Osaka")),
                    step("m2", 2, "SEND_EMAIL", mapOf("to" to "support@tumblr.com", "subject" to "My blog", "body" to "Please look again.\n\nBest regards, Ren")),
                    step("m3", 3, "SEND_SMS", mapOf("contact" to "56767", "message" to "STOP")),
                    step("m4", 4, "SEND_WHATSAPP", mapOf("contact" to "Mom", "message" to "It's in Osaka: \$\$m1"))
                )
            )
        )
        val plan = validated.copy(steps = listOf(step("s0", 1, "TOGGLE_WIFI"), run.copy(order = 2)))
        val shown = PlanApprovalSummary.outgoingTexts(plan, saved)
        assertEquals(
            listOf(
                PlanApprovalSummary.OutgoingText(2, "location", "Osaka", listOf(1)),
                PlanApprovalSummary.OutgoingText(2, "subject", "My blog", listOf(2)),
                PlanApprovalSummary.OutgoingText(2, "body", "Please look again.\n\nBest regards, Ren", listOf(2)),
                // The text to a short code is not sent while she is on, so it is not listed;
                // an answer of the macro's own step is named by its place in the macro.
                PlanApprovalSummary.OutgoingText(2, "message", "It's in Osaka: [the answer to macro step 1]", listOf(4))
            ),
            shown
        )
        assertEquals("Step 2, macro step 2", shown[1].place)
        assertEquals("Step 1", PlanApprovalSummary.OutgoingText(1, "message", "hi").place)
        // Without the macro's steps read (her off, or no macro of that name) the card is as stock.
        assertEquals(emptyList<PlanApprovalSummary.OutgoingText>(), PlanApprovalSummary.outgoingTexts(plan))
    }

    @Test
    fun `a macro made earlier in the plan is read from that step, and one run from a macro is listed too`() {
        val made = step(
            "s1", 1, "CREATE_MACRO",
            mapOf("name" to "checkin", "steps" to """[{"action":"SEND_WHATSAPP","params":{"contact":"Mom","message":"all good here"}}]""")
        )
        val run = step("s2", 2, "RUN_MACRO", mapOf("macroName" to "checkin"))
        // The one saved under that name before this plan is not the one that runs.
        val old = MacroWords.Saved(mapOf("checkin" to listOf(step("m1", 1, "SEND_SMS", mapOf("contact" to "Mom", "message" to "old words")))))
        assertEquals(
            listOf(PlanApprovalSummary.OutgoingText(2, "message", "all good here", listOf(1))),
            PlanApprovalSummary.outgoingTexts(validated.copy(steps = listOf(made, run)), old)
        )
        val outer = MacroWords.Saved(
            mapOf(
                "evening" to listOf(step("m1", 1, "RUN_MACRO", mapOf("macroName" to "checkin"))),
                "checkin" to listOf(step("m1", 1, "SEND_SMS", mapOf("contact" to "Mom", "message" to "home soon")))
            )
        )
        assertEquals(
            listOf(PlanApprovalSummary.OutgoingText(1, "message", "home soon", listOf(1, 1))),
            PlanApprovalSummary.outgoingTexts(validated.copy(steps = listOf(step("s1", 1, "RUN_MACRO", mapOf("macroName" to "evening")))), outer)
        )
    }

    @Test
    fun `a plan that sends no words has nothing to show`() {
        assertEquals(emptyList<PlanApprovalSummary.OutgoingText>(), texts(step("s1", 1, "TOGGLE_FLASHLIGHT", mapOf("state" to "on"))))
        assertEquals(emptyList<PlanApprovalSummary.OutgoingText>(), texts())
    }
}
