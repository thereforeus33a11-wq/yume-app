package com.opendroid.ai.core.life.phone

import com.opendroid.ai.core.life.OutgoingGuard
import com.opendroid.ai.core.life.OutingKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.concurrent.atomic.AtomicLong

/**
 * 1.0.20: finding his app on a One UI style launcher. Home screens and app drawers are built as plain data in the
 * shapes launchers really use, and the hunt must end in her app or in a plain fact, never on his home screen after a few
 * swipes with the outing over (the 1.0.19 symptom: she left, swiped up on his home screen, and Yume came back).
 */
class LauncherTest {

    private val launcher = "com.sec.android.app.launcher"
    private val tiktok = "com.zhiliaoapp.musically"
    private val w = 1080
    private val h = 2520

    private val others = listOf("Phone", "Messages", "Chrome", "Camera", "Gallery", "Clock", "Calendar", "Settings", "Notes", "Maps", "Samsung Health", "Wallet")

    /** One cell of a launcher grid: [style] A is a clickable view described by the label, B a clickable view with a bare label under it, C a clickable view with the label in a child. */
    private fun cell(label: String, col: Int, row: Int, style: Char, top: Int = 300): List<ScreenNode> {
        val left = col * 270
        val y = top + row * 330
        val icon = Box(left + 60, y, left + 210, y + 150)
        val text = Box(left + 20, y + 160, left + 250, y + 210)
        return when (style) {
            'A' -> listOf(ScreenNode(desc = label, className = "android.widget.TextView", bounds = Box(left, y, left + 270, y + 220), clickable = true))
            'B' -> listOf(ScreenNode(bounds = icon, clickable = true, className = "android.view.View"), ScreenNode(text = label, bounds = text, className = "android.widget.TextView"))
            else -> listOf(ScreenNode(inside = label, bounds = Box(left, y, left + 270, y + 220), clickable = true, className = "android.view.ViewGroup"))
        }
    }

    private fun home(style: Char, with: List<String> = others.take(8), badge: String? = null): Screen {
        val nodes = ArrayList<ScreenNode>()
        with.forEachIndexed { i, label -> nodes += cell(if (label == "TikTok" && badge != null) badge else label, i % 4, i / 4, style) }
        // The dock: four icons at the bottom, then the page dots.
        listOf("Phone", "Messages", "Chrome", "Camera").forEachIndexed { i, label -> nodes += cell(label, i, 0, style, top = 2150) }
        nodes += ScreenNode(desc = "Home screen page 1 of 3", bounds = Box(440, 2020, 640, 2060))
        return Screen(launcher, w, h, nodes, density = 2.625f)
    }

    private fun drawer(style: Char, labels: List<String>): Screen {
        val nodes = ArrayList<ScreenNode>()
        nodes += ScreenNode(hint = "Search", className = "android.widget.EditText", viewId = "$launcher:id/finder_edit_text", bounds = Box(60, 140, 1020, 260), editable = true, clickable = true)
        nodes += ScreenNode(className = "androidx.recyclerview.widget.RecyclerView", bounds = Box(0, 300, w, 2400), scrollable = true, canScrollForward = true)
        labels.take(20).forEachIndexed { i, label -> nodes += cell(label, i % 4, i / 4, style) }
        return Screen(launcher, w, h, nodes, density = 2.625f)
    }

    private val tiktokScreen = Screen(
        tiktok, w, h, listOf(ScreenNode(text = "For You", bounds = Box(560, 120, 780, 200), clickable = true, selected = true), ScreenNode(desc = "Like video", bounds = Box(940, 1300, 1060, 1420), clickable = true)),
        density = 2.625f
    )

