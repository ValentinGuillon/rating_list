package com.valenting.ratinglist.ui.screens.card

import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.test.platform.app.InstrumentationRegistry

/** Send Back to the focused Android window, not Espresso's selected activity
 * root. A focusable Compose DropdownMenu owns a separate popup window, which
 * can leave the activity/dialog root without focus until the popup closes. */
internal fun ComposeTestRule.dismissDownloadMenuWithSystemBack() {
    onNodeWithTag("downloadImage").assertIsDisplayed()
    waitForIdle()
    // One genuine Back press; never retry the key or mutate popup state directly.
    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    waitUntil(timeoutMillis = 5_000) {
        onAllNodesWithTag("downloadImage", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
    }
    onNodeWithTag("downloadImage", useUnmergedTree = true).assertDoesNotExist()
}
