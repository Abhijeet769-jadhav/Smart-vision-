package com.smartvision.app.presentation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Navigation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.smartvision.app.presentation.assistance.WalkingAssistanceScreen
import com.smartvision.app.presentation.camera.LiveCameraAiScreen
import com.smartvision.app.presentation.devices.DevicesScreen
import com.smartvision.app.presentation.diagnostics.DiagnosticsScreen
import com.smartvision.app.presentation.hardwarelab.HardwareLabScreen
import com.smartvision.app.presentation.home.HomeScreen
import com.smartvision.app.presentation.navigation.NavigationScreen
import com.smartvision.app.presentation.onboarding.FirstTimeSetupScreen
import com.smartvision.app.presentation.onboarding.SplashScreen
import com.smartvision.app.presentation.sensors.SensorMonitorScreen
import com.smartvision.app.presentation.settings.AboutSmartVisionScreen
import com.smartvision.app.presentation.settings.SettingsScreen
import com.smartvision.app.presentation.theme.SmartVisionTheme
import com.smartvision.app.presentation.voice.VoiceAssistantScreen

object SmartVisionRoute {
    const val SPLASH = "splash"
    const val ONBOARDING = "onboarding"
    const val HOME = "home"
    const val DEVICES = "devices"
    const val ASSISTANCE = "assistance"
    const val LIVE_CAMERA = "live_camera"
    const val SENSOR_MONITOR = "sensor_monitor"
    const val NAVIGATE = "navigate"
    const val VOICE = "voice"
    const val SETTINGS = "settings"
    const val HARDWARE_LAB = "hardware_lab"
    const val DIAGNOSTICS = "diagnostics"
    const val ABOUT = "about"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartVisionApp(viewModel: SmartVisionViewModel = hiltViewModel()) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: SmartVisionRoute.SPLASH

    val primaryTabs = listOf(
        Triple(SmartVisionRoute.HOME, "Home", Icons.Default.Home),
        Triple(SmartVisionRoute.DEVICES, "Devices", Icons.Default.Bluetooth),
        Triple(SmartVisionRoute.NAVIGATE, "Navigate", Icons.Default.Navigation),
        Triple(SmartVisionRoute.SETTINGS, "Settings", Icons.Default.Settings)
    )
    val showBottomBar = currentRoute in primaryTabs.map { it.first }
    val showTopBack = currentRoute in setOf(
        SmartVisionRoute.ASSISTANCE,
        SmartVisionRoute.LIVE_CAMERA,
        SmartVisionRoute.SENSOR_MONITOR,
        SmartVisionRoute.VOICE,
        SmartVisionRoute.HARDWARE_LAB,
        SmartVisionRoute.DIAGNOSTICS,
        SmartVisionRoute.ABOUT
    )

    SmartVisionTheme(
        themeMode = settings.themeMode,
        highContrast = settings.highContrastMode,
        largeTypography = settings.largeTypographyMode
    ) {
        Scaffold(
            topBar = {
                if (showTopBack) {
                    TopAppBar(
                        title = {
                            Text(
                                when (currentRoute) {
                                    SmartVisionRoute.ASSISTANCE -> "Walking Assistance"
                                    SmartVisionRoute.LIVE_CAMERA -> "Live Camera & AI"
                                    SmartVisionRoute.SENSOR_MONITOR -> "Sensor Monitor"
                                    SmartVisionRoute.VOICE -> "Voice Command"
                                    SmartVisionRoute.HARDWARE_LAB -> "Hardware Testing Lab"
                                    SmartVisionRoute.DIAGNOSTICS -> "Developer Diagnostics"
                                    SmartVisionRoute.ABOUT -> "About SmartVision"
                                    else -> "SmartVision"
                                }
                            )
                        },
                        navigationIcon = {
                            IconButton(onClick = { navController.popBackStack() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        }
                    )
                }
            },
            bottomBar = {
                if (showBottomBar) {
                    NavigationBar {
                        primaryTabs.forEach { (route, label, icon) ->
                            NavigationBarItem(
                                selected = currentRoute == route,
                                onClick = {
                                    navController.navigate(route) {
                                        popUpTo(navController.graph.findStartDestination().id) {
                                            saveState = true
                                        }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(icon, contentDescription = label) },
                                label = { Text(label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            NavHost(
                navController = navController,
                startDestination = SmartVisionRoute.SPLASH,
                modifier = Modifier.padding(innerPadding)
            ) {
                composable(SmartVisionRoute.SPLASH) {
                    SplashScreen(viewModel) { done ->
                        val next = if (done) SmartVisionRoute.HOME else SmartVisionRoute.ONBOARDING
                        navController.navigate(next) {
                            popUpTo(SmartVisionRoute.SPLASH) { inclusive = true }
                        }
                    }
                }
                composable(SmartVisionRoute.ONBOARDING) {
                    FirstTimeSetupScreen(viewModel) {
                        navController.navigate(SmartVisionRoute.HOME) {
                            popUpTo(SmartVisionRoute.ONBOARDING) { inclusive = true }
                        }
                    }
                }
                composable(SmartVisionRoute.HOME) {
                    HomeScreen(
                        viewModel = viewModel,
                        onOpenAssistance = { navController.navigate(SmartVisionRoute.ASSISTANCE) },
                        onOpenNavigate = { navController.navigate(SmartVisionRoute.NAVIGATE) },
                        onOpenVoice = { navController.navigate(SmartVisionRoute.VOICE) },
                        onOpenLiveCamera = { navController.navigate(SmartVisionRoute.LIVE_CAMERA) },
                        onOpenSensorMonitor = { navController.navigate(SmartVisionRoute.SENSOR_MONITOR) },
                        onOpenDevices = { navController.navigate(SmartVisionRoute.DEVICES) },
                        onOpenSettings = { navController.navigate(SmartVisionRoute.SETTINGS) }
                    )
                }
                composable(SmartVisionRoute.DEVICES) {
                    DevicesScreen(viewModel)
                }
                composable(SmartVisionRoute.ASSISTANCE) {
                    WalkingAssistanceScreen(viewModel)
                }
                composable(SmartVisionRoute.LIVE_CAMERA) {
                    LiveCameraAiScreen(viewModel)
                }
                composable(SmartVisionRoute.SENSOR_MONITOR) {
                    SensorMonitorScreen(viewModel)
                }
                composable(SmartVisionRoute.NAVIGATE) {
                    NavigationScreen(
                        viewModel = viewModel,
                        onOpenVoice = { navController.navigate(SmartVisionRoute.VOICE) }
                    )
                }
                composable(SmartVisionRoute.VOICE) {
                    VoiceAssistantScreen(viewModel)
                }
                composable(SmartVisionRoute.SETTINGS) {
                    SettingsScreen(
                        viewModel = viewModel,
                        onOpenHardwareLab = { navController.navigate(SmartVisionRoute.HARDWARE_LAB) },
                        onOpenDiagnostics = { navController.navigate(SmartVisionRoute.DIAGNOSTICS) },
                        onOpenAbout = { navController.navigate(SmartVisionRoute.ABOUT) }
                    )
                }
                composable(SmartVisionRoute.HARDWARE_LAB) {
                    HardwareLabScreen(viewModel)
                }
                composable(SmartVisionRoute.DIAGNOSTICS) {
                    DiagnosticsScreen(viewModel)
                }
                composable(SmartVisionRoute.ABOUT) {
                    AboutSmartVisionScreen()
                }
            }
        }
    }
}
