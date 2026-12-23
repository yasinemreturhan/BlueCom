package com.bluecom.app

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bluecom.app.ui.home.HomeScreen
import com.bluecom.app.ui.theme.BlueComTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HomeScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private val resources get() = InstrumentationRegistry.getInstrumentation().targetContext.resources

    @Test
    fun showsBothModesAndNavigatesToNearby() {
        var nearbyClicks = 0
        compose.setContent {
            BlueComTheme {
                HomeScreen(
                    connectedCount = 2,
                    activeSessionName = null,
                    recent = emptyList(),
                    onOpenWalkie = {},
                    onOpenTour = {},
                    onOpenSession = {},
                    onOpenNearby = { nearbyClicks++ },
                    onOpenSettings = {},
                )
            }
        }
        compose.onNodeWithText(resources.getString(R.string.home_walkie_title)).assertIsDisplayed()
        compose.onNodeWithText(resources.getString(R.string.home_tour_title)).assertIsDisplayed()
        compose.onNodeWithText(resources.getQuantityString(R.plurals.home_connected_count, 2, 2)).performClick()
        compose.waitForIdle()
        assertEquals(1, nearbyClicks)
    }
}
