package com.opendroid.ai.core.alive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * "Her phone" (OS0), "Her access" (J), "Her setup" (OS3) and the removal list (L): what he is
 * shown, the grants each asked on Android's own screen, the one computer session with the app's
 * real package id, and the builders' wall around what he named.
 */
class HerPhoneTest {

    private val pkg = com.opendroid.ai.BuildConfig.APPLICATION_ID

    private fun facts(unrestricted: Boolean? = true, side: Boolean? = true, stops: List<StopCount> = emptyList()) = HerPhoneCard.Facts(
        release = "16", sdk = 36, securityPatch = "2026-08-01", unrestricted = unrestricted, exactAlarms = true, sideButton = side,
        stops = stops, nano = HerPhoneCard.NanoStatus.of(1)
    )

    @Test
    fun `her phone card says each fact with a plain hint and the path where he can change it, and asks for nothing`() {
        val rows = HerPhoneCard.rows(facts(unrestricted = false, side = false, stops = listOf(StopCount(StopKind.MEMORY, 2), StopCount(StopKind.HIM, 1))))
        val byTitle = rows.associateBy { it.title }
        assertEquals("Android 16 (API 36)", byTitle.getValue("Android").value)
        assertEquals("2026-08-01", byTitle.getValue("Security patch").value)
        assertTrue(byTitle.getValue("Security patch").hint.startsWith("Recent enough"))
        assertEquals("not readable by an app", byTitle.getValue("One UI").value)
        assertEquals("Settings > Apps > Yume > Battery > Unrestricted; then ${HerPhoneCard.NEVER_SLEEPING}", byTitle.getValue("Battery").path)
        assertEquals("Not hers", byTitle.getValue("Digital assistant (side button)").value)
        assertTrue(byTitle.getValue("Digital assistant (side button)").path!!.startsWith("Settings > Apps > Default apps > Digital assistant app > Yume"))
        assertEquals("3: 2 the phone ran out of memory, 1 you stopped her (Stop in the task manager, or Force stop)", byTitle.getValue("Her stops, last 24 h").value)
        assertEquals(HerPhoneCard.NanoStatus.DOWNLOADABLE.words, byTitle.getValue("Gemini Nano (Google's model on the phone)").value)
        assertEquals("none", HerPhoneCard.rows(facts()).first { it.title == "Her stops, last 24 h" }.value)
        // An older patch is named against what her own screen later needs.
        assertTrue(HerPhoneCard.rows(facts().copy(securityPatch = "2026-01-05")).first { it.title == "Security patch" }.hint.contains(HerPhoneCard.PATCH_NEEDED))
        // ML Kit's numbers, as it gives them.
        assertEquals(listOf(HerPhoneCard.NanoStatus.UNAVAILABLE, HerPhoneCard.NanoStatus.DOWNLOADING, HerPhoneCard.NanoStatus.AVAILABLE, HerPhoneCard.NanoStatus.UNKNOWN),
            listOf(0, 2, 3, null).map { HerPhoneCard.NanoStatus.of(it) })
        // The card only reads: the view model behind it asks Android for no role and no permission.
        val model = File("src/main/java/com/opendroid/ai/ui/viewmodel/HerPhoneViewModel.kt").readText()
        for (taking in listOf("createRequestRoleIntent", "addRoleHolder", "requestPermissions", "Settings.Secure.put", "Settings.Global.put")) assertFalse(taking, model.contains(taking))
    }

