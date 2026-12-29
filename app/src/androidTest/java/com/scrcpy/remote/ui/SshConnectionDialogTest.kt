package com.scrcpy.remote.ui

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.text.AnnotatedString
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.scrcpy.remote.R
import com.scrcpy.remote.ssh.SavedComputers
import com.scrcpy.remote.ssh.SshEndpoint
import com.scrcpy.remote.ssh.UsbDevice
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

    private fun show(browse: Boolean = true, entries: List<SshEndpoint> = listOf(endpoint)) {
        prefs.edit {
            clear()
            putString(SavedComputers.KEY, SavedComputers.encode(entries))
            putString(pinKey, pin)
        }
        compose.runOnUiThread {
            compose.activity.setContent {
                ScrcpyRemoteTheme { SshConnectionDialog(onDismiss = {}, preferences = prefs) }
            }
        }
        if (browse) compose.onNodeWithText(app.getString(R.string.ssh_saved, entries.size)).performClick()
    }

    @After fun clear() = prefs.edit { clear() }

    private fun field(tag: String, value: String) {
        compose.onNodeWithTag(tag).assert(SemanticsMatcher.expectValue(
            SemanticsProperties.EditableText, AnnotatedString(value)))
    }

    @Test fun focusedEmptyFieldHasNoSuggestedComputerAndClearKeepsTrust() {
        show(browse = false)
        val address = compose.onNodeWithTag("ssh-address")
        address.performClick()
        field("ssh-address", "")
        compose.onNodeWithText("mac-mini.local", ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.ssh_check)).assertIsNotEnabled()
        address.performTextReplacement("ssh://$label")
        compose.onNodeWithText(app.getString(R.string.ssh_fill)).assertIsDisplayed().performClick()
        field("ssh-address", endpoint.host)
        field("ssh-port", "2222")
        field("ssh-user", endpoint.user)
        compose.onNodeWithText(app.getString(R.string.ssh_check)).assertIsEnabled()
        compose.onNodeWithTag("ssh-user").performTextReplacement("")
        compose.onNodeWithText(pin).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.ssh_check)).assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.ssh_clear)).performScrollTo().performClick()
        field("ssh-address", "")
        field("ssh-user", "")
        field("ssh-port", "22")
        compose.onNodeWithText(pin).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.ssh_saved, 1)).assertExists()
        assertEquals(pin, prefs.getString(pinKey, null))
    }

    @Test fun invalidPortAndCredentialPasteCannotStartAConnection() {
        show()
        compose.onNodeWithText(label).performScrollTo().performClick()
        val check = compose.onNodeWithText(app.getString(R.string.ssh_check))
        val port = compose.onNodeWithTag("ssh-port")
        for (value in listOf("222222", "2x2", "65536", "0")) {
            port.performTextReplacement(value)
            field("ssh-port", value)
            compose.onNodeWithText(app.getString(R.string.ssh_port_error)).assertExists()
            check.assertIsNotEnabled()
        }
        port.performTextReplacement("22")
        check.assertIsEnabled()
        compose.onNodeWithTag("ssh-address").performTextReplacement("ssh://user:password@host")
        field("ssh-address", "")
        compose.onNodeWithText(app.getString(R.string.ssh_address_error)).assertExists()
        check.assertIsNotEnabled()
    }

    @Test fun searchTracksSnapshotsWithoutEnablingAmbiguousOrUnauthorizedDevices() {
        val first = UsbDevice("AB12", "Pixel_9", "DEVICE", 1)
        val other = UsbDevice("AB12", "Tablet", "DEVICE", 2)
        val snapshot = mutableStateOf(listOf(first, other))
        var selected: UsbDevice? = null
        compose.runOnUiThread {
            compose.activity.setContent {
                ScrcpyRemoteTheme {
                    Column { SshDeviceList(snapshot.value, busy = false, showEmpty = true) { selected = it } }
                }
            }
        }
        val search = compose.onNodeWithTag("ssh-search")
        search.performTextReplacement("PIXEL")
        compose.onNodeWithText(other.label).assertDoesNotExist()
        val pixel = compose.onNodeWithText(first.label)
        pixel.assertIsNotEnabled()
        compose.onNodeWithText(app.getString(R.string.ssh_duplicate)).assertExists()
        compose.runOnIdle { snapshot.value = listOf(first.copy(state = "UNAUTHORIZED")) }
        pixel.assertIsNotEnabled()
        compose.runOnIdle { snapshot.value = listOf(first) }
        pixel.assertIsEnabled()
        search.performTextReplacement("tablet")
        compose.onNodeWithText(app.getString(R.string.ssh_search_empty)).assertExists()
        compose.runOnIdle { snapshot.value = emptyList() }
        compose.onNodeWithText(app.getString(R.string.ssh_no_devices)).assertExists()
        compose.runOnIdle { snapshot.value = listOf(first) }
        compose.onNodeWithContentDescription(app.getString(R.string.device_list_clear_search)).performClick()
        pixel.performClick()
        compose.runOnIdle { assertEquals(first, selected) }
    }

    @Test fun nicknameSearchAndRemovalPreserveTheActualEndpointAndTrust() {
        val second = endpoint.copy(user = "guest")
        show(entries = listOf(endpoint, second))
        val rename = compose.onNodeWithContentDescription(
            app.getString(R.string.ssh_rename_account, endpoint.user, endpoint.address))
        rename.performScrollTo().performClick()
        val nickname = compose.onNodeWithTag("ssh-nickname")
        val save = compose.onNodeWithText(app.getString(R.string.save))
        nickname.performTextReplacement("a".repeat(49))
        save.assertIsNotEnabled()
        nickname.performTextReplacement("  Office Mac  ")
        save.assertIsEnabled().performClick()
        val search = compose.onNodeWithTag("ssh-saved-search")
        search.performTextReplacement("office")
        compose.onNodeWithText("Office Mac").assertExists()
        compose.onNodeWithText(label).assertExists()
        compose.onNodeWithText("guest@" + endpoint.address).assertDoesNotExist()
        assertEquals(listOf(endpoint.copy(nickname = "Office Mac"), second),
            SavedComputers.decode(prefs.getString(SavedComputers.KEY, null)))
        rename.performScrollTo().performClick()
        nickname.performTextReplacement("")
        save.performClick()
        compose.onNodeWithText(app.getString(R.string.ssh_no_saved_match)).assertExists()
        search.performTextReplacement("owner")
        compose.onNodeWithText(label).performScrollTo().performClick()
        field("ssh-user", endpoint.user)
        field("ssh-address", endpoint.host)
        field("ssh-port", "2222")
        compose.onNodeWithText(pin).assertExists()
        assertEquals(listOf(endpoint, second), SavedComputers.decode(prefs.getString(SavedComputers.KEY, null)))
    }

    @Test fun readyFilterSurvivesUnplugAndNeverOffersAnAmbiguousSerial() {
        val phone = UsbDevice("123", "Pixel 9 Pro", "DEVICE", 1)
        val copy = phone.copy(model = "Tablet", transportId = 2, state = "OFFLINE")
        val snapshot = mutableStateOf(listOf(phone, copy))
        var selected: UsbDevice? = null
        compose.runOnUiThread {
            compose.activity.setContent {
                ScrcpyRemoteTheme {
                    Column { SshDeviceList(snapshot.value, false, true) { selected = it } }
                }
            }
        }
        compose.onNodeWithTag("ssh-search").performTextReplacement("pixel")
        compose.onNodeWithText(app.getString(R.string.ssh_ready_only, 0)).performClick()
        val chip = compose.onNodeWithTag("ssh-ready-only")
        val pixel = compose.onNodeWithText(phone.label)
        pixel.assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.ssh_none_ready)).assertExists()
        compose.runOnIdle { snapshot.value = emptyList() }
        chip.assertIsSelected()
        compose.onNodeWithText(app.getString(R.string.ssh_no_devices)).assertExists()
        compose.runOnIdle { snapshot.value = listOf(phone.copy(state = "UNAUTHORIZED")) }
        pixel.assertDoesNotExist()
        compose.runOnIdle { snapshot.value = listOf(phone) }
        chip.assertIsSelected()
        compose.onNodeWithText(app.getString(R.string.ssh_ready_only, 1)).assertExists()
        // A different device occupies the same row between finger down and up.
        pixel.performTouchInput { down(center) }
        val replacement = phone.copy(serial = "456", transportId = 7)
        compose.runOnIdle { snapshot.value = listOf(replacement) }
        pixel.performTouchInput { up() }
        compose.runOnIdle { assertEquals(null, selected) }
        pixel.performClick()
        compose.runOnIdle { assertEquals(replacement, selected) }
    }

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
