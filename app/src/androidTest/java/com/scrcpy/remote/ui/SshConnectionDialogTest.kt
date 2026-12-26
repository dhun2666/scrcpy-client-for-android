package com.scrcpy.remote.ui

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.scrcpy.remote.R
import com.scrcpy.remote.ssh.SavedComputers
import com.scrcpy.remote.ssh.SshEndpoint
import java.security.MessageDigest
import java.util.Base64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SshConnectionDialogTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = app.getSharedPreferences("test-ssh-picker", Context.MODE_PRIVATE)
    private val endpoint = SshEndpoint("mini.example", 2222, "owner")
    private val label = "owner@mini.example:2222"
    private val pinKey = Base64.getEncoder().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(endpoint.pinKey.toByteArray()))
    private val pin = "SHA256:TestHostKey"

    private fun show() {
        prefs.edit {
            clear()
            putString(SavedComputers.KEY, SavedComputers.encode(listOf(endpoint)))
            putString(pinKey, pin)
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                ScrcpyRemoteTheme { SshConnectionDialog(onDismiss = {}, preferences = prefs) }
            }
        }
        compose.onNodeWithText(app.getString(R.string.ssh_saved, 1)).performClick()
    }

    @After fun clear() = prefs.edit { clear() }

    @Test fun chooseFillsFieldsButStillRequiresAHostCheck() {
        show()
        compose.onNodeWithText(label).performScrollTo().performClick()
        listOf(endpoint.host, endpoint.user, endpoint.port.toString(), pin).forEach {
            compose.onNodeWithText(it).performScrollTo().assertIsDisplayed()
        }
        compose.onNodeWithText(app.getString(R.string.ssh_check)).assertIsEnabled()
        compose.onNodeWithText(app.getString(R.string.ssh_find)).assertDoesNotExist()
    }

    @Test fun cancelKeepsEntryAndRemovalPreservesTrust() {
        show()
        val remove = compose.onNodeWithContentDescription(
            app.getString(R.string.ssh_remove_account, endpoint.user, endpoint.address))
        remove.performScrollTo().performClick()
        compose.onNodeWithText(app.getString(R.string.ssh_remove_title)).assertIsDisplayed()
        compose.onAllNodes(androidx.compose.ui.test.hasText(app.getString(R.string.cancel)))[1].performClick()
        compose.onNodeWithText(label).assertExists()
        remove.performClick()
        compose.onNodeWithText(app.getString(R.string.ssh_remove)).performClick()
        compose.onNodeWithText(label).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.ssh_check)).assertIsNotEnabled()
        assertFalse(prefs.contains(SavedComputers.KEY))
        assertEquals(pin, prefs.getString(pinKey, null))
    }
}
