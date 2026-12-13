package com.smartvision.app.presentation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Navigation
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
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.smartvision.app.presentation.devices.DevicesScreen
import com.smartvision.app.presentation.hardwarelab.HardwareLabScreen
import com.smartvision.app.presentation.home.HomeScreen
import com.smartvision.app.presentation.navigation.NavigationScreen
import com.smartvision.app.presentation.settings.AboutSmartVisionScreen
import com.smartvision.app.presentation.theme.SmartVisionTheme

object SmartVisionRoute {
    const val HOME = "home"
    const val DEVICES = "devices"
    const val NAVIGATION = "navigation"
    const val HARDWARE_TEST = "hardware_test"
    const val ABOUT = "about"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmartVisionApp(viewModel: SmartVisionViewModel = hiltViewModel()) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route ?: SmartVisionRoute.HOME

    val primaryTabs = listOf(
        Triple(SmartVisionRoute.HOME, "Home", Icons.Default.Home),
        Triple(SmartVisionRoute.DEVICES, "Devices", Icons.Default.Devices),
        Triple(SmartVisionRoute.NAVIGATION, "Navigate", Icons.Default.Navigation),
        Triple(SmartVisionRoute.HARDWARE_TEST, "Test", Icons.Default.Build)
    )
    val isPrimary = currentRoute in primaryTabs.map { it.first }

    SmartVisionTheme {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            when (currentRoute) {
                                SmartVisionRoute.DEVICES -> "Devices"
                                SmartVisionRoute.NAVIGATION -> "Navigation"
                                SmartVisionRoute.HARDWARE_TEST -> "Hardware Test"
                                SmartVisionRoute.ABOUT -> "About SmartVision"
                                else -> "SmartVision"
                            }
                        )
                    },
                    navigationIcon = {
                        if (!isPrimary) {
                            IconButton(onClick = { navController.popBackStack() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        }
                    },
                    actions = {
                        if (isPrimary) {
                            IconButton(onClick = { navController.navigate(SmartVisionRoute.ABOUT) }) {
                                Icon(Icons.Default.Info, contentDescription = "About SmartVision")
                            }
                        }
                    }
                )
            },
            bottomBar = {
                if (isPrimary) {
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
                startDestination = SmartVisionRoute.HOME,
                modifier = Modifier.padding(innerPadding)
            ) {
                composable(SmartVisionRoute.HOME) {
                    HomeScreen(
                        viewModel = viewModel,
                        onOpenNavigate = { navController.navigate(SmartVisionRoute.NAVIGATION) },
                        onOpenDevices = { navController.navigate(SmartVisionRoute.DEVICES) }
                    )
                }
                composable(SmartVisionRoute.DEVICES) {
                    DevicesScreen(viewModel = viewModel)
                }
                composable(SmartVisionRoute.NAVIGATION) {
                    NavigationScreen(viewModel = viewModel)
                }
                composable(SmartVisionRoute.HARDWARE_TEST) {
                    HardwareLabScreen(viewModel = viewModel)
                }
                composable(SmartVisionRoute.ABOUT) {
                    AboutSmartVisionScreen()
                }
            }
        }
    }
}
