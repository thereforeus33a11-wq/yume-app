package com.opendroid.ai.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.draw.scale
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.opendroid.ai.ui.screens.*
import com.opendroid.ai.ui.theme.*
import com.opendroid.ai.ui.viewmodel.*

/**
 * Route names of the top-level navigation graph.
 *
 * Kept next to [navigateAfterSplash] and [navigateAfterOnboarding] so the back-stack
 * rules of the entry flow can be exercised without composing the screens themselves.
 */
object OpenDroidRoutes {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val MAIN = "main"
    const val BENCHMARK = "benchmark"
    const val PRIVACY_POLICY = "privacy_policy"
    const val TERMS_OF_USE = "terms_of_use"
    const val HELP_CENTER = "help_center"
    const val LICENSE = "license"
    const val ABOUT = "about"
    const val NOTIFICATION_HISTORY = "notification_history"
    const val PERMISSIONS = "permissions"
    const val CRASH_LOG = "crash_log"
    const val ROUTINES = "routines"
    const val PERSONA_CARD = "persona_card"
    const val PERSONA_PICTURES = "persona_pictures"
    const val PICTURE_MODELS = "picture_models"
    const val REFERENCE_SHEETS = "reference_sheets"
    const val BRAIN_TRIAL = "brain_trial"
    const val BRAIN_MEASURE = "brain_measure"
    const val HER_PHONE = "her_phone"
    const val HER_ACCESS = "her_access"
    const val HER_SETUP = "her_setup"
    const val HER_DAY = "her_day"
}

/**
 * Leaves the splash screen for onboarding or the main dashboard, dropping splash from the
 * back stack so system back from the first real screen exits the app instead of replaying it.
 */
fun NavHostController.navigateAfterSplash(isOnboardingCompleted: Boolean) {
    val destination = if (isOnboardingCompleted) OpenDroidRoutes.MAIN else OpenDroidRoutes.ONBOARDING
    navigate(destination) {
        popUpTo(OpenDroidRoutes.SPLASH) { inclusive = true }
    }
}

/** Enters the dashboard after onboarding, so back never returns to the completed flow. */
fun NavHostController.navigateAfterOnboarding() {
    navigate(OpenDroidRoutes.MAIN) {
        popUpTo(OpenDroidRoutes.ONBOARDING) { inclusive = true }
    }
}

/**
 * Goes back from the screen [route], and from nothing else. A plain popBackStack() pops
 * whatever is on top: the back arrow tapped twice in quick succession pops the screen
 * and then the dashboard under it, and what is left is an empty screen with no way
 * back. Popped by name, the second tap finds the screen gone and does nothing. Every
 * screen that is opened from the dashboard goes back this way.
 */
fun NavHostController.leave(route: String): Boolean = popBackStack(route, inclusive = true)