    /** His phone: where the screen is, what a swipe or a tap does, what the phone's own launch does. */
    private inner class Phone(
        val style: Char = 'A',
        val onHome: List<String> = others.take(8),
        val badge: String? = null,
        val swipeOpensDrawer: Boolean = true,
        val drawerPages: List<List<String>> = listOf(others, listOf("Files", "Tips", "TikTok")),
        val launchWorks: Boolean = true,
        val emptyReads: Int = 0,
        val homeWorks: Boolean = true
    ) : PhoneSpace.Hands {
        var now: Screen = tiktokScreen.copy(packageName = "com.opendroid.aiagent.yume")
        var page = -1
        var opened = ArrayList<String>()
        var swipes = 0
        var taps = ArrayList<String>()
        var typed = ArrayList<String>()
        private var emptyLeft = 0

        override val findsByHand: Boolean get() = true

        override suspend fun open(packageName: String): Boolean {
            opened += packageName
            if (!launchWorks) return false
            now = tiktokScreen
            return true
        }

        override suspend fun screen(): Screen? {
            if (emptyLeft > 0) {
                emptyLeft--
                return now.copy(nodes = emptyList())
            }
            return now
        }

        override suspend fun home(): Boolean {
            if (!homeWorks) return false
            now = home(style, onHome, badge)
            page = -1
            emptyLeft = emptyReads
            return true
        }

        override suspend fun touch(touch: HumanMotion.Touch): Boolean {
            val dy = touch.start.y - touch.end.y
            if (touch.parts.size > 1 && dy > 300) {
                swipes++
                if (now.packageName == launcher) {
                    if (page < 0 && swipeOpensDrawer) {
                        page = 0
                        now = drawer(style, drawerPages[0])
                    } else if (page >= 0 && page < drawerPages.lastIndex) {
                        page++
                        now = drawer(style, drawerPages[page])
                    }
                }
                return true
            }
            if (touch.parts.size == 1) {
                val x = touch.start.x.toDouble()
                val y = touch.start.y.toDouble()
                val hit = now.nodes.filter { it.bounds.contains(x, y) }.minByOrNull { it.bounds.area } ?: return true
                // A tap on an icon, or on the bare label that belongs to it: the app opens.
                val labelOfCell = if (hit.shownLabel.isNotBlank()) hit.shownLabel else now.nodes.filter { it.shownLabel.isNotBlank() && it.bounds.centerX.toInt() in hit.bounds.left..hit.bounds.right && it.bounds.top in hit.bounds.top..(hit.bounds.bottom + 80) }.minByOrNull { it.bounds.top }?.shownLabel.orEmpty()
                taps += labelOfCell
                if (now.packageName == launcher && LauncherSeen.match(labelOfCell, "TikTok") != null) now = tiktokScreen
                else if (hit.editable) now = now
                return true
            }
            return true
        }

        override suspend fun back(): Boolean = true
        override suspend fun search(field: ScreenNode, words: String): Boolean = true
        override suspend fun type(field: ScreenNode, words: String): Boolean {
            typed += words
            if (words.equals("TikTok", ignoreCase = true)) now = drawer(style, listOf("TikTok"))
            return true
        }
    }

    private fun space(phone: Phone): PhoneSpace {
        val clock = AtomicLong(1_800_000_000_000L)
        return PhoneSpace(HisApps.TIKTOK, tiktok, phone, HumanMotion(Random(5)), OutgoingGuard.His(name = "Ren Mizuno"), LendWatch(clock.get()), { clock.get() }, { clock.addAndGet(it) })
    }

    private fun begin(phone: Phone): PhoneSpace.Did {
        val space = space(phone)
        return runBlocking { space.begin(OutingKind.Parsed.Phone(OutingKind.Kind.SCROLL, HisApps.TIKTOK, null), MotorModel.Body()) }
    }

    @Test
    fun `her app's icon on the home screen is found in each way a launcher draws it`() {
        for (style in listOf('A', 'B', 'C')) {
            val phone = Phone(style = style, onHome = others.take(7) + "TikTok")
            val did = begin(phone)
            assertFalse("$style: ${did.line}", did.left)
            assertEquals("$style: ${did.line}", tiktok, phone.now.packageName)
            assertTrue(did.line, did.line.contains("on his home screen"))
            assertTrue(phone.opened.isEmpty())
            assertEquals(0, phone.swipes)
        }
    }

    @Test
    fun `an icon with a badge in its name is her app's icon`() {
        val phone = Phone(onHome = others.take(7) + "TikTok", badge = "TikTok, 3 new notifications")
        val did = begin(phone)
        assertEquals(did.line, tiktok, phone.now.packageName)
        assertTrue(phone.opened.isEmpty())
    }

