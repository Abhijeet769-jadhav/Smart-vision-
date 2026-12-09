package com.smartvision.app.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.LargeAccessibleActionCard
import com.smartvision.app.presentation.components.SimulationBanner
import com.smartvision.app.presentation.theme.SmartVisionTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DirectionsWalk
import androidx.compose.foundation.layout.Column
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE)
class UiAccessibilityTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersAccessibleComponentsAndSemantics() {
        composeRule.setContent {
            SmartVisionTheme(highContrast = true, largeTypography = true) {
                Column {
                    SimulationBanner("Mode: Full Simulation — SIMULATED")
                    ConnectionStatusBadge(ConnectionState.SIMULATED)
                    LargeAccessibleActionCard(
                        title = "START WALKING ASSISTANCE",
                        subtitle = "Object and obstacle monitoring",
                        icon = Icons.Default.DirectionsWalk,
                        onClick = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("START WALKING ASSISTANCE").assertIsDisplayed()
        composeRule.onNodeWithText("Simulated").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Status: Simulated").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            "START WALKING ASSISTANCE. Object and obstacle monitoring"
        ).assertIsDisplayed()
    }
}
