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
                rule.onAllNodesWithText("START WALKING ASSISTANCE").fetchSemanticsNodes().isNotEmpty()
        }
        if (rule.onAllNodesWithText("Continue to SmartVision").fetchSemanticsNodes().isNotEmpty()) {
            rule.onNodeWithText("Continue to SmartVision").performClick()
        }
        rule.waitUntil(timeoutMillis = 4_000L) {
            rule.onAllNodesWithText("START WALKING ASSISTANCE").fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun onboardingToHomeAndSettingsFlow() {
        navigatePastOnboarding()

        rule.onNodeWithText("SmartVision").assertIsDisplayed()
        rule.onNodeWithText("NAVIGATE TO DESTINATION").assertIsDisplayed()
        rule.onNodeWithContentDescription("Open Settings").performClick()

        rule.waitUntil(timeoutMillis = 3_000L) {
            rule.onAllNodesWithText("Settings & Accessibility").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("Settings & Accessibility").assertIsDisplayed()
    }

    @Test
    fun localYoloLiteRtInitializesAndRunsOnSimulatedCamera() {
        navigatePastOnboarding()

        rule.onNodeWithText("Live Camera").performScrollTo().performClick()
        rule.waitUntil(timeoutMillis = 3_000L) {
            rule.onAllNodesWithText("Start Camera").fetchSemanticsNodes().isNotEmpty()
        }

        rule.onNodeWithText("Start Camera").performClick()
        rule.onNodeWithText("Start AI Fusion").performClick()

        rule.waitUntil(timeoutMillis = 12_000L) {
            rule.onAllNodesWithText("AI Status: Model Ready (LiteRT)", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("AI Status: Model Ready (LiteRT)", substring = true).assertIsDisplayed()

        // Cleanly stop active camera & AI fusion before next test
        rule.onNodeWithText("Stop AI Fusion").performClick()
        rule.onNodeWithText("Stop Camera").performClick()
    }
}
