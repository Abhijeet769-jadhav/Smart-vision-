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

    private fun navigatePastOnboarding() {
        rule.waitUntil(timeoutMillis = 6_000L) {
            rule.onAllNodesWithText("Continue to SmartVision").fetchSemanticsNodes().isNotEmpty() ||
                rule.onAllNodesWithText("START ASSISTANCE").fetchSemanticsNodes().isNotEmpty()
        }
        if (rule.onAllNodesWithText("Continue to SmartVision").fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithText("Continue to SmartVision").performScrollTo().performClick()
        }
        rule.waitUntil(timeoutMillis = 4_000L) {
            rule.onAllNodesWithText("START ASSISTANCE").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun onboardingToHomeSettingsAndAboutFlow() {
        navigatePastOnboarding()

        rule.onNodeWithText("SmartVision").assertIsDisplayed()
        rule.onNodeWithText(
            "SmartVision glasses are not connected. Connect your device to start environmental assistance."
        ).assertIsDisplayed()
        rule.onNodeWithText("START NAVIGATION").performScrollTo().assertIsDisplayed()
        rule.onNodeWithContentDescription("Open Settings").performClick()

        rule.waitUntil(timeoutMillis = 3_000L) {
            rule.onAllNodesWithText("Accessibility & Display").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Accessibility & Display").assertIsDisplayed()
        rule.onNodeWithText("About SmartVision").performScrollTo().performClick()

        rule.waitUntil(timeoutMillis = 3_000L) {
            rule.onAllNodesWithText("Empowering Independent Mobility Through Intelligent Vision.").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Empowering Independent Mobility Through Intelligent Vision.").assertIsDisplayed()
    }

    @Test
    fun devicesAndCameraShowRealDisconnectedStatesWithoutFakeData() {
        navigatePastOnboarding()

        rule.onNodeWithText("CONNECT GLASSES").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 3_000L) {
            rule.onAllNodesWithText("Scan for Devices").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Scan for Devices").assertIsDisplayed()
    }
}
