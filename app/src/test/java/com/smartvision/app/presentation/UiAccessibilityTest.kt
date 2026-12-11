package com.smartvision.app.presentation

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.smartvision.app.domain.models.ConnectionState
import com.smartvision.app.presentation.components.ConnectionStatusBadge
import com.smartvision.app.presentation.components.LargeAccessibleActionCard
import com.smartvision.app.presentation.theme.SmartVisionTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DirectionsWalk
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
                    ConnectionStatusBadge(ConnectionState.LIVE)
                    ConnectionStatusBadge(ConnectionState.DISCONNECTED)
                    LargeAccessibleActionCard(
                        title = "START ASSISTANCE",
                        subtitle = "Object, distance, and motion awareness",
                        icon = Icons.AutoMirrored.Filled.DirectionsWalk,
                        onClick = {}
                    )
                }
            }
        }

        composeRule.onNodeWithText("START ASSISTANCE").assertIsDisplayed()
        composeRule.onNodeWithText("Connected").assertIsDisplayed()
        composeRule.onNodeWithText("Not Connected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Status: Connected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Status: Not Connected").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(
            "START ASSISTANCE. Object, distance, and motion awareness"
        ).assertIsDisplayed()
    }
}
