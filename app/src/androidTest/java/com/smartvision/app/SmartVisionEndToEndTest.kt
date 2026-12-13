package com.smartvision.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SmartVisionEndToEndTest {

    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    @Test
    fun fourPrimaryTabsAndAboutNavigationShowRealDisconnectedStates() {
        rule.waitUntil(timeoutMillis = 8_000L) {
            rule.onAllNodesWithText("Start Assistance").fetchSemanticsNodes().isNotEmpty()
        }

        // Screen 1: Home
        rule.onNodeWithText(
            "SmartVision glasses are not connected. Connect your device to start environmental assistance."
        ).assertIsDisplayed()
        rule.onNodeWithText("Start Assistance").assertIsDisplayed()
        rule.onNodeWithContentDescription("Navigate. Pedestrian walking directions in Google Maps")
            .performScrollTo()
            .assertIsDisplayed()
        rule.onNodeWithText("Voice Command").performScrollTo().assertIsDisplayed()

        // Screen 2: Devices via Connect Glasses action
        rule.onNodeWithText("Connect Glasses").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("SmartVision Glasses (Wi-Fi)").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("192.168.55.21").assertIsDisplayed()
        rule.onNodeWithText("Open Android Bluetooth Settings").performScrollTo().assertIsDisplayed()

        // Screen 3: Navigate tab
        rule.onNodeWithText("Navigate").performClick()
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("Walking Navigation").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Open Google Maps").performScrollTo().assertIsDisplayed()

        // Screen 4: Hardware Test tab
        rule.onNodeWithText("Test").performClick()
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("Run All Tests").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Run All Tests").performScrollTo().assertIsDisplayed()

        // Toolbar About SmartVision -> Back
        rule.onNodeWithContentDescription("About SmartVision").performClick()
        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("Empowering Independent Mobility Through Intelligent Vision.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        rule.onNodeWithText("Empowering Independent Mobility Through Intelligent Vision.").assertIsDisplayed()
        rule.onNodeWithContentDescription("Back").performClick()

        rule.waitUntil(timeoutMillis = 5_000L) {
            rule.onAllNodesWithText("Run All Tests").fetchSemanticsNodes().isNotEmpty()
        }
    }
}
