package com.vnrvjiet.attendancemonitor.ui.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.vnrvjiet.attendancemonitor.data.local.AppDatabase
import com.vnrvjiet.attendancemonitor.data.repository.SemesterRepository
import com.vnrvjiet.attendancemonitor.data.repository.SyncRepository
import com.vnrvjiet.attendancemonitor.ui.screens.setup.SemesterReviewDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Modifier
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.vnrvjiet.attendancemonitor.ui.components.BottomNavigationBar
import com.vnrvjiet.attendancemonitor.ui.components.DashboardTopBar
import com.vnrvjiet.attendancemonitor.ui.screens.dashboard.DashboardScreen
import com.vnrvjiet.attendancemonitor.ui.screens.history.HistoryScreen
import com.vnrvjiet.attendancemonitor.ui.screens.notifications.NotificationsScreen
import com.vnrvjiet.attendancemonitor.ui.screens.setup.SemesterSetupScreen
import com.vnrvjiet.attendancemonitor.ui.screens.settings.AboutScreen
import com.vnrvjiet.attendancemonitor.ui.screens.settings.LicensesScreen
import com.vnrvjiet.attendancemonitor.ui.screens.settings.PrivacyPolicyScreen
import com.vnrvjiet.attendancemonitor.ui.screens.settings.SettingsScreen
import com.vnrvjiet.attendancemonitor.ui.screens.timetable.TimetableSetupScreen
import com.vnrvjiet.attendancemonitor.ui.screens.statistics.StatisticsScreen
import com.vnrvjiet.attendancemonitor.ui.screens.sync.SyncStatusScreen
import com.vnrvjiet.attendancemonitor.util.safeNavigate
import com.vnrvjiet.attendancemonitor.util.safePopBackStack

@Composable
fun AppNavigation() {
    val navController = rememberNavController()
    val context = LocalContext.current.applicationContext
    val semesters = remember(context) { SemesterRepository(AppDatabase.getDatabase(context)) }
    val review by semesters.review.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()
    var reopenedKey by remember { mutableStateOf<String?>(null) }
    var reviewing by remember { mutableStateOf(false) }
    var reviewError by remember { mutableStateOf<String?>(null) }

    review?.takeIf { !it.postponed || reopenedKey == it.key }?.let { candidate ->
        fun submit(confirm: Boolean) {
            if (reviewing) return
            reviewing = true
            reviewError = null
            scope.launch {
                try {
                    val confirmed = withContext(Dispatchers.IO) {
                        SyncRepository.coordinator.withExclusiveAccess {
                            if (confirm) semesters.confirm(candidate.key) else {
                                semesters.postpone(candidate.key)
                                false
                            }
                        }
                    }
                    reopenedKey = null
                    if (confirmed) {
                        navController.navigate(Screen.TimetableSetup.route) {
                            popUpTo(Screen.Dashboard.route)
                            launchSingleTop = true
                        }
                    }
                    else if (confirm) reviewError = "The portal response changed. Review the latest subjects."
                } catch (exception: CancellationException) {
                    throw exception
                } catch (_: Exception) {
                    reviewError = "The semester could not be changed. Your current semester was preserved."
                } finally {
                    reviewing = false
                }
            }
        }
        SemesterReviewDialog(candidate, reviewing, reviewError, { submit(true) }, { submit(false) })
    }

    NavHost(
        navController = navController,
        startDestination = Screen.Dashboard.route
    ) {
        composable(Screen.Dashboard.route) {
            DashboardScaffold(
                navController = navController,
                currentScreen = Screen.Dashboard,
                onNavigateToSetup = { navController.safeNavigate(Screen.TimetableSetup.route) },
                onNavigateToRestore = { navController.safeNavigate(Screen.Settings.route) },
                onNavigateToLogin = { navController.safeNavigate(Screen.Settings.route) }
            )
        }
        composable(Screen.History.route) {
            DashboardScaffold(navController, Screen.History, {})
        }
        composable(Screen.Statistics.route) {
            DashboardScaffold(navController, Screen.Statistics, {})
        }
        composable(Screen.Notifications.route) {
            NotificationsScreen(
                onBack = { navController.safePopBackStack() },
                onSettingsClick = { navController.safeNavigate(Screen.Settings.route) }
            )
        }
        composable(Screen.SyncStatus.route) {
            SyncStatusScreen(
                onBack = { navController.safePopBackStack() },
                onNavigateToSetup = { navController.safeNavigate(Screen.SemesterSetup.route) },
                onReviewSemester = review?.let { candidate -> { reopenedKey = candidate.key; reviewError = null } }
            )
        }
        composable(Screen.SemesterSetup.route) {
            SemesterSetupScreen(onComplete = { navController.safePopBackStack() })
        }
        composable(Screen.TimetableSetup.route) {
            val canPop = navController.previousBackStackEntry != null
            TimetableSetupScreen(
                onComplete = { 
                    navController.safePopBackStack(Screen.Dashboard.route, false) 
                },
                onBack = if (canPop) { { navController.safePopBackStack() } } else null,
                onManageSubjects = { navController.safeNavigate(Screen.SemesterSetup.route) }
            )
        }
        composable(Screen.Settings.route) {
            SettingsScreen(
                onBack = { navController.safePopBackStack() },
                onManageTimetableClick = { navController.safeNavigate(Screen.TimetableSetup.route) },
                onAboutClick = { navController.safeNavigate(Screen.About.route) },
                onPrivacyPolicyClick = { navController.safeNavigate(Screen.PrivacyPolicy.route) },
                onLicensesClick = { navController.safeNavigate(Screen.Licenses.route) }
            )
        }
        composable(Screen.About.route) {
            AboutScreen(onBack = { navController.safePopBackStack() })
        }
        composable(Screen.PrivacyPolicy.route) {
            PrivacyPolicyScreen(onBack = { navController.safePopBackStack() })
        }
        composable(Screen.Licenses.route) {
            LicensesScreen(onBack = { navController.safePopBackStack() })
        }
    }
}

@Composable
fun DashboardScaffold(
    navController: androidx.navigation.NavHostController,
    currentScreen: Screen,
    onNavigateToSetup: () -> Unit = {},
    onNavigateToRestore: () -> Unit = {},
    onNavigateToLogin: () -> Unit = {}
) {
    Scaffold(
        topBar = {
            DashboardTopBar(
                onSyncClick = { 
                    navController.safeNavigate(Screen.SyncStatus.route) {
                        launchSingleTop = true
                    }
                },
                onNotificationClick = { 
                    navController.safeNavigate(Screen.Notifications.route) {
                        launchSingleTop = true
                    }
                }
            )
        },
        bottomBar = {
            BottomNavigationBar(navController = navController)
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (currentScreen) {
                Screen.Dashboard -> DashboardScreen(
                    onNavigateToSetup = onNavigateToSetup,
                    onNavigateToRestore = onNavigateToRestore,
                    onNavigateToLogin = onNavigateToLogin
                )
                Screen.History -> HistoryScreen()
                Screen.Statistics -> StatisticsScreen()
                else -> DashboardScreen(onNavigateToSetup = {}, onNavigateToRestore = {}, onNavigateToLogin = {})
            }
        }
    }
}