@Composable
fun OpenDroidNavigation(
    navController: NavHostController = rememberNavController(),
    /** Opened from the long-press of her quick-settings tile: the dashboard starts on Settings. */
    startOnSettings: Boolean = false
) {
    NavHost(
        navController = navController,
        startDestination = OpenDroidRoutes.SPLASH,
        modifier = Modifier.fillMaxSize().background(AppTheme.colors.background),
        enterTransition = {
            fadeIn(animationSpec = tween(300)) + slideIntoContainer(
                AnimatedContentTransitionScope.SlideDirection.Start,
                animationSpec = tween(300, easing = FastOutSlowInEasing)
            )
        },
        exitTransition = {
            fadeOut(animationSpec = tween(250)) + slideOutOfContainer(
                AnimatedContentTransitionScope.SlideDirection.Start,
                targetOffset = { it / 4 },
                animationSpec = tween(250, easing = FastOutSlowInEasing)
            )
        },
        popEnterTransition = {
            fadeIn(animationSpec = tween(300)) + slideIntoContainer(
                AnimatedContentTransitionScope.SlideDirection.End,
                initialOffset = { it / 4 },
                animationSpec = tween(300, easing = FastOutSlowInEasing)
            )
        },
        popExitTransition = {
            fadeOut(animationSpec = tween(250)) + slideOutOfContainer(
                AnimatedContentTransitionScope.SlideDirection.End,
                animationSpec = tween(250, easing = FastOutSlowInEasing)
            )
        }
    ) {
        composable(OpenDroidRoutes.SPLASH) {
            val startupViewModel: StartupViewModel = hiltViewModel()
            val startDestination by startupViewModel.startDestination.collectAsState()
            var splashFinished by remember { mutableStateOf(false) }

            SplashScreen(onNavigateNext = { splashFinished = true })

            // The destination is decided off the main thread, so wait for both the animation and
            // the decrypted profile check rather than guessing a route.
            LaunchedEffect(splashFinished, startDestination) {
                val destination = startDestination
                if (splashFinished && destination != null) {
                    navController.navigateAfterSplash(
                        isOnboardingCompleted = destination == StartDestination.MAIN
                    )
                }
            }
        }

        composable(OpenDroidRoutes.ONBOARDING) {
            OnboardingScreen(
                onFinished = { navController.navigateAfterOnboarding() }
            )
        }

        composable(OpenDroidRoutes.MAIN) {
            MainDashboard(
                onNavigateToBenchmark = {
                    navController.navigate(OpenDroidRoutes.BENCHMARK)
                },
                onNavigateToPrivacyPolicy = {
                    navController.navigate(OpenDroidRoutes.PRIVACY_POLICY)
                },
                onNavigateToTermsOfUse = {
                    navController.navigate(OpenDroidRoutes.TERMS_OF_USE)
                },
                onNavigateToHelpCenter = {
                    navController.navigate(OpenDroidRoutes.HELP_CENTER)
                },
                onNavigateToLicense = {
                    navController.navigate(OpenDroidRoutes.LICENSE)
                },
                onNavigateToAbout = {
                    navController.navigate(OpenDroidRoutes.ABOUT)
                },
                onNavigateToNotificationHistory = {
                    navController.navigate(OpenDroidRoutes.NOTIFICATION_HISTORY)
                },
                onNavigateToPermissions = {
                    navController.navigate(OpenDroidRoutes.PERMISSIONS)
                },
                onNavigateToCrashLog = {
                    navController.navigate(OpenDroidRoutes.CRASH_LOG)
                },
                onNavigateToRoutines = {
                    navController.navigate(OpenDroidRoutes.ROUTINES)
                },
                onNavigateToPersonaCard = {
                    navController.navigate(OpenDroidRoutes.PERSONA_CARD)
                },
                onNavigateToPersonaPictures = {
                    navController.navigate(OpenDroidRoutes.PERSONA_PICTURES)
                },
                onNavigateToPictureModels = {
                    navController.navigate(OpenDroidRoutes.PICTURE_MODELS)
                },
                onNavigateToBrainTrial = {
                    navController.navigate(OpenDroidRoutes.BRAIN_TRIAL)
                },
                onNavigateToHerPhone = {
                    navController.navigate(OpenDroidRoutes.HER_PHONE)
                },
                onNavigateToReferenceSheets = {
                    navController.navigate(OpenDroidRoutes.REFERENCE_SHEETS)
                },
                startOnSettings = startOnSettings
            )
        }

        composable(OpenDroidRoutes.PERSONA_CARD) {
            val personaViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.PersonaViewModel>()
            com.opendroid.ai.ui.screens.PersonaCardScreen(
                viewModel = personaViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.PERSONA_CARD) },
                onOpenHerDay = { navController.navigate(OpenDroidRoutes.HER_DAY) }
            )
        }

        composable(OpenDroidRoutes.HER_DAY) {
            val herDayViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.HerDayViewModel>()
            com.opendroid.ai.ui.screens.HerDayScreen(
                viewModel = herDayViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.HER_DAY) }
            )
        }

        composable(OpenDroidRoutes.PERSONA_PICTURES) {
            val picturesViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.PersonaPicturesViewModel>()
            com.opendroid.ai.ui.screens.PersonaPicturesScreen(
                viewModel = picturesViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.PERSONA_PICTURES) }
            )
        }

        composable(OpenDroidRoutes.PICTURE_MODELS) {
            val pictureModelsViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.PictureModelsViewModel>()
            com.opendroid.ai.ui.screens.PictureModelsScreen(
                viewModel = pictureModelsViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.PICTURE_MODELS) }
            )
        }

        composable(OpenDroidRoutes.REFERENCE_SHEETS) {
            val referenceSheetsViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.ReferenceSheetsViewModel>()
            com.opendroid.ai.ui.screens.ReferenceSheetsScreen(
                viewModel = referenceSheetsViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.REFERENCE_SHEETS) }
            )
        }

        composable(OpenDroidRoutes.BRAIN_TRIAL) {
            val brainTrialViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.BrainTrialViewModel>()
            com.opendroid.ai.ui.screens.BrainTrialScreen(
                viewModel = brainTrialViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.BRAIN_TRIAL) },
                onMeasure = { navController.navigate(OpenDroidRoutes.BRAIN_MEASURE) }
            )
        }

        composable(OpenDroidRoutes.HER_PHONE) {
            val herPhoneViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.HerPhoneViewModel>()
            com.opendroid.ai.ui.screens.HerPhoneScreen(
                viewModel = herPhoneViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.HER_PHONE) },
                onAccess = { navController.navigate(OpenDroidRoutes.HER_ACCESS) },
                onSetup = { navController.navigate(OpenDroidRoutes.HER_SETUP) }
            )
        }

        composable(OpenDroidRoutes.HER_ACCESS) {
            val herPhoneViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.HerPhoneViewModel>()
            com.opendroid.ai.ui.screens.HerAccessScreen(viewModel = herPhoneViewModel, onNavigateBack = { navController.leave(OpenDroidRoutes.HER_ACCESS) })
        }

        composable(OpenDroidRoutes.HER_SETUP) {
            val herPhoneViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.HerPhoneViewModel>()
            com.opendroid.ai.ui.screens.HerSetupScreen(viewModel = herPhoneViewModel, onNavigateBack = { navController.leave(OpenDroidRoutes.HER_SETUP) })
        }

        composable(OpenDroidRoutes.BRAIN_MEASURE) {
            val brainMeasureViewModel = hiltViewModel<com.opendroid.ai.ui.viewmodel.BrainMeasureViewModel>()
            com.opendroid.ai.ui.screens.BrainMeasureScreen(
                viewModel = brainMeasureViewModel,
                onNavigateBack = { navController.leave(OpenDroidRoutes.BRAIN_MEASURE) }
            )
        }

        composable(OpenDroidRoutes.BENCHMARK) {
            val settingsViewModel: SettingsViewModel = hiltViewModel()
            BenchmarkScreen(
                viewModel = settingsViewModel,
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.BENCHMARK)
                }
            )
        }

        composable(OpenDroidRoutes.PRIVACY_POLICY) {
            PrivacyPolicyScreen(
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.PRIVACY_POLICY)
                }
            )
        }

        composable(OpenDroidRoutes.ABOUT) {
            AboutScreen(
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.ABOUT)
                }
            )
        }

        composable(OpenDroidRoutes.TERMS_OF_USE) {
            TermsOfUseScreen(
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.TERMS_OF_USE)
                }
            )
        }

        composable(OpenDroidRoutes.HELP_CENTER) {
            HelpCenterScreen(
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.HELP_CENTER)
                }
            )
        }

        composable(OpenDroidRoutes.LICENSE) {
            LicenseScreen(
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.LICENSE)
                }
            )
        }

        composable(OpenDroidRoutes.NOTIFICATION_HISTORY) {
            val historyViewModel = hiltViewModel<NotificationHistoryViewModel>()
            NotificationHistoryScreen(
                notificationDao = historyViewModel.notificationDao,
                onClearAll = historyViewModel::clearAll,
                onBack = {
                    navController.leave(OpenDroidRoutes.NOTIFICATION_HISTORY)
                }
            )
        }

        composable(OpenDroidRoutes.PERMISSIONS) {
            PermissionsScreen(
                onNavigateBack = {
                    navController.leave(OpenDroidRoutes.PERMISSIONS)
                }
            )
        }

        composable(OpenDroidRoutes.CRASH_LOG) {
            CrashLogScreen(
                viewModel = hiltViewModel(),
                onBack = {
                    navController.leave(OpenDroidRoutes.CRASH_LOG)
                }
            )
        }

        composable(OpenDroidRoutes.ROUTINES) {
            val routineViewModel: com.opendroid.ai.ui.viewmodel.RoutineViewModel = hiltViewModel()
            com.opendroid.ai.ui.screens.RoutinesScreen(
                viewModel = routineViewModel,
                onBack = {
                    navController.leave(OpenDroidRoutes.ROUTINES)
                }
            )
        }
    }
}

sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    object Chat : Screen("chat", "Chat", Icons.Default.Chat)
    object Mind : Screen("mind", "Mind", Icons.Default.Favorite)
    object Plan : Screen("plan", "Plan", Icons.Default.List)
    object Memory : Screen("memory", "Memory", Icons.Default.Star)
    object Social : Screen("social", "Social", Icons.Default.Share)
    object Macros : Screen("macros", "Macros", Icons.Default.Build)
    object History : Screen("history", "Logs", Icons.Default.History)
    object Settings : Screen("settings", "Settings", Icons.Default.Settings)
}

/** The tabs of the dashboard, in the order the bar shows them. */
internal val DASHBOARD_TABS: List<Screen> = listOf(
    Screen.Chat,
    Screen.Mind,
    Screen.Plan,
    Screen.Memory,
    Screen.Social,
    Screen.Macros,
    Screen.History,
    Screen.Settings
)

/** The tab with [route]; a route no tab has is the Chat tab, where the dashboard starts. */
internal fun dashboardTab(route: String?): Screen = DASHBOARD_TABS.firstOrNull { it.route == route } ?: Screen.Chat

/** Keeps the chosen tab by its route, which is all that can be saved of it. */
internal val DashboardTabSaver: Saver<Screen, String> = Saver(save = { it.route }, restore = { dashboardTab(it) })

