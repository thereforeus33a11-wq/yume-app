package com.opendroid.ai.ui

import android.app.Application
import android.content.Context
import androidx.compose.runtime.saveable.SaverScope
import androidx.navigation.NavHostController
import androidx.navigation.compose.ComposeNavigator
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.testing.TestNavHostController
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Avoids OpenDroidApp because graph navigation does not need Hilt or the Android Keystore. */
class NavigationTestApplication : Application()

/**
 * Drives the real entry-flow back-stack rules against the Navigation runtime.
 *
 * The screens themselves are replaced by empty composables: this guards the graph's
 * routes, `popUpTo` semantics, and saved-state restoration across Navigation upgrades,
 * not the screen content.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = NavigationTestApplication::class)
class OpenDroidNavigationBackStackTest {

    /** A controller with the Compose navigator registered but no graph attached yet. */
    private fun emptyController(): TestNavHostController {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return TestNavHostController(context).apply {
            navigatorProvider.addNavigator(ComposeNavigator())
        }
    }

    private fun TestNavHostController.attachGraph() {
        graph = createGraph(startDestination = OpenDroidRoutes.SPLASH) {
            ALL_ROUTES.forEach { route -> composable(route) {} }
        }
    }

    private fun newController(): TestNavHostController = emptyController().apply { attachGraph() }

    private val NavHostController.routeStack: List<String>
        get() = currentBackStack.value.mapNotNull { it.destination.route }

    @Test
    fun `splash is dropped when onboarding has already been completed`() {
        val navController = newController()

        navController.navigateAfterSplash(isOnboardingCompleted = true)

        assertEquals(OpenDroidRoutes.MAIN, navController.currentDestination?.route)
        assertFalse(navController.routeStack.contains(OpenDroidRoutes.SPLASH))
        // No splash entry left, so system back from the dashboard exits the app.
        assertFalse(navController.popBackStack())
    }

    @Test
    fun `splash is dropped when onboarding is still pending`() {
        val navController = newController()

        navController.navigateAfterSplash(isOnboardingCompleted = false)

        assertEquals(OpenDroidRoutes.ONBOARDING, navController.currentDestination?.route)
        assertFalse(navController.routeStack.contains(OpenDroidRoutes.SPLASH))
    }

    @Test
    fun `finishing onboarding leaves no way back into the flow`() {
        val navController = newController()

        navController.navigateAfterSplash(isOnboardingCompleted = false)
        navController.navigateAfterOnboarding()

        assertEquals(OpenDroidRoutes.MAIN, navController.currentDestination?.route)
        assertFalse(navController.routeStack.contains(OpenDroidRoutes.ONBOARDING))
        assertFalse(navController.popBackStack())
    }

    @Test
    fun `back from a settings destination returns to the dashboard`() {
        val navController = newController()
        navController.navigateAfterSplash(isOnboardingCompleted = true)

        navController.navigate(OpenDroidRoutes.PERMISSIONS)
        assertEquals(OpenDroidRoutes.PERMISSIONS, navController.currentDestination?.route)

        assertTrue(navController.popBackStack())
        assertEquals(OpenDroidRoutes.MAIN, navController.currentDestination?.route)
    }

    @Test
    fun `secondary destinations stack and unwind one at a time`() {
        val navController = newController()
        navController.navigateAfterSplash(isOnboardingCompleted = true)

        navController.navigate(OpenDroidRoutes.BENCHMARK)
        navController.navigate(OpenDroidRoutes.CRASH_LOG)

        assertEquals(
            listOf(OpenDroidRoutes.MAIN, OpenDroidRoutes.BENCHMARK, OpenDroidRoutes.CRASH_LOG),
            navController.routeStack.filter { it in ALL_ROUTES }
        )

        navController.popBackStack()
        assertEquals(OpenDroidRoutes.BENCHMARK, navController.currentDestination?.route)
        navController.popBackStack()
        assertEquals(OpenDroidRoutes.MAIN, navController.currentDestination?.route)
    }

    @Test
    fun `the back arrow of her two screens tapped twice goes back once and leaves the dashboard where it is`() {
        for (screen in listOf(OpenDroidRoutes.PERSONA_CARD, OpenDroidRoutes.PERSONA_PICTURES)) {
            val navController = newController()
            navController.navigateAfterSplash(isOnboardingCompleted = true)
            navController.navigate(screen)
            assertEquals(screen, navController.currentDestination?.route)

            assertTrue(navController.leave(screen))
            assertEquals(OpenDroidRoutes.MAIN, navController.currentDestination?.route)
            // The second tap lands while the screen is still sliding out: there is nothing left to pop.
            assertFalse(navController.leave(screen))
            assertEquals(OpenDroidRoutes.MAIN, navController.currentDestination?.route)
            assertEquals(listOf(OpenDroidRoutes.MAIN), navController.routeStack.filter { it in ALL_ROUTES })
        }

        // What it replaces: popped without a name, the second tap takes the dashboard as well.
        val plain = newController()
        plain.navigateAfterSplash(isOnboardingCompleted = true)
        plain.navigate(OpenDroidRoutes.PERSONA_CARD)
        plain.popBackStack()
        plain.popBackStack()
        assertEquals(emptyList<String>(), plain.routeStack.filter { it in ALL_ROUTES })

        val navigation = java.io.File("src/main/java/com/opendroid/ai/ui/Navigation.kt").readText()
        assertTrue(navigation.contains("onNavigateBack = { navController.leave(OpenDroidRoutes.PERSONA_CARD) }"))
        assertTrue(navigation.contains("onNavigateBack = { navController.leave(OpenDroidRoutes.PERSONA_PICTURES) }"))
    }

    @Test
    fun `every screen opened from the dashboard goes back by its own name, so a second tap finds nothing to pop`() {
        // The stock screens had the same dead end: the Privacy Policy, Help and About
        // pages among them, which this build asks him to read.
        val opened = SCREENS_OPENED_FROM_THE_DASHBOARD
        for (screen in opened) {
            val navController = newController()
            navController.navigateAfterSplash(isOnboardingCompleted = true)
            navController.navigate(screen)

            assertTrue(screen, navController.leave(screen))
            assertFalse(screen, navController.leave(screen))
            assertEquals(screen, listOf(OpenDroidRoutes.MAIN), navController.routeStack.filter { it in ALL_ROUTES })
        }

        val navigation = java.io.File("src/main/java/com/opendroid/ai/ui/Navigation.kt").readText()
        // Each destination leaves under the route it was registered with, and no other.
        for (screen in opened) {
            val name = ROUTE_NAMES.getValue(screen)
            val destination = navigation.substringAfter("composable(OpenDroidRoutes.$name) {")
                .substringBefore("composable(OpenDroidRoutes.")
            assertTrue(name, destination.contains("navController.leave(OpenDroidRoutes.$name)"))
            assertEquals(name, 1, Regex("""navController\.leave\(""").findAll(destination).count())
        }
        // Nothing in the graph pops whatever happens to be on top any more.
        assertFalse(navigation.contains("navController.popBackStack()"))
    }

    @Test
    fun `the dashboard keeps its tab by route, so coming back from another screen lands where he was`() {
        // Every tab is saved as its route and found again as the same tab.
        for (tab in DASHBOARD_TABS) {
            val saved = with(DashboardTabSaver) { SaverScope { true }.save(tab) }
            assertEquals(tab.route, saved)
            assertTrue(tab === DashboardTabSaver.restore(saved!!))
            assertTrue(tab === dashboardTab(tab.route))
        }
        assertEquals(7, DASHBOARD_TABS.map { it.route }.distinct().size)
        // A route no tab has, as after an update that drops one, is where the dashboard starts.
        assertTrue(Screen.Chat === dashboardTab("no-such-tab"))
        assertTrue(Screen.Chat === dashboardTab(null))

        // Saved, not only remembered: the dashboard leaves the composition while her
        // card or her pictures are on top, and plain remember starts again at Chat.
        val navigation = java.io.File("src/main/java/com/opendroid/ai/ui/Navigation.kt").readText()
        assertTrue(navigation.contains("var currentTab by rememberSaveable(stateSaver = DashboardTabSaver) { mutableStateOf<Screen>(Screen.Chat) }"))
        assertFalse(navigation.contains("var currentTab by remember {"))
    }

    @Test
    fun `the back stack survives a process-death style save and restore`() {
        val navController = newController()
        navController.navigateAfterSplash(isOnboardingCompleted = true)
        navController.navigate(OpenDroidRoutes.NOTIFICATION_HISTORY)

        val savedState = navController.saveState()
        assertNotNull(savedState)

        // restoreState must be applied before the graph, mirroring NavHost's own order.
        val restored = emptyController().apply {
            restoreState(savedState)
            attachGraph()
        }

        assertEquals(
            OpenDroidRoutes.NOTIFICATION_HISTORY,
            restored.currentDestination?.route
        )
        assertTrue(restored.popBackStack())
        assertEquals(OpenDroidRoutes.MAIN, restored.currentDestination?.route)
        assertFalse(restored.routeStack.contains(OpenDroidRoutes.SPLASH))
    }

    private companion object {
        /** The screens the dashboard opens, each with the name its route goes by in the graph. */
        val ROUTE_NAMES = mapOf(
            OpenDroidRoutes.BENCHMARK to "BENCHMARK",
            OpenDroidRoutes.PRIVACY_POLICY to "PRIVACY_POLICY",
            OpenDroidRoutes.TERMS_OF_USE to "TERMS_OF_USE",
            OpenDroidRoutes.HELP_CENTER to "HELP_CENTER",
            OpenDroidRoutes.LICENSE to "LICENSE",
            OpenDroidRoutes.ABOUT to "ABOUT",
            OpenDroidRoutes.NOTIFICATION_HISTORY to "NOTIFICATION_HISTORY",
            OpenDroidRoutes.PERMISSIONS to "PERMISSIONS",
            OpenDroidRoutes.CRASH_LOG to "CRASH_LOG",
            OpenDroidRoutes.ROUTINES to "ROUTINES",
            OpenDroidRoutes.PERSONA_CARD to "PERSONA_CARD",
            OpenDroidRoutes.PERSONA_PICTURES to "PERSONA_PICTURES",
            // Opened from her card screen, and going back the same way.
            OpenDroidRoutes.HER_DAY to "HER_DAY"
        )
        val SCREENS_OPENED_FROM_THE_DASHBOARD = ROUTE_NAMES.keys.toList()

        val ALL_ROUTES = listOf(
            OpenDroidRoutes.SPLASH,
            OpenDroidRoutes.ONBOARDING,
            OpenDroidRoutes.MAIN,
            OpenDroidRoutes.BENCHMARK,
            OpenDroidRoutes.PRIVACY_POLICY,
            OpenDroidRoutes.TERMS_OF_USE,
            OpenDroidRoutes.HELP_CENTER,
            OpenDroidRoutes.LICENSE,
            OpenDroidRoutes.ABOUT,
            OpenDroidRoutes.NOTIFICATION_HISTORY,
            OpenDroidRoutes.PERMISSIONS,
            OpenDroidRoutes.CRASH_LOG,
            OpenDroidRoutes.ROUTINES,
            OpenDroidRoutes.PERSONA_CARD,
            OpenDroidRoutes.PERSONA_PICTURES,
            OpenDroidRoutes.HER_DAY
        )
    }
}