    @Test
    fun `every access is asked for on Android's own screen, and no phone, SMS or dialer role, no device admin is ever asked`() {
        val grants = HerAccess.grants("Yume")
        assertEquals(grants.size, grants.map { it.id }.toSet().size)
        // The seat sends her a picture of his screen where "Use screenshot" is on, which Android has on by default:
        // he reads that before he grants it, with what becomes of the picture and how to keep pictures out.
        val seat = grants.single { it.id == "seat" }.gives
        assertTrue(seat.contains("\"Use screenshot\""))
        assertTrue(seat.contains("Android has both on unless you turn them off"))
        assertTrue(seat.contains("Every picture passes her age check first"))
        assertTrue(seat.contains("To keep pictures out: Settings > Apps > Default apps > Digital assistant app > Use screenshot, off."))
        val session = File("src/main/java/com/opendroid/ai/core/assistant/HerSession.kt").readText()
        assertFalse(session.contains("Android sends none otherwise"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        for (grant in grants) {
            assertTrue(grant.id, grant.gives.isNotBlank() && grant.path.isNotBlank() && grant.takeBack.isNotBlank())
            when (val ask = grant.ask) {
                is HerAccess.Ask.Permissions -> ask.permissions.forEach { assertTrue(it, manifest.contains("android:name=\"$it\"")) }
                is HerAccess.Ask.Screen -> assertTrue(ask.action, ask.action.startsWith("android.settings."))
                HerAccess.Ask.AtInstall -> Unit
            }
        }
        val asked = grants.flatMap { (it.ask as? HerAccess.Ask.Permissions)?.permissions.orEmpty() } + grants.mapNotNull { (it.ask as? HerAccess.Ask.Screen)?.action }
        for (never in listOf("SEND_SMS", "READ_SMS", "CALL_PHONE", "ROLE_SMS", "ROLE_DIALER", "DEVICE_ADMIN", "WRITE_CONTACTS", "MASTER_CLEAR")) {
            assertFalse(never, asked.any { it.contains(never) })
        }
        // Her access asks for reading his contacts, as his commands need. What he is told holds: Android grants changing them
        // with reading once the app asks (the manifest and the Permissions screen do), so the grant is never called read only.
        val contacts = grants.first { it.id == "contacts" }
        assertEquals(listOf("android.permission.READ_CONTACTS"), (contacts.ask as HerAccess.Ask.Permissions).permissions)
        assertTrue(manifest.contains("android:name=\"android.permission.WRITE_CONTACTS\""))
        assertFalse(contacts.title, contacts.title.contains("read only"))
        assertFalse(contacts.gives.contains("not given a grant to change"))
        assertTrue(contacts.gives.contains("Android gives reading and changing contacts as one group"))
        // The notification listener, like her accessibility service, is a restricted setting for an app installed from a file.
        for (id in listOf("hands", "notifications")) {
            assertTrue(id, grants.first { it.id == id }.path.contains("Allow restricted settings"))
        }
    }

    @Test
    fun `her setup holds OS_PLAN's four grants with the app's real package id, and how to take each back`() {
        assertEquals("com.opendroid.aiagent.yume", pkg)
        assertEquals(
            listOf(
                "adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
                "adb shell cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow",
                "adb shell cmd deviceidle whitelist +$pkg",
                "adb shell cmd role add-role-holder android.app.role.ASSISTANT $pkg"
            ),
            HerSetup.commands(pkg).map { it.command }
        )
        assertEquals(4, HerSetup.takeBack(pkg).size)
        assertTrue(HerSetup.FIRST.any { it.text.contains("Auto Blocker") && it.text.contains("Identity Check") })
        assertTrue(HerSetup.AFTER.any { it.text.contains("Developer options: off") })
        // The grant her setup uses is declared, so that his session can give it.
        assertTrue(File("src/main/AndroidManifest.xml").readText().contains("android.permission.WRITE_SECURE_SETTINGS"))
    }

    @Test
    fun `nothing the builders list or the app runs by itself touches what he named or what his phone needs`() {
        val messages = "com.samsung.android.messaging.custom"
        val keyboard = BuilderWall.keyboardPackage("com.samsung.android.honeyboard/.service.HoneyBoardService")
        // Each of his named apps, his messages app read now, his keyboard and what the phone needs are walled.
        for (his in BuilderWall.HIS.keys + messages) assertFalse(his, BuilderWall.buildersMayTouch(his, messages, keyboard))
        for (needed in BuilderWall.PHONE_NEEDS.keys) assertFalse(needed, BuilderWall.buildersMayTouch(needed, messages, keyboard))
        assertFalse(BuilderWall.buildersMayTouch("com.samsung.android.honeyboard", messages, keyboard))
        // The removal list passes the wall, entry by entry, and gives the undo with each.
        for (entry in PhoneTidy.LIST) {
            assertTrue(entry.pkg, BuilderWall.buildersMayTouch(entry.pkg, messages, keyboard))
            assertEquals("adb shell pm uninstall --user 0 ${entry.pkg}", entry.remove)
            assertEquals("adb shell cmd package install-existing ${entry.pkg}", entry.restore)
        }
        assertEquals(PhoneTidy.LIST.size, PhoneTidy.LIST.map { it.pkg }.toSet().size)
        // Every command on the setup screen names only the app itself or a package on the removal list.
        val allowed = PhoneTidy.LIST.map { it.pkg }.toSet() + pkg
        val named = Regex("""\b[a-z][a-z0-9_]*(\.[a-z0-9_]+){2,}\b""")
        for (command in HerSetup.allCommands(pkg)) {
            for (m in named.findAll(command)) {
                val p = m.value
                if (p.startsWith("android.")) continue
                assertTrue("$p in $command", p in allowed)
            }
        }
        // Gemini stays in its app (decision 8): it is kept off the list on purpose.
        assertTrue(PhoneTidy.NOT_ON_IT.containsKey("com.google.android.apps.bard"))
        assertFalse(PhoneTidy.LIST.any { it.pkg == "com.google.android.apps.bard" })
    }

    @Test
    fun `the wall binds the builders only - her own hands, replies and shortcuts are never checked against it`() {
        val main = File("src/main/java/com/opendroid/ai")
        val users = main.walkTopDown().filter { it.isFile && it.extension == "kt" && it.readText().contains("BuilderWall.") }.map { it.name }.toSet()
        // The app's own change (her accessibility service put back) and the removal list as the setup screen shows it.
        assertEquals(setOf("HandsBack.kt", "PhoneTidy.kt", "HerPhoneViewModel.kt"), users)
    }

    @Test
    fun `where his messages and contacts are kept is walled, and the setup screen checks the list against his phone now`() {
        for (store in listOf("com.android.providers.telephony", "com.samsung.android.providers.contacts", "com.google.android.syncadapters.contacts")) {
            assertTrue(store, store in BuilderWall.HIS)
            assertFalse(store, BuilderWall.buildersMayTouch(store, null, null))
        }
        // Nothing held back on a phone where his messages app and keyboard are not on the list.
        val (all, none) = PhoneTidy.onHisPhone("com.samsung.android.messaging", "com.samsung.android.honeyboard")
        assertEquals(PhoneTidy.LIST, all)
        assertTrue(none.isEmpty())
        // Were an app on the list his messages app or his keyboard now, it is not shown with its removal, and he is told it stays.
        val his = PhoneTidy.LIST.first()
        val keyboard = PhoneTidy.LIST.last()
        val (shown, kept) = PhoneTidy.onHisPhone(his.pkg, keyboard.pkg)
        assertFalse(shown.any { it.pkg == his.pkg || it.pkg == keyboard.pkg })
        assertEquals(PhoneTidy.LIST.size - 2, shown.size)
        assertEquals(2, kept.size)
        assertTrue(kept.first().contains(his.pkg) && kept.first().contains("so it stays and is not on the list"))
        // The screen shows what the view model read from the phone, not the fixed list.
        val screen = File("src/main/java/com/opendroid/ai/ui/screens/HerPhoneScreens.kt").readText()
        assertTrue(screen.contains("val (shown, his) = viewModel.tidy"))
        assertFalse(screen.contains("PhoneTidy.LIST.forEach"))
        val model = File("src/main/java/com/opendroid/ai/ui/viewmodel/HerPhoneViewModel.kt").readText()
        assertTrue(model.contains("tidy = PhoneTidy.onHisPhone(\n            PhoneHealth.messagesPackage(context),"))
        assertTrue(model.contains("Settings.Secure.DEFAULT_INPUT_METHOD"))
    }

    @Test
    fun `her accessibility service is put back only after an update dropped it, never after he or a security feature turned it off`() {
        val wasOn = AccessibilityKeeper.Look(on = true, version = 10, build = "BZH3")
        // An update of the app, or of the phone, dropped it: put back.
        assertEquals(AccessibilityKeeper.Do.PUT_BACK, AccessibilityKeeper.decide(wasOn, onNow = false, version = 11, build = "BZH3", mayWrite = true))
        assertEquals(AccessibilityKeeper.Do.PUT_BACK, AccessibilityKeeper.decide(wasOn, onNow = false, version = 10, build = "CAA1", mayWrite = true))
        // Off with no update between: his choice or a security feature's (his Force stop among them). Never put back.
        assertEquals(AccessibilityKeeper.Do.NOTHING, AccessibilityKeeper.decide(wasOn, onNow = false, version = 10, build = "BZH3", mayWrite = true))
        // Turned off while the app ran, then an update: still his.
        assertEquals(AccessibilityKeeper.Do.NOTHING, AccessibilityKeeper.decide(wasOn.copy(turnedOffWhileRunning = true), false, 11, "BZH3", true))
        // Off at the last look, without the grant, on already, or never looked at: nothing.
        assertEquals(AccessibilityKeeper.Do.NOTHING, AccessibilityKeeper.decide(wasOn.copy(on = false), false, 11, "BZH3", true))
        assertEquals(AccessibilityKeeper.Do.NOTHING, AccessibilityKeeper.decide(wasOn, false, 11, "BZH3", mayWrite = false))
        assertEquals(AccessibilityKeeper.Do.NOTHING, AccessibilityKeeper.decide(wasOn, true, 11, "BZH3", true))
        assertEquals(AccessibilityKeeper.Do.NOTHING, AccessibilityKeeper.decide(null, false, 11, "BZH3", true))
        // Put back, it is added to Android's list: nothing else there is taken out or written over.
        val mine = "$pkg/com.opendroid.ai.accessibility.OpenDroidAccessibilityService"
        assertEquals("com.other/.A:$mine", AccessibilityKeeper.withService("com.other/.A", mine))
        assertEquals(mine, AccessibilityKeeper.withService(null, mine))
        assertEquals("com.other/.A:$mine", AccessibilityKeeper.withService("com.other/.A:$mine", mine))
    }

    @Test
    fun `what he is told of her accessibility service put back says the app did it, never her`() {
        val label = com.opendroid.ai.BuildConfig.SETTINGS_LABEL
        val hands = HerAccess.grants(label).single { it.id == "hands" }
        val lines = listOf(HandsBack.HIS_LINE, HandsBack.CHANNEL_DESCRIPTION, hands.gives, hands.takeBack) + HerSetup.commands(pkg).map { it.text }
        val hers = Regex("""(?i)\bshe (switch|switched|turns|turned|put|puts)\b""")
        for (line in lines) assertFalse(line, hers.containsMatchIn(line))
        assertTrue(HandsBack.HIS_LINE.contains("the app switched it back on"))
        assertTrue(HandsBack.CHANNEL_DESCRIPTION.contains("the app put it back"))
        assertTrue(hands.takeBack.contains("The app never turns it back on after you turned it off, or after Force stop."))
        assertTrue(HerSetup.commands(pkg).first().text.startsWith("Lets the app put her accessibility service back"))
    }

    @Test
    fun `no shell command runs from the app, so nothing she writes can become one, I15`() {
        val main = File("src/main/java/com/opendroid/ai")
        val shell = Regex("""Runtime\.getRuntime\(\)\.exec|ProcessBuilder\(|"sh",\s*"-c"|"su"\b""")
        val runs = main.walkTopDown().filter { it.isFile && it.extension == "kt" && shell.containsMatchIn(it.readText()) }.map { it.name }.toList()
        assertEquals(emptyList<String>(), runs)
    }
}