@Composable
fun MainDashboard(
    onNavigateToBenchmark: () -> Unit,
    onNavigateToPrivacyPolicy: () -> Unit,
    onNavigateToTermsOfUse: () -> Unit,
    onNavigateToHelpCenter: () -> Unit,
    onNavigateToLicense: () -> Unit,
    onNavigateToAbout: () -> Unit,
    onNavigateToNotificationHistory: () -> Unit = {},
    onNavigateToPermissions: () -> Unit = {},
    onNavigateToCrashLog: () -> Unit = {},
    onNavigateToRoutines: () -> Unit = {},
    onNavigateToPersonaCard: () -> Unit = {},
    onNavigateToPersonaPictures: () -> Unit = {},
    onNavigateToPictureModels: () -> Unit = {},
    onNavigateToBrainTrial: () -> Unit = {},
    onNavigateToHerPhone: () -> Unit = {},
    onNavigateToReferenceSheets: () -> Unit = {},
    startOnSettings: Boolean = false
) {
    val context = LocalContext.current

    // The service is started, from the front, on every resume, whatever is granted: if it
    // was not running (a refused start, the process gone) it runs again, and if the
    // microphone or the camera was granted meanwhile (from Settings > Permissions, say) it
    // takes that type now, with no app restart. A start of a running service changes
    // nothing else (OpenDroidService.onStartCommand). A resume is not him opening her: it
    // passes her gate, and starts nothing while she sleeps by his Stop (HisOpening, I17).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                com.opendroid.ai.core.service.OpenDroidService.start(context, fromForeground = true)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Saved, not only remembered: the dashboard leaves the composition while another
    // screen is on top, and is made anew on a rotation. With plain remember, coming back
    // from the character card or her pictures landed on the Chat tab every time.
    var currentTab by rememberSaveable(stateSaver = DashboardTabSaver) { mutableStateOf<Screen>(Screen.Chat) }
    // The long-press of her tile opens Settings, once: coming back from another screen keeps the tab he chose.
    var startTabTaken by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(startOnSettings) {
        if (startOnSettings && !startTabTaken) currentTab = Screen.Settings
        startTabTaken = true
    }

    val chatViewModel: ChatViewModel = hiltViewModel()
    val planViewModel: PlanViewModel = hiltViewModel()
    val memoryViewModel: MemoryViewModel = hiltViewModel()
    val socialViewModel: SocialViewModel = hiltViewModel()
    val macroViewModel: MacroViewModel = hiltViewModel()
    val historyViewModel: HistoryViewModel = hiltViewModel()
    val settingsViewModel: SettingsViewModel = hiltViewModel()

    val tabs = DASHBOARD_TABS

    Scaffold(
        bottomBar = {
            NavigationBar(
                containerColor = AppTheme.colors.surface,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                    .border(1.dp, AppTheme.colors.borderColor, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)),
                tonalElevation = 6.dp
            ) {
                tabs.forEach { tab ->
                    val isSelected = currentTab == tab
                    val iconScale by animateFloatAsState(
                        targetValue = if (isSelected) 1.15f else 1.0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessLow
                        ),
                        label = "tabIconScale"
                    )
                    NavigationBarItem(
                        selected = isSelected,
                        onClick = { currentTab = tab },
                        icon = {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = tab.title,
                                modifier = Modifier.scale(iconScale),
                                tint = if (isSelected) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary
                            )
                        },
                        label = {
                            Text(
                                text = tab.title,
                                fontSize = 10.sp,
                                color = if (isSelected) AppTheme.colors.textPrimary else AppTheme.colors.textSecondary,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            indicatorColor = AppTheme.colors.textPrimary.copy(alpha = 0.08f),
                            selectedIconColor = AppTheme.colors.textPrimary,
                            unselectedIconColor = AppTheme.colors.textSecondary,
                            selectedTextColor = AppTheme.colors.textPrimary,
                            unselectedTextColor = AppTheme.colors.textSecondary
                        )
                    )
                }
            }
        },
        containerColor = AppTheme.colors.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .consumeWindowInsets(paddingValues)
        ) {
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    (fadeIn(animationSpec = tween(220)) + scaleIn(initialScale = 0.98f, animationSpec = tween(220)))
                        .togetherWith(fadeOut(animationSpec = tween(180)))
                },
                label = "DashboardTabTransition"
            ) { tab ->
                when (tab) {
                    Screen.Chat -> androidx.compose.foundation.layout.Column {
                        com.opendroid.ai.ui.screens.MindStrip(onOpen = { currentTab = Screen.Mind })
                        androidx.compose.foundation.layout.Box(modifier = Modifier.weight(1f)) {
                            ChatScreen(
                                viewModel = chatViewModel,
                                onOpenSettings = { currentTab = Screen.Settings }
                            )
                        }
                    }
                    Screen.Mind -> com.opendroid.ai.ui.screens.MindScreen()
                    Screen.Plan -> PlanScreen(viewModel = planViewModel)
                    Screen.Memory -> MemoryScreen(viewModel = memoryViewModel)
                    Screen.Social -> SocialScreen(viewModel = socialViewModel)
                    Screen.Macros -> MacrosScreen(
                        viewModel = macroViewModel,
                        onNavigateToRoutines = onNavigateToRoutines
                    )
                    Screen.History -> LogsScreen(viewModel = historyViewModel)
                    Screen.Settings -> SettingsScreen(
                        viewModel = settingsViewModel,
                        onNavigateToBenchmark = onNavigateToBenchmark,
                        onNavigateToPrivacyPolicy = onNavigateToPrivacyPolicy,
                        onNavigateToTermsOfUse = onNavigateToTermsOfUse,
                        onNavigateToHelpCenter = onNavigateToHelpCenter,
                        onNavigateToLicense = onNavigateToLicense,
                        onNavigateToAbout = onNavigateToAbout,
                        onNavigateToNotificationHistory = onNavigateToNotificationHistory,
                        onNavigateToPermissions = onNavigateToPermissions,
                        onNavigateToCrashLog = onNavigateToCrashLog,
                        onNavigateToRoutines = onNavigateToRoutines,
                        onNavigateToPersonaCard = onNavigateToPersonaCard,
                        onNavigateToPersonaPictures = onNavigateToPersonaPictures,
                        onNavigateToPictureModels = onNavigateToPictureModels,
                        onNavigateToBrainTrial = onNavigateToBrainTrial,
                        onNavigateToHerPhone = onNavigateToHerPhone,
                        onNavigateToReferenceSheets = onNavigateToReferenceSheets
                    )
                }
            }
        }
    }
}
