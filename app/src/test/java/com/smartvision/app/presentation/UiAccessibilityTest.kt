package com.smartvision.app.presentation

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.LargeAccessibleActionCard
import com.smartvision.app.presentation.theme.SmartVisionTheme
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
            SmartVisionTheme {
                Column {
                    ConnectionStatusBadge(ConnectionState.LIVE)
                    ConnectionStatusBadge(ConnectionState.DISCONNECTED)
                    LargeAccessibleActionCard(
                        title = "Start Assistance",
                        subtitle = "Real-time object, distance, and motion warnings",
                        icon = Icons.AutoMirrored.Filled.DirectionsWalk,
                        onClick = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("Start Assistance").assertIsDisplayed()
        composeRule.onNodeWithText("Connected").assertIsDisplayed()
        composeRule.onNodeWithText("Not Connected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Status: Connected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Status: Not Connected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            "Start Assistance. Real-time object, distance, and motion warnings"
        ).assertIsDisplayed()
    }
}