    @Test
    fun `a launcher that draws late is read again, not given up on`() {
        val phone = Phone(onHome = others.take(7) + "TikTok", emptyReads = 2)
        val did = begin(phone)
        assertEquals(did.line, tiktok, phone.now.packageName)
        assertTrue(phone.opened.isEmpty())
    }

    @Test
    fun `her app is found in the apps screen a swipe up opens, on a later page`() {
        val phone = Phone()
        val did = begin(phone)
        assertFalse(did.line, did.left)
        assertEquals(did.line, tiktok, phone.now.packageName)
        assertTrue(did.line, did.line.contains("in his app drawer"))
        assertTrue(phone.opened.isEmpty())
        assertTrue("swipes ${phone.swipes}", phone.swipes in 2..4)
    }

    @Test
    fun `where a swipe up opens nothing she does not swipe again, and the app is brought up by the phone's own launch`() {
        val phone = Phone(swipeOpensDrawer = false)
        val did = begin(phone)
        assertFalse(did.line, did.left)
        assertEquals(1, phone.swipes)
        assertEquals(listOf(tiktok), phone.opened)
        assertEquals(tiktok, phone.now.packageName)
        assertTrue(did.line, did.line.contains("the phone's own launch"))
        assertTrue(did.line, did.line.contains("its icon was not found"))
    }

    @Test
    fun `the apps screen's search finds it when the pages do not`() {
        val phone = Phone(drawerPages = listOf(others, others.reversed()))
        val did = begin(phone)
        assertFalse(did.line, did.left)
        assertEquals(did.line, tiktok, phone.now.packageName)
        assertTrue(did.line, did.line.contains("search"))
        assertTrue(phone.typed.any { it.equals("TikTok", ignoreCase = true) })
        assertTrue(phone.opened.isEmpty())
    }

    @Test
    fun `a home key that does not go through is no reason to stop, and nothing is found is said once, plainly`() {
        val one = Phone(homeWorks = false)
        val did = begin(one)
        assertFalse(did.line, did.left)
        assertEquals(listOf(tiktok), one.opened)
        val none = Phone(swipeOpensDrawer = false, launchWorks = false)
        val gone = begin(none)
        assertTrue(gone.line, gone.left)
        assertTrue(gone.line, gone.line.contains("not by the phone's own launch"))
    }

    @Test
    fun `a home screen and an apps screen are told apart, and the search box and the apps button are found`() {
        val homeScreen = home('A')
        val drawerScreen = drawer('A', others)
        assertFalse(LauncherSeen.isDrawer(homeScreen))
        assertTrue(LauncherSeen.isDrawer(drawerScreen))
        assertNotNull(LauncherSeen.searchBox(drawerScreen))
        assertNull(LauncherSeen.searchBox(homeScreen))
        val withButton = homeScreen.copy(nodes = homeScreen.nodes + ScreenNode(desc = "Apps", bounds = Box(480, 2300, 600, 2400), clickable = true))
        assertEquals("Apps", LauncherSeen.appsButton(withButton)?.desc)
        assertNull(LauncherSeen.appsButton(homeScreen))
    }

    @Test
    fun `an app's name is read off its label the way a launcher writes it`() {
        assertEquals(LauncherSeen.Match.EXACT, LauncherSeen.match("TikTok", "TikTok"))
        assertEquals(LauncherSeen.Match.BADGE, LauncherSeen.match("TikTok, 3 new notifications", "TikTok"))
        assertEquals(LauncherSeen.Match.BADGE, LauncherSeen.match("TikTok 12", "TikTok"))
        assertEquals(LauncherSeen.Match.PREFIX, LauncherSeen.match("TikTok Lite", "TikTok"))
        assertNull(LauncherSeen.match("Tik", "TikTok"))
        assertNull(LauncherSeen.match("Notes", "TikTok"))
        // The exact name wins over a longer one.
        val s = Screen(launcher, w, h, cell("TikTok Lite", 0, 0, 'A') + cell("TikTok", 1, 0, 'A'))
        assertEquals("TikTok", LauncherSeen.iconFor(s, "TikTok")?.desc)
        assertTrue(LauncherSeen.sparse(Screen(launcher, w, h, emptyList())))
        assertFalse(LauncherSeen.sparse(home('A')))
    }
}
